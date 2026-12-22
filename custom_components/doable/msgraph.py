"""Microsoft Graph To Do: sign-in with a device code, a small REST client, and field mapping."""

from __future__ import annotations

import asyncio
import base64
from datetime import date, datetime, UTC
from email.utils import parsedate_to_datetime
import json
import logging
from typing import Any
import unicodedata
from zoneinfo import ZoneInfo

import aiohttp

from . import quantity

_LOGGER = logging.getLogger(__name__)

LOGIN = "https://login.microsoftonline.com/{tenant}/oauth2/v2.0/{endpoint}"
GRAPH = "https://graph.microsoft.com/v1.0"
SCOPES = "Tasks.ReadWrite offline_access openid profile"

# A remote value we cannot represent (for example a relative monthly repeat): leave the field alone.
KEEP = object()

TASK_FIELDS = ("title", "notes", "important", "due", "done", "recurrence", "reminder")
STEP_FIELDS = ("title", "done")


class GraphError(Exception):
    """A Graph or sign-in call failed."""

    def __init__(self, status: int, code: str, message: str = "") -> None:
        super().__init__(f"{status} {code}: {message}")
        self.status = status
        self.code = code


class AuthError(GraphError):
    """The person must link their Microsoft account again."""


# -- sign-in -----------------------------------------------------------------


async def _post_form(session: aiohttp.ClientSession, url: str, data: dict[str, str]) -> tuple[int, dict[str, Any]]:
    async with session.post(url, data=data, timeout=aiohttp.ClientTimeout(total=30)) as resp:
        try:
            body = await resp.json(content_type=None)
        except (aiohttp.ContentTypeError, json.JSONDecodeError):
            body = {}
        return resp.status, body or {}


async def start_device_code(session: aiohttp.ClientSession, tenant: str, client_id: str) -> dict[str, Any]:
    """Ask Microsoft for a code the person enters at microsoft.com/devicelogin."""
    status, body = await _post_form(
        session, LOGIN.format(tenant=tenant, endpoint="devicecode"), {"client_id": client_id, "scope": SCOPES}
    )
    if status != 200 or "device_code" not in body:
        raise GraphError(status, body.get("error", "device_code_failed"), body.get("error_description", ""))
    return body


async def poll_device_code(
    session: aiohttp.ClientSession, tenant: str, client_id: str, device: dict[str, Any]
) -> dict[str, Any]:
    """Wait until the person has signed in; returns the token response."""
    interval = int(device.get("interval", 5))
    deadline = asyncio.get_running_loop().time() + int(device.get("expires_in", 900))
    while asyncio.get_running_loop().time() < deadline:
        await asyncio.sleep(interval)
        status, body = await _post_form(
            session,
            LOGIN.format(tenant=tenant, endpoint="token"),
            {
                "grant_type": "urn:ietf:params:oauth:grant-type:device_code",
                "client_id": client_id,
                "device_code": device["device_code"],
            },
        )
        if status == 200 and "refresh_token" in body:
            return body
        error = body.get("error", "")
        if error == "authorization_pending":
            continue
        if error == "slow_down":
            interval += 5
            continue
        raise GraphError(status, error or "token_failed", body.get("error_description", ""))
    raise GraphError(400, "expired_token", "The code expired before sign-in finished")


async def refresh(session: aiohttp.ClientSession, tenant: str, client_id: str, refresh_token: str) -> dict[str, Any]:
    """Exchange a refresh token for a new access token (and a new refresh token)."""
    status, body = await _post_form(
        session,
        LOGIN.format(tenant=tenant, endpoint="token"),
        {"grant_type": "refresh_token", "client_id": client_id, "refresh_token": refresh_token, "scope": SCOPES},
    )
    if status == 200 and "access_token" in body:
        return body
    error = body.get("error", "refresh_failed")
    if error in ("invalid_grant", "interaction_required", "unauthorized_client", "invalid_client"):
        raise AuthError(status, error, body.get("error_description", ""))
    raise GraphError(status, error, body.get("error_description", ""))


def account_name(token: dict[str, Any]) -> str:
    """The signed-in account's name or address, from the id token (for display only)."""
    try:
        payload = token["id_token"].split(".")[1]
        claims = json.loads(base64.urlsafe_b64decode(payload + "=" * (-len(payload) % 4)))
    except (KeyError, IndexError, ValueError):
        return ""
    return str(claims.get("preferred_username") or claims.get("email") or claims.get("name") or "")


# -- REST client -------------------------------------------------------------


def _retry_after(value: str | None) -> float:
    """Seconds to wait from a Retry-After header (seconds, or an HTTP date), 1 to 60, else 5."""
    if not value:
        return 5.0
    try:
        seconds = float(value)
    except ValueError:
        try:
            seconds = (parsedate_to_datetime(value) - datetime.now(UTC)).total_seconds()
        except (TypeError, ValueError):
            return 5.0
    return min(max(seconds, 1.0), 60.0)


class GraphClient:
    """Calls Graph as one person. Retries up to three times after throttling or a busy server."""

    def __init__(self, session: aiohttp.ClientSession, access_token: str, time_zone: str) -> None:
        self._session = session
        self._headers = {
            "Authorization": f"Bearer {access_token}",
            "Prefer": f'outlook.timezone="{time_zone}"',
        }

    async def request(self, method: str, url: str, body: dict[str, Any] | None = None) -> dict[str, Any]:
        if not url.startswith("https://"):
            url = GRAPH + url
        elif not url.startswith(GRAPH + "/"):
            # nextLink and deltaLink come from Graph: never send the person's token anywhere else.
            raise GraphError(0, "unexpected_link", "a link outside Microsoft Graph")
        for attempt in range(4):
            async with self._session.request(
                method, url, json=body, headers=self._headers, timeout=aiohttp.ClientTimeout(total=60)
            ) as resp:
                # After a 504 To Do may still have made what a POST asked for: a second one would
                # make a copy. The next round finds it or sends it again.
                again = (429, 503) if method == "POST" else (429, 503, 504)
                if resp.status in again and attempt < 3:
                    wait = _retry_after(resp.headers.get("Retry-After"))
                    await asyncio.sleep(wait)
                    continue
                if resp.status == 204:
                    return {}
                try:
                    data = await resp.json(content_type=None)
                except (aiohttp.ContentTypeError, json.JSONDecodeError):
                    data = {}
                data = data or {}
                if resp.status >= 400:
                    err = data.get("error", {}) if isinstance(data, dict) else {}
                    code = err.get("code", "error") if isinstance(err, dict) else "error"
                    message = err.get("message", "") if isinstance(err, dict) else ""
                    if resp.status == 401:
                        raise AuthError(resp.status, code, message)
                    raise GraphError(resp.status, code, message)
                return data
        raise GraphError(429, "throttled")

    async def get_all(self, url: str) -> tuple[list[dict[str, Any]], str | None]:
        """Follow nextLinks; returns the items and the final deltaLink, if any."""
        items: list[dict[str, Any]] = []
        while True:
            data = await self.request("GET", url)
            items.extend(data.get("value", []))
            if data.get("@odata.nextLink"):
                url = data["@odata.nextLink"]
                continue
            return items, data.get("@odata.deltaLink")


# -- field mapping -------------------------------------------------------------

DAYS = ["monday", "tuesday", "wednesday", "thursday", "friday", "saturday", "sunday"]
RRULE_DAYS = ["MO", "TU", "WE", "TH", "FR", "SA", "SU"]


def _is_pictograph(ch: str) -> bool:
    cp = ord(ch)
    return (
        cp >= 0x1F000 or 0x2190 <= cp <= 0x2BFF or 0x3030 <= cp <= 0x303D or cp in (0xA9, 0xAE)
        or unicodedata.category(ch) == "So"
    )


def split_list_name(display: str) -> tuple[str | None, str]:
    """To Do keeps a list's icon as an emoji at the start of its name: "🛒 Aldi" is (🛒, Aldi)."""
    text = (display or "").strip()
    if not text or not _is_pictograph(text[0]):
        return None, text
    i = 1
    if 0x1F1E6 <= ord(text[0]) <= 0x1F1FF and i < len(text) and 0x1F1E6 <= ord(text[i]) <= 0x1F1FF:
        i += 1  # a flag is two regional indicators
    while i < len(text):
        cp = ord(text[i])
        if cp in (0xFE0E, 0xFE0F, 0x20E3) or 0x1F3FB <= cp <= 0x1F3FF or 0xE0020 <= cp <= 0xE007F:
            i += 1
        elif cp == 0x200D and i + 1 < len(text):
            i += 2  # zero-width joiner and the next pictograph
        else:
            break
    name = text[i:].strip()
    if not name:
        return None, text  # only an emoji: keep it as the name
    return text[:i], name


def list_display_name(icon: str | None, name: str) -> str:
    """Our icon and name as one To Do list name, the way To Do itself writes it."""
    return f"{icon}{name}" if icon else name


def norm_list_name(display: str) -> str:
    return list_display_name(*split_list_name(display))


def _text(value: str | None) -> str:
    return (value or "").replace("\r\n", "\n").strip()


def _parse_dtz(value: dict[str, Any] | None, tz: ZoneInfo) -> datetime | None:
    """A Graph dateTimeTimeZone as an aware datetime."""
    if not value or not value.get("dateTime"):
        return None
    raw = value["dateTime"].rstrip("Z")
    if "." in raw:
        head, frac = raw.split(".", 1)
        raw = f"{head}.{frac[:6]}"
    naive = datetime.fromisoformat(raw)
    name = value.get("timeZone") or "UTC"
    try:
        zone = ZoneInfo(name) if name not in ("UTC", "tzone://Microsoft/Utc") else UTC
    except (KeyError, ValueError):
        zone = tz
    return naive.replace(tzinfo=zone)


def _utc_minute(value: datetime) -> str:
    return value.astimezone(UTC).replace(second=0, microsecond=0).isoformat()


def norm_reminder(value: str | None) -> str | None:
    """Reminders compare in UTC to the minute."""
    if not value:
        return None
    try:
        return _utc_minute(datetime.fromisoformat(value))
    except ValueError:
        return None


def rrule_from_pattern(rec: dict[str, Any] | None) -> Any:
    """Graph patternedRecurrence to an RRULE, KEEP when it has no RRULE we use, None when not repeating."""
    if not rec or not rec.get("pattern"):
        return None
    pattern = rec["pattern"]
    kind = pattern.get("type")
    interval = int(pattern.get("interval") or 1)
    parts: list[str] = []
    if kind == "daily":
        parts.append("FREQ=DAILY")
    elif kind == "weekly":
        parts.append("FREQ=WEEKLY")
        days = [RRULE_DAYS[DAYS.index(d)] for d in DAYS if d in (pattern.get("daysOfWeek") or [])]
        if days:
            parts.append("BYDAY=" + ",".join(days))
    elif kind == "absoluteMonthly":
        parts.append("FREQ=MONTHLY")
    elif kind == "absoluteYearly":
        parts.append("FREQ=YEARLY")
    else:
        return KEEP
    if interval > 1:
        parts.insert(1, f"INTERVAL={interval}")
    return ";".join(parts)


def pattern_from_rrule(rule: str | None, due: str | None) -> Any:
    """An RRULE to a Graph patternedRecurrence; KEEP when Graph cannot hold it, None to clear."""
    if not rule:
        return None
    if not due:
        return KEEP  # Graph needs a due date for a repeat
    fields = dict(p.split("=", 1) for p in rule.upper().removeprefix("RRULE:").split(";") if "=" in p)
    if set(fields) - {"FREQ", "INTERVAL", "BYDAY"}:
        return KEEP
    start = date.fromisoformat(due)
    interval = int(fields.get("INTERVAL", "1"))
    freq = fields.get("FREQ")
    pattern: dict[str, Any] = {"interval": interval, "firstDayOfWeek": "monday"}
    if freq == "DAILY" and "BYDAY" not in fields:
        pattern["type"] = "daily"
    elif freq == "WEEKLY":
        days = fields.get("BYDAY", RRULE_DAYS[start.weekday()]).split(",")
        if any(d not in RRULE_DAYS for d in days):
            return KEEP
        pattern["type"] = "weekly"
        pattern["daysOfWeek"] = [DAYS[RRULE_DAYS.index(d)] for d in days]
    elif freq == "MONTHLY" and "BYDAY" not in fields:
        pattern["type"] = "absoluteMonthly"
        pattern["dayOfMonth"] = start.day
    elif freq == "YEARLY" and "BYDAY" not in fields:
        pattern["type"] = "absoluteYearly"
        pattern["dayOfMonth"] = start.day
        pattern["month"] = start.month
    else:
        return KEEP
    return {"pattern": pattern, "range": {"type": "noEnd", "startDate": due}}


def norm_rule(rule: str | None) -> str | None:
    """RRULEs compare in one form: upper case, FREQ then INTERVAL then BYDAY, INTERVAL=1 dropped."""
    if not rule:
        return None
    parts = [p for p in rule.upper().removeprefix("RRULE:").split(";") if p and p != "INTERVAL=1"]
    order = {"FREQ": 0, "INTERVAL": 1, "BYDAY": 2}
    return ";".join(sorted(parts, key=lambda p: order.get(p.split("=", 1)[0], 3)))


def task_from_remote(task: dict[str, Any], tz: ZoneInfo) -> dict[str, Any]:
    """A Graph todoTask as our sync fields."""
    due_dt = _parse_dtz(task.get("dueDateTime"), tz)
    due = due_dt.astimezone(tz).date().isoformat() if due_dt else None
    reminder = None
    if task.get("isReminderOn"):
        at = _parse_dtz(task.get("reminderDateTime"), tz)
        reminder = _utc_minute(at) if at else None
    body = task.get("body") or {}
    notes = _text(body.get("content")) if body.get("contentType", "text") == "text" else KEEP
    return {
        "title": _text(task.get("title")),
        "notes": notes,
        "important": task.get("importance") == "high",
        "due": due,
        "done": task.get("status") == "completed",
        "recurrence": rrule_from_pattern(task.get("recurrence")),
        "reminder": reminder,
    }


def completed_at_from_remote(task: dict[str, Any], tz: ZoneInfo) -> str:
    at = _parse_dtz(task.get("completedDateTime"), tz)
    return (at or datetime.now(UTC)).astimezone(UTC).replace(microsecond=0).isoformat()


def task_from_local(task: dict[str, Any], reminder: str | None) -> dict[str, Any]:
    return {
        "title": _text(quantity.join(task["title"], task.get("quantity"))),
        "notes": _text(task["notes"]),
        "important": bool(task["important"]),
        "due": task["due"],
        "done": task["completed_at"] is not None,
        "recurrence": norm_rule(task["recurrence"]),
        "reminder": norm_reminder(reminder),
    }


def task_to_remote(values: dict[str, Any], tz: ZoneInfo, due_for_repeat: str | None) -> dict[str, Any]:
    """Our sync fields (only those given) as a Graph todoTask body."""
    out: dict[str, Any] = {}
    if "title" in values:
        out["title"] = values["title"] or "(untitled)"
    if "notes" in values and values["notes"] is not KEEP:
        out["body"] = {"content": values["notes"] or "", "contentType": "text"}
    if "important" in values:
        out["importance"] = "high" if values["important"] else "normal"
    if "due" in values:
        due = values["due"]
        out["dueDateTime"] = {"dateTime": f"{due}T00:00:00", "timeZone": str(tz)} if due else None
    if "done" in values:
        out["status"] = "completed" if values["done"] else "notStarted"
    if "recurrence" in values:
        pattern = pattern_from_rrule(values["recurrence"], due_for_repeat)
        if pattern is not KEEP:
            out["recurrence"] = pattern
    if "reminder" in values:
        at = values["reminder"]
        if at:
            local = datetime.fromisoformat(at).astimezone(tz).replace(tzinfo=None)
            out["isReminderOn"] = True
            out["reminderDateTime"] = {"dateTime": local.isoformat(), "timeZone": str(tz)}
        else:
            out["isReminderOn"] = False
    return out


def step_from_remote(item: dict[str, Any]) -> dict[str, Any]:
    return {"title": _text(item.get("displayName")), "done": bool(item.get("isChecked"))}


def step_from_local(step: dict[str, Any]) -> dict[str, Any]:
    return {"title": _text(step["title"]), "done": bool(step["done"])}


def step_to_remote(values: dict[str, Any]) -> dict[str, Any]:
    out: dict[str, Any] = {}
    if "title" in values:
        out["displayName"] = values["title"] or "(untitled)"
    if "done" in values:
        out["isChecked"] = bool(values["done"])
    return out


MISSING = object()


def merge(
    fields: tuple[str, ...], base: dict[str, Any] | None, local: dict[str, Any], remote: dict[str, Any]
) -> tuple[dict[str, Any], dict[str, Any], dict[str, Any]]:
    """Three-way merge of one task or step.

    Returns (merged, changes for Do-able, changes for Microsoft). A field changed on one side
    takes that side; changed on both, Do-able wins, except that done wins over not done.
    With no base (a first pairing), Do-able's value wins unless it is empty.
    """
    merged: dict[str, Any] = {}
    to_local: dict[str, Any] = {}
    to_remote: dict[str, Any] = {}
    for field in fields:
        b = base.get(field, MISSING) if base is not None else MISSING
        lv = local.get(field)
        rv = remote.get(field)
        if rv is KEEP:  # Microsoft has something we cannot read: treat it as unchanged
            rv = b if b is not MISSING else lv
        if lv == rv:
            value = lv
        elif b is not MISSING and lv == b:
            value = rv
        elif b is not MISSING and rv == b:
            value = lv
        elif field == "done":
            value = bool(lv) or bool(rv)
        elif b is MISSING and lv in (None, "", False):
            value = rv  # first pairing: fill what Do-able does not have
        else:
            value = lv
        merged[field] = value
        if value != lv:
            to_local[field] = value
        if value != rv:
            to_remote[field] = value
    return merged, to_local, to_remote
