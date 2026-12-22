"""Two-way sync with Microsoft To Do, one round per linked person.

Microsoft's changes are applied as the person's own ops (through `mutate`), so phones
and the central membership check see them like any other edit. Pairings and the values
both sides agreed at the last round live in the ms_* tables (db_ms.py).
"""

from __future__ import annotations

import asyncio
from collections.abc import Callable
from datetime import UTC, datetime, timedelta
import logging
import time
from typing import Any
import uuid
from zoneinfo import ZoneInfo

import aiohttp

from homeassistant.core import HomeAssistant, callback
from homeassistant.helpers.aiohttp_client import async_get_clientsession
from homeassistant.helpers.event import async_call_later, async_track_time_interval

from . import msgraph, quantity
from .db import Database, next_occurrence_id
from .msgraph import KEEP, STEP_FIELDS, TASK_FIELDS, AuthError, GraphClient, GraphError
from .positions import position_after, position_before
from .store import DoableStore

_LOGGER = logging.getLogger(__name__)


class ListBusy(Exception):
    """Another list switch of the same person is still under way."""


# To Do has no push to us, so its changes are read on this timer; ours go out after the debounce.
SYNC_INTERVAL = timedelta(minutes=2)
DEBOUNCE_SECONDS = 3
# Lists of one person read at the same time (Graph allows 4 requests at once per mailbox).
PARALLEL_LISTS = 4
# An access token is reused until this long before it expires.
TOKEN_MARGIN = 120
MAX_OPS = 400
# More deletes than this in To Do for one list in one round is treated as a fault, not done.
MAX_REMOTE_DELETES = 20
# How far the clocks of the phone, HA and Microsoft may differ when times from them are compared.
CLOCK_LEEWAY = timedelta(minutes=1)

def _now() -> str:
    return datetime.now(UTC).replace(microsecond=0).isoformat()


class _Round:
    """Collects the local ops of one list so they go to the database in a few batches."""

    def __init__(self) -> None:
        self.ops: list[dict[str, Any]] = []
        self.owners: list[str] = []  # the task each op belongs to
        self.revs: dict[str, int] = {}
        self.batches: list[tuple[int, int]] = []  # revisions the round's own batches made: (after, up to)
        self.tasks: list[dict[str, Any]] = []  # pairings to store after the ops
        self.steps: list[dict[str, Any]] = []
        self.drop_tasks: list[str] = []
        self.drop_steps: list[str] = []
        self.created_local: set[str] = set()  # tasks this round creates in Do-able
        # Pairings to keep even if the round fails: tasks it created in To Do, or replaced there.
        self.sent_new: list[dict[str, Any]] = []
        self.sent_steps: list[dict[str, Any]] = []  # step pairings that go with replaced tasks
        self.failed: set[str] = set()  # ids of objects whose op was not applied
        self.failed_owners: set[str] = set()
        self.remote_deletes: list[tuple[str, str]] = []  # (task_id, remote_id), done after the ops

    def op(self, task_id: str, op: str, entity: str, obj_id: str, values=None, base=None) -> None:
        self.ops.append({"op": op, "entity": entity, "id": obj_id, "values": values or {}, "base": base or {}})
        self.owners.append(task_id)


class MsSync:
    """Links accounts, runs rounds on a timer and after local changes."""

    def __init__(self, hass: HomeAssistant, store: DoableStore, client_id: str, tenant: str) -> None:
        self.hass = hass
        self.store = store
        self.client_id = client_id
        self.tenant = tenant or "consumers"
        self._locks: dict[str, asyncio.Lock] = {}
        self._pending: dict[str, dict[str, Any]] = {}
        self._unsubs: list[Callable[[], None]] = []
        self._debounce: Callable[[], None] | None = None
        self._again = False  # something changed while a round was running
        self._rounds: dict[str, asyncio.Task] = {}
        # Access tokens by person: (the refresh token saved with it, access token, expiry).
        self._tokens: dict[str, tuple[str, str, float]] = {}
        self._switching: set[str] = set()  # people with a list switch (and the round after it) under way

    @property
    def configured(self) -> bool:
        return bool(self.client_id)

    @property
    def tz(self) -> ZoneInfo:
        return ZoneInfo(self.hass.config.time_zone or "UTC")

    # -- lifecycle -----------------------------------------------------------

    @callback
    def async_start(self) -> None:
        if not self.configured:
            return
        self._unsubs.append(async_track_time_interval(self.hass, self._tick, SYNC_INTERVAL))
        self._unsubs.append(self.store.async_add_subscriber(self._changed))
        self.hass.async_create_background_task(self.async_sync_all(), "doable microsoft sync")

    @callback
    def async_stop(self) -> None:
        for unsub in self._unsubs:
            unsub()
        self._unsubs.clear()
        if self._debounce:
            self._debounce()
            self._debounce = None
        for pending in self._pending.values():
            if pending.get("task"):
                pending["task"].cancel()
        self._pending.clear()
        for task in self._rounds.values():
            task.cancel()  # a reload must not leave an old round running beside a new one

    async def _tick(self, _now=None) -> None:
        await self.async_sync_all()

    @callback
    def _changed(self) -> None:
        if self._rounds:
            # Our own writes, or an edit made during the round: either way, run again once
            # the round is over, so an edit is never left for the timer.
            self._again = True
            return
        if self._debounce:
            self._debounce()

        @callback
        def fire(_now) -> None:
            self._debounce = None
            self.hass.async_create_background_task(self.async_sync_all(), "doable microsoft sync")

        self._debounce = async_call_later(self.hass, DEBOUNCE_SECONDS, fire)

    # -- linking ---------------------------------------------------------------

    async def async_status(self, user_id: str) -> dict[str, Any]:
        account = await self.store.async_run(Database.ms_account, user_id)
        pending = self._pending.get(user_id)
        out: dict[str, Any] = {"configured": self.configured, "linked": account is not None}
        if self._lock(user_id).locked() or user_id in self._switching:
            out["syncing"] = True
        if account:
            out.update(
                account=account["account"],
                last_sync=account["last_sync"],
                last_error=account["last_error"],
                paused=bool(account.get("paused")),
            )
        if pending and pending.get("user_code"):
            out["pending"] = {
                "user_code": pending["user_code"],
                "verification_uri": pending["verification_uri"],
                "expires_at": pending["expires_at"],
                "error": pending.get("error"),
            }
        return out

    async def async_link_start(self, user_id: str) -> dict[str, Any]:
        """Get a device code; HA keeps polling Microsoft until the person has signed in."""
        old = self._pending.pop(user_id, None)
        if old and old.get("task"):
            old["task"].cancel()
        session = async_get_clientsession(self.hass)
        device = await msgraph.start_device_code(session, self.tenant, self.client_id)
        expires = datetime.now(UTC) + timedelta(seconds=int(device.get("expires_in", 900)))
        pending: dict[str, Any] = {
            "user_code": device["user_code"],
            "verification_uri": device.get("verification_uri", "https://microsoft.com/devicelogin"),
            "expires_at": expires.replace(microsecond=0).isoformat(),
        }

        async def wait() -> None:
            try:
                token = await msgraph.poll_device_code(session, self.tenant, self.client_id, device)
            except (GraphError, aiohttp.ClientError, OSError, TimeoutError) as err:
                pending["error"] = getattr(err, "code", "failed")
                return
            await self.store.async_run(Database.ms_link, user_id, token["refresh_token"], msgraph.account_name(token))
            self._pending.pop(user_id, None)
            await self.async_sync_user(user_id)

        pending["task"] = self.hass.async_create_background_task(wait(), "doable microsoft link")
        self._pending[user_id] = pending
        return {k: pending[k] for k in ("user_code", "verification_uri", "expires_at")}

    async def async_pause(self, user_id: str, paused: bool) -> bool:
        """Pause or resume the person's sync; pausing stops a running round. False if not linked."""
        if not await self.store.async_run(Database.ms_set_paused, user_id, paused):
            return False
        running = self._rounds.get(user_id)
        if paused and running is not None:
            running.cancel()
        if not paused:
            self.hass.async_create_background_task(self.async_sync_user(user_id), "doable microsoft sync")
        return True

    async def async_lists(self, user_id: str) -> list[dict[str, Any]]:
        """The person's To Do lists and whether each is synced into Do-able, for the list switches.

        Lists only in Do-able are not listed: they are linked from the list's own menu.
        """
        local = {
            lst["id"]: lst
            for lst in await self.store.async_run(Database.ms_owned_lists, user_id)
            if not lst["deleted"]
        }
        remote = await self.store.async_run(Database.ms_remote_lists, user_id)
        paired = {p["remote_id"]: p["list_id"] for p in await self.store.async_run(Database.ms_list_maps, user_id)}
        out: list[dict[str, Any]] = []
        for r in remote:
            list_id = paired.get(r["remote_id"])
            lst = local.get(list_id) if list_id else None
            if lst is not None:
                name, icon = lst["name"], lst["icon"]
            else:
                icon, name = msgraph.split_list_name(r["name"])
            out.append({
                "list_id": list_id if lst is not None else None,
                "remote_id": r["remote_id"],
                "name": name,
                "icon": icon,
                "inbox": r["wellknown"] == "defaultList",
                "synced": lst is not None,
            })
        out.sort(key=lambda e: (not e["inbox"], e["name"].casefold()))
        return out

    async def async_list_status(self, user_id: str, list_id: str) -> dict[str, Any] | None:
        """Whether one Do-able list syncs, for its menu. None when it is not the person's."""
        local = {lst["id"]: lst for lst in await self.store.async_run(Database.ms_owned_lists, user_id) if not lst["deleted"]}
        if list_id not in local:
            return None
        pair = next((p for p in await self.store.async_run(Database.ms_list_maps, user_id) if p["list_id"] == list_id), None)
        return {"list_id": list_id, "remote_id": pair["remote_id"] if pair else None, "synced": pair is not None}

    async def async_set_list_sync(
        self, user_id: str, list_id: str | None, remote_id: str | None, enabled: bool
    ) -> dict[str, Any] | None:
        """Switch one list's sync on or off; see _set_list_sync.

        One switch at a time per person: another is refused (ListBusy) until this one, and the
        round that brings the list in, have finished, so quick toggling can't race itself.
        """
        if user_id in self._switching:
            raise ListBusy
        self._switching.add(user_id)
        try:
            result = await self._set_list_sync(user_id, list_id, remote_id, enabled)
        except BaseException:
            self._switching.discard(user_id)
            raise
        if result is None or not enabled:
            self._switching.discard(user_id)
            return result

        async def follow() -> None:
            try:
                await self.async_sync_user(user_id)
            finally:
                self._switching.discard(user_id)

        self.hass.async_create_background_task(follow(), "doable microsoft sync")
        return result

    async def _set_list_sync(
        self, user_id: str, list_id: str | None, remote_id: str | None, enabled: bool
    ) -> dict[str, Any] | None:
        """Switch one list's sync on or off. None when the list is not the person's to choose.

        Off by Do-able list (its menu) converts it: both sides keep the list. Off by To Do list
        (the switches' Remove) deletes the Do-able list, for everyone it is shared with, unless it is the Tasks list;
        To Do is never touched.
        """
        local = {lst["id"]: lst for lst in await self.store.async_run(Database.ms_owned_lists, user_id) if not lst["deleted"]}
        remote = {r["remote_id"]: r for r in await self.store.async_run(Database.ms_remote_lists, user_id)}
        if (list_id is not None and list_id not in local) or (remote_id is not None and remote_id not in remote):
            return None
        remove = remote_id is not None and list_id is None and not enabled
        pairs = await self.store.async_run(Database.ms_list_maps, user_id)
        pair = next((p for p in pairs if p["list_id"] == list_id or p["remote_id"] == remote_id), None)
        if pair is not None:
            list_id, remote_id = pair["list_id"], pair["remote_id"]
        # A list of the same name on the other side follows the switch, so that switching one
        # side on pairs it with its twin instead of bringing in a copy.
        if pair is None and list_id is not None and remote_id is None:
            name = msgraph.norm_list_name(msgraph.list_display_name(local[list_id]["icon"], local[list_id]["name"]))
            remote_id = next(
                (rid for rid, r in remote.items() if msgraph.norm_list_name(r["name"]).casefold() == name.casefold()), None
            )
        if pair is None and remote_id is not None and list_id is None and enabled:
            plain = msgraph.split_list_name(remote[remote_id]["name"])[1].casefold()
            list_id = next((lid for lid, lst in local.items() if lst["name"].casefold() == plain), None)

        removed = False
        running = self._rounds.get(user_id)
        if running is not None:
            running.cancel()  # the change must not race a round that read the old pairing
        async with self._lock(user_id):
            choices = []
            if list_id is not None:
                choices.append(("local", list_id, enabled))
            if remote_id is not None:
                choices.append(("remote", remote_id, enabled))
            await self.store.async_run(Database.ms_set_choices, user_id, choices)
            if not enabled and pair is not None:
                await self.store.async_run(Database.ms_drop_list_map, user_id, pair["list_id"])
            if remove and pair is not None:
                lst = local[pair["list_id"]]
                if lst["inbox_of"] is None:  # removed for everyone it is shared with too
                    result = await self.store.async_write(
                        Database.mutate, user_id, str(uuid.uuid4()),
                        [{"op": "delete", "entity": "list", "id": lst["id"], "values": {}, "base": {}}],
                    )
                    removed = result["results"][0].get("status") == "applied"
        return {"enabled": enabled, "removed": removed}

    async def async_unlink(self, user_id: str) -> None:
        pending = self._pending.pop(user_id, None)
        if pending and pending.get("task"):
            pending["task"].cancel()
        running = self._rounds.get(user_id)
        if running is not None:
            running.cancel()  # a long round must not hold up unlinking
        self._tokens.pop(user_id, None)
        async with self._lock(user_id):
            await self.store.async_run(Database.ms_unlink, user_id)

    # -- rounds ------------------------------------------------------------------

    def _lock(self, user_id: str) -> asyncio.Lock:
        return self._locks.setdefault(user_id, asyncio.Lock())

    async def async_sync_all(self) -> None:
        if not self.configured:
            return
        for user_id in await self.store.async_run(Database.ms_linked_users):
            await self.async_sync_user(user_id)

    async def async_sync_user(self, user_id: str, list_id: str | None = None) -> dict[str, Any]:
        """One round for one person (only one of their paired lists when list_id is given).

        Never raises: the error is kept for the status.
        """
        lock = self._lock(user_id)
        if lock.locked():
            return {"status": "busy"}
        async with lock:
            # The round runs as its own task so that unlinking can stop it at once.
            task = self.hass.async_create_background_task(self._round(user_id, list_id), "doable microsoft round")
            self._rounds[user_id] = task
            try:
                return await task
            except asyncio.CancelledError:
                current = asyncio.current_task()
                if current is not None and current.cancelling():
                    raise
                _LOGGER.info("Microsoft To Do round stopped")
                return {"status": "stopped"}
            finally:
                self._rounds.pop(user_id, None)
                if not self._rounds and self._again and self._unsubs:
                    # A round with nothing new makes no writes, so this settles after one more.
                    self._again = False
                    self._changed()

    async def _round(self, user_id: str, list_id: str | None = None) -> dict[str, Any]:
        account = await self.store.async_run(Database.ms_account, user_id)
        if account is None:
            return {"status": "not_linked"}
        if account.get("paused"):
            return {"status": "paused"}
        started = time.monotonic()
        had_token = user_id in self._tokens
        try:
            try:
                problems = await self._run(user_id, account, True, list_id)
            except AuthError:
                if not had_token:
                    raise
                # The saved access token was refused before it expired: get a new one once.
                self._tokens.pop(user_id, None)
                problems = await self._run(user_id, account, False, list_id)
        except AuthError as err:
            _LOGGER.warning("Microsoft sign-in for a Do-able user needs renewing: %s", err)
            await self.store.async_run(Database.ms_set_status, user_id, None, "sign_in_again")
            return {"status": "error", "error": "sign_in_again"}
        except (GraphError, aiohttp.ClientError, OSError, TimeoutError) as err:
            # aiohttp's ClientError covers a dropped connection or a cut-off answer, which are
            # not OSErrors; uncaught, the round would end without saving its status.
            _LOGGER.warning("Microsoft To Do sync failed: %s", err)
            await self.store.async_run(Database.ms_set_status, user_id, None, str(err)[:200])
            return {"status": "error", "error": str(err)[:200]}
        if problems:
            await self.store.async_run(Database.ms_set_status, user_id, _now(), "; ".join(problems)[:200])
            _LOGGER.info("Microsoft To Do round took %.1fs: %s", time.monotonic() - started, problems)
            return {"status": "error", "error": "; ".join(problems)[:200]}
        await self.store.async_run(Database.ms_set_status, user_id, _now(), None)
        _LOGGER.debug("Microsoft To Do round took %.1fs", time.monotonic() - started)
        return {"status": "ok"}

    async def _run(self, user_id: str, account: dict[str, Any], cached: bool, list_id: str | None = None) -> list[str]:
        """The lists step, then every paired list (or only list_id), PARALLEL_LISTS at once. Returns problems."""
        session = async_get_clientsession(self.hass)
        client = GraphClient(session, await self._access_token(user_id, account, cached), str(self.tz))
        await self._sync_lists(user_id, client)
        pairs = await self.store.async_run(Database.ms_list_maps, user_id)
        if list_id is not None:
            pairs = [p for p in pairs if p["list_id"] == list_id]
        gate = asyncio.Semaphore(PARALLEL_LISTS)

        async def one(pair: dict[str, Any]) -> str | None:
            async with gate:
                return await self._sync_list(user_id, client, pair)

        # Every list finishes its own round (none is stopped halfway by another's error);
        # then the first error, a sign-in error before others, fails the round as before.
        results = await asyncio.gather(*(one(p) for p in pairs), return_exceptions=True)
        errors = [r for r in results if isinstance(r, BaseException)]
        if errors:
            raise next((e for e in errors if isinstance(e, AuthError)), errors[0])
        return [r for r in results if r]

    async def _access_token(self, user_id: str, account: dict[str, Any], cached: bool) -> str:
        """An access token for the person: the saved one while it is valid, else a new one."""
        saved = self._tokens.get(user_id)
        if cached and saved and saved[0] == account["refresh_token"] and saved[2] > time.monotonic():
            return saved[1]
        session = async_get_clientsession(self.hass)
        token = await msgraph.refresh(session, self.tenant, self.client_id, account["refresh_token"])
        refresh_token = token.get("refresh_token") or account["refresh_token"]
        if refresh_token != account["refresh_token"]:
            await self.store.async_run(Database.ms_set_token, user_id, refresh_token)
        account["refresh_token"] = refresh_token
        try:
            lifetime = float(token.get("expires_in", 0))
        except (TypeError, ValueError):
            lifetime = 0
        if lifetime > TOKEN_MARGIN:
            self._tokens[user_id] = (refresh_token, token["access_token"], time.monotonic() + lifetime - TOKEN_MARGIN)
        else:
            self._tokens.pop(user_id, None)
        return token["access_token"]

    async def _mutate(self, user_id: str, rnd: _Round) -> None:
        """Apply the round's local ops; remember the revision each op produced for its task."""
        for start in range(0, len(rnd.ops), MAX_OPS):
            ops = rnd.ops[start : start + MAX_OPS]
            result = await self.store.async_write(Database.ms_mutate, user_id, str(uuid.uuid4()), ops)
            rnd.batches.append((result["from_rev"], result["rev"]))
            for op, owner, res in zip(ops, rnd.owners[start : start + MAX_OPS], result["results"], strict=False):
                rev = res.get("rev")
                if isinstance(rev, int):
                    rnd.revs[owner] = max(rnd.revs.get(owner, 0), rev)
                    continue
                # Not applied: an error, or a conflict because the object is gone.
                _LOGGER.warning(
                    "Microsoft To Do change not applied in Do-able (%s %s): %s %s",
                    op["op"], op["entity"], res.get("error") or res.get("reason"), res.get("message", ""),
                )
                rnd.failed.add(op["id"])
                rnd.failed_owners.add(owner)

    # -- lists ---------------------------------------------------------------------

    async def _sync_lists(self, user_id: str, client: GraphClient) -> None:
        remote_lists, _ = await client.get_all("/me/todo/lists")
        remote = {
            r["id"]: r
            for r in remote_lists
            if r.get("isOwner", True) and r.get("wellknownListName") not in ("flaggedEmails",)
        }
        await self.store.async_run(Database.ms_save_remote_lists, user_id, list(remote.values()))
        choices = await self.store.async_run(Database.ms_choices, user_id)
        inbox_id = await self.store.async_write(Database.ensure_inbox, user_id)
        local = {lst["id"]: lst for lst in await self.store.async_run(Database.ms_owned_lists, user_id)}
        pairs = await self.store.async_run(Database.ms_list_maps, user_id)
        rnd = _Round()
        _icons_out_of_names(local, rnd)
        await self._sync_list_names(user_id, client, pairs, local, remote, rnd)
        new_pairs = await self._pair_new_lists(
            client, local, remote, choices, inbox_id, {p["list_id"] for p in pairs}, {p["remote_id"] for p in pairs}, rnd
        )
        await self._mutate(user_id, rnd)
        for list_id, remote_id, name in new_pairs:
            await self.store.async_run(Database.ms_save_list_map, user_id, list_id, remote_id, name, None)

    async def _sync_list_names(
        self,
        user_id: str,
        client: GraphClient,
        pairs: list[dict[str, Any]],
        local: dict[str, dict[str, Any]],
        remote: dict[str, dict[str, Any]],
        rnd: _Round,
    ) -> None:
        """Paired lists: unpair those deleted on one side, and merge renames both ways."""
        for pair in pairs:
            lst = local.get(pair["list_id"])
            r = remote.get(pair["remote_id"])
            if r is None or lst is None or lst["deleted"]:
                # A list deleted on one side is not deleted on the other: unpair it.
                if r is not None:
                    # Deleted in Do-able: switch it off too, or the next round would bring it back.
                    await self.store.async_run(Database.ms_set_choices, user_id, [("remote", r["id"], False)])
                await self.store.async_run(Database.ms_drop_list_map, user_id, pair["list_id"])
                continue
            name = pair["name"]
            if lst["inbox_of"] is None:
                # Icon and name compare as To Do shows them: one name with the emoji in front.
                merged, to_local, to_remote = msgraph.merge(
                    ("name",),
                    {"name": msgraph.norm_list_name(pair["name"])},
                    {"name": _display(lst)},
                    {"name": msgraph.norm_list_name(r["displayName"])},
                )
                name = merged["name"]
                if to_local:
                    icon, plain = msgraph.split_list_name(name)
                    values: dict[str, Any] = {"name": plain[:200] or "Untitled list"}
                    if icon != lst["icon"]:
                        values["icon"] = icon
                    rnd.op("", "update", "list", lst["id"], values, {"name": lst["name"]})
                if to_remote:
                    await client.request("PATCH", f"/me/todo/lists/{r['id']}", {"displayName": name})
            if name != pair["name"]:
                await self.store.async_run(
                    Database.ms_save_list_map, user_id, pair["list_id"], pair["remote_id"], name, pair["delta_link"]
                )

    @staticmethod
    async def _pair_new_lists(
        client: GraphClient,
        local: dict[str, dict[str, Any]],
        remote: dict[str, dict[str, Any]],
        choices: dict[tuple[str, str], bool],
        inbox_id: str,
        paired_local: set[str],
        paired_remote: set[str],
        rnd: _Round,
    ) -> list[tuple[str, str, str]]:
        """Unpaired lists: pair by name, create in Do-able, or create in To Do once switched on.

        Lists switched off on either side stay out. A Do-able list without a choice pairs with a
        To Do list of the same name, but is only created in To Do once it is switched on.
        Returns the new pairs as (list id, To Do list id, name).
        """
        new_pairs: list[tuple[str, str, str]] = []
        free_local = [
            lst for lst in local.values()
            if lst["id"] not in paired_local and not lst["deleted"] and lst["inbox_of"] is None
            and choices.get(("local", lst["id"])) is not False
        ]
        for r in remote.values():
            if r["id"] in paired_remote or choices.get(("remote", r["id"])) is False:
                continue
            if r.get("wellknownListName") == "defaultList":
                if inbox_id in paired_local or choices.get(("local", inbox_id)) is False:
                    continue
                new_pairs.append((inbox_id, r["id"], r["displayName"]))
                paired_local.add(inbox_id)
                continue
            icon, plain = msgraph.split_list_name(r["displayName"])
            match = next((lst for lst in free_local if lst["name"].casefold() == plain.casefold()), None)
            if match is not None:
                free_local.remove(match)
                new_pairs.append((match["id"], r["id"], _display(match)))
                continue
            list_id = str(uuid.uuid4())
            values = {"name": plain[:200] or "Untitled list"}
            if icon:
                values["icon"] = icon
            rnd.op("", "create", "list", list_id, values)
            new_pairs.append((list_id, r["id"], msgraph.list_display_name(icon, plain)))

        for lst in free_local:
            if not choices.get(("local", lst["id"])):
                continue  # native until switched on
            created = await client.request("POST", "/me/todo/lists", {"displayName": _display(lst)})
            new_pairs.append((lst["id"], created["id"], _display(lst)))
        return new_pairs

    # -- tasks -----------------------------------------------------------------------

    async def _delta(self, client: GraphClient, pair: dict[str, Any]) -> tuple[list[dict[str, Any]], str | None]:
        start = f"/me/todo/lists/{pair['remote_id']}/tasks/delta"
        if pair["delta_link"]:
            try:
                return await client.get_all(pair["delta_link"])
            except GraphError as err:
                if err.status not in (400, 404, 410):
                    raise
                _LOGGER.debug("Microsoft delta link expired, reading the whole list")
        try:
            return await client.get_all(start + "?$expand=checklistItems")
        except GraphError as err:
            if err.status != 400:
                raise
            return await client.get_all(start)

    async def _sync_list(self, user_id: str, client: GraphClient, pair: dict[str, Any]) -> str | None:
        """One round for one paired list. Returns a problem to show, if any."""
        list_id = pair["list_id"]
        items, delta_link = await self._delta(client, pair)
        # A delta can list the same task more than once (on later pages after it changed):
        # the last one is current. Taken twice it would be created twice in Do-able.
        items = list({i["id"]: i for i in items}.values())
        removed = {i["id"] for i in items if "@removed" in i}
        changed = [i for i in items if "@removed" not in i]
        changed.sort(key=lambda i: i.get("createdDateTime") or "")
        state = await self.store.async_run(Database.ms_list_state, user_id, list_id)
        rnd = _Round()
        ctx = _ListContext(self, user_id, client, f"/me/todo/lists/{pair['remote_id']}/tasks", list_id, state, rnd)
        lst = await self.store.async_run(Database.get_list, list_id)
        ctx.shopping = bool(lst and lst.get("kind") == "shopping")

        try:
            ctx.take_remote_deletes(removed)
            await ctx.take_remote_changes(changed)
            free = await ctx.take_new_remote(changed)
            await ctx.push_local_changes()
            await ctx.push_new_local(free)
        except Exception:
            await self._save_sent_new(user_id, rnd)
            raise

        await self._mutate(user_id, rnd)
        await self._save_pairs(user_id, rnd)
        problem, deleted = await self._delete_remote(user_id, ctx, pair)
        if rnd.failed:
            problem = problem or f"{len(rnd.failed_owners)} tasks from To Do not saved in list {pair['name']}"
        if ctx.skipped:
            problem = problem or (
                f"{ctx.skipped} task{'s' if ctx.skipped > 1 else ''} couldn't sync with To Do in list {pair['name']}"
            )
        # Read the same changes again next round when anything went wrong, so nothing is skipped.
        if ctx.refetch:
            next_link = None
        elif rnd.failed or ctx.hold_delta:
            next_link = pair["delta_link"]
        else:
            next_link = delta_link or pair["delta_link"]
        await self.store.async_run(Database.ms_save_list_map, user_id, list_id, pair["remote_id"], pair["name"], next_link)
        _LOGGER.info(
            "Microsoft To Do list synced: %d changes read, %d ops, %d not applied, %d deleted in To Do, %d held back",
            len(items), len(rnd.ops), len(rnd.failed), deleted, len(rnd.remote_deletes) - deleted,
        )
        return problem

    async def _save_sent_new(self, user_id: str, rnd: _Round) -> None:
        """A round that fails halfway still keeps the pairings of tasks it created or replaced in To Do.

        They need nothing applied in Do-able. Unpaired, the next round would take each for a new
        task from To Do: paired again by title if still there, but brought back as a copy if it
        was deleted (or completed) in Do-able meanwhile.
        """
        if not rnd.sent_new:
            return
        ids = {p["task_id"] for p in rnd.sent_new}
        steps = [s for s in rnd.steps if s["task_id"] in ids and s["task_id"] not in {x["task_id"] for x in rnd.sent_steps}]
        steps += rnd.sent_steps
        await self.store.async_run(Database.ms_save_pairs, user_id, rnd.sent_new, steps, [], [])

    async def _save_pairs(self, user_id: str, rnd: _Round) -> None:
        """Keep only pairings whose changes were applied in Do-able.

        A task that failed to be created must never be paired: the next round would take it as
        deleted in Do-able.
        """
        lost = {tid for tid in rnd.created_local if tid in rnd.failed}
        pairs = [
            p for p in rnd.tasks
            if p["task_id"] not in lost and (p["task_id"] not in rnd.failed_owners or p["task_id"] in rnd.created_local)
        ]
        # A task this round changed is synced up to that change, unless someone else changed it
        # too after the round read it: then that edit must still go to To Do next round.
        since = {p["task_id"]: p["synced_rev"] for p in pairs if rnd.revs.get(p["task_id"], 0) > p["synced_rev"]}
        edited = (
            await self.store.async_run(Database.ms_edited_meanwhile, user_id, since, rnd.batches) if since else set()
        )
        for p in pairs:
            if p["task_id"] not in edited:
                p["synced_rev"] = max(p["synced_rev"], rnd.revs.get(p["task_id"], 0))
        steps = [s for s in rnd.steps if s["task_id"] not in lost and s["step_id"] not in rnd.failed]
        await self.store.async_run(Database.ms_save_pairs, user_id, pairs, steps, rnd.drop_tasks, rnd.drop_steps)

    async def _delete_remote(self, user_id: str, ctx: _ListContext, pair: dict[str, Any]) -> tuple[str | None, int]:
        """Delete in To Do what was deleted or moved away in Do-able, within the safety limit.

        Returns a problem to show (deletes held back) and how many were deleted.
        """
        rnd, tasks = ctx.rnd, ctx.tasks
        if not rnd.remote_deletes:
            return None, 0
        # Tasks moved to another synced list: they are created there once they are gone from here.
        synced = {p["list_id"] for p in await self.store.async_run(Database.ms_list_maps, user_id)}
        moved = {tid for tid, _ in rnd.remote_deletes if tid in tasks and not tasks[tid]["deleted"]
                 and tasks[tid]["list_id"] in synced - {ctx.list_id}}
        # Only open tasks count towards the safety limit: completed ones are removed in bulk on
        # purpose (Remove duplicate completed items), and a mass delete by mistake hits open ones.
        # Moved ones don't count either: To Do gets them back in their new list.
        open_deletes = [
            tid for tid, _ in rnd.remote_deletes
            if tid not in moved and (tid not in tasks or tasks[tid]["completed_at"] is None)
        ]
        if len(open_deletes) > MAX_REMOTE_DELETES:
            _LOGGER.warning(
                "Microsoft To Do sync wants to delete %d tasks of one list in To Do; not deleting any",
                len(rnd.remote_deletes),
            )
            return f"{len(rnd.remote_deletes)} deletes in To Do held back for list {pair['name']}", 0
        for _tid, rid in rnd.remote_deletes:
            await ctx.delete_remote(rid)
        await self.store.async_run(Database.ms_save_pairs, user_id, [], [], [tid for tid, _ in rnd.remote_deletes], [])
        if moved:
            self._again = True  # the new list may have synced already: send them there right after
        return None, len(rnd.remote_deletes)


def _display(lst: dict[str, Any]) -> str:
    """A Do-able list's icon and name as one To Do list name."""
    return msgraph.list_display_name(lst["icon"], lst["name"])


def _icons_out_of_names(local: dict[str, dict[str, Any]], rnd: _Round) -> None:
    """Move an emoji at the start of a list's name into its icon.

    Lists synced before icons were split out kept To Do's emoji in the name, some with the
    same emoji as their icon too. The app never puts one in a name.
    """
    for lst in local.values():
        if lst["deleted"] or lst["inbox_of"] is not None:
            continue
        icon, name = msgraph.split_list_name(lst["name"])
        if icon:
            rnd.op("", "update", "list", lst["id"], {"icon": icon, "name": name}, {"name": lst["name"]})
            lst["icon"], lst["name"] = icon, name


def _time(value: str | None) -> datetime | None:
    """A saved or Graph time as an aware datetime; None when missing or unreadable."""
    try:
        at = datetime.fromisoformat(value or "")
    except ValueError:
        return None
    return at if at.tzinfo else at.replace(tzinfo=UTC)


def _must_replace(to_remote: dict[str, Any], merged: dict[str, Any], remote: dict[str, Any]) -> bool:
    """True when a change can only reach To Do by replacing the task (Graph can't update a repeat)."""
    if "recurrence" in to_remote and msgraph.pattern_from_rrule(merged["recurrence"], merged["due"]) is not KEEP:
        return True
    return "due" in to_remote and remote.get("recurrence") is not None


def _sync_copy(t: dict[str, Any], paired: list[dict[str, Any]], user_id: str) -> bool:
    """True when t is an unpaired copy of a paired task that sync created at the same moment."""
    if t["created_by"] != user_id:
        return False
    try:
        at = datetime.fromisoformat(t["created_at"])
    except (TypeError, ValueError):
        return False
    same = ("title", "notes", "important", "due", "recurrence")
    for p in paired:
        if p["id"] == t["id"] or p["created_by"] != user_id:
            continue
        if any(p[k] != t[k] for k in same) or (p["completed_at"] is None) != (t["completed_at"] is None):
            continue
        try:
            if abs((datetime.fromisoformat(p["created_at"]) - at).total_seconds()) <= 2:
                return True
        except (TypeError, ValueError):
            continue
    return False


class _ListContext:
    """The work on one list in one round."""

    def __init__(self, sync: MsSync, user_id, client: GraphClient, base_url: str, list_id: str, state, rnd: _Round):
        self.sync = sync
        self.user_id = user_id
        self.client = client
        self.base_url = base_url
        self.list_id = list_id
        self.state = state
        self.rnd = rnd
        self.tz = sync.tz
        self.shopping = False  # a shopping list: quantities travel in the title, "Milk (16 oz)"
        # Repeating tasks completed this round. Completing one makes a next occurrence on both
        # sides (Do-able's _repeat, and To Do itself), and the two must pair, not be copied across.
        self.done_here: set[str] = set()  # completed in Do-able, sent to To Do now
        self.done_there: dict[str, str] = {}  # completed in To Do: title as To Do shows it -> task id
        positions = [t["position"] for t in state["tasks"].values() if t["position"]]
        self.first_position = min(positions) if positions else None
        self.tasks: dict[str, dict[str, Any]] = state["tasks"]
        self.maps: dict[str, dict[str, Any]] = state["maps"]
        self.by_remote = {m["remote_id"]: tid for tid, m in self.maps.items()}
        self.done: set[str] = set()  # paired tasks this round has already dealt with
        self.refetch = False  # a pairing was wrong: read the whole list next round
        self.skipped = 0  # tasks To Do rejected, tried again next round
        self.hold_delta = False  # a change from To Do was not taken: read it again next round

    # -- the phases of one list's round, in order ----------------------------------

    def live_here(self, tid: str) -> bool:
        t = self.tasks.get(tid)
        return t is not None and not t["deleted"] and t["list_id"] == self.list_id

    async def _guarded(self, work, *args, from_remote: bool) -> None:
        """One task's Graph writes. A task To Do rejects is retried next round, not the whole list."""
        try:
            await work(*args)
        except GraphError as err:
            if isinstance(err, AuthError) or err.status in (401, 403, 429) or err.status >= 500:
                raise
            _LOGGER.warning("Microsoft To Do rejected a change to one task (%s); trying it again next round", err)
            self.skipped += 1
            self.hold_delta = self.hold_delta or from_remote

    def _gone_here(self, tid: str, rid: str) -> None:
        """A paired task no longer in this list in Do-able.

        Only a task that is really deleted or moved to another list is deleted in To Do.
        A missing row means the pairing is wrong: forget it and read the list again in full,
        so the task in To Do is picked up as new instead of deleted.
        """
        t = self.tasks.get(tid)
        if t is not None and (t["deleted"] or t["list_id"] != self.list_id):
            self.rnd.remote_deletes.append((tid, rid))
            return
        _LOGGER.warning("Microsoft To Do pairing without a task in Do-able; not deleting it in To Do")
        self.rnd.drop_tasks.append(tid)
        self.refetch = True

    def take_remote_deletes(self, removed: set[str]) -> None:
        """Deleted in Microsoft."""
        for rid in removed:
            tid = self.by_remote.get(rid)
            if tid is None:
                continue
            self.done.add(tid)
            self.rnd.drop_tasks.append(tid)
            if self.live_here(tid):
                self.rnd.op(tid, "delete", "task", tid)

    async def take_remote_changes(self, changed: list[dict[str, Any]]) -> None:
        """Changed in Microsoft, already paired."""
        for r in changed:
            tid = self.by_remote.get(r["id"])
            if tid is None or tid in self.done:
                continue
            self.done.add(tid)
            if not self.live_here(tid):
                self._gone_here(tid, r["id"])
                continue
            await self._guarded(self.reconcile, self.tasks[tid], r, self.maps[tid], from_remote=True)

    async def take_new_remote(self, changed: list[dict[str, Any]]) -> list[dict[str, Any]]:
        """New in Microsoft: pair with an unpaired task of the same title, or create one.

        Returns the unpaired Do-able tasks left over.
        """
        free = [
            t for t in self.tasks.values()
            if self.live_here(t["id"]) and t["id"] not in self.maps and t["id"] not in self.done
            and t["id"] not in self.state["elsewhere"]  # moved here, its old copy not yet deleted in To Do
        ]
        new = [(r, msgraph.task_from_remote(r, self.tz)) for r in changed if r["id"] not in self.by_remote]
        matches: dict[str, dict[str, Any]] = {}
        for r, fields in new:
            same = [
                t for t in free
                if self._same_title(t, fields["title"])
                and (t["completed_at"] is not None) == fields["done"]
            ]
            match = next((t for t in same if t["due"] == fields["due"]), same[0] if same else None)
            if match is not None:
                free.remove(match)
                matches[r["id"]] = match
        finished = await self._match_finished([(r, f) for r, f in new if not f["done"] and r["id"] not in matches])
        for r, fields in new:
            match = matches.get(r["id"]) or finished.get(r["id"])
            if match is not None and match["deleted"]:
                self._delete_copy(match, r, fields)
            elif match is not None:
                if match in free:
                    free.remove(match)
                self.done.add(match["id"])
                await self._guarded(self.reconcile, match, r, None, from_remote=True)
            else:
                # To Do's own next occurrence of a repeating task completed there this round takes
                # the id Do-able gives its next occurrence, so the two are one task, not two.
                next_id = self.next_occurrence_for(fields)
                self._read_quantity(fields)
                await self.create_local(r, fields, next_id or self.next_occurrence_for(fields))
        return free

    async def _match_finished(self, new: list[tuple[dict[str, Any], dict[str, Any]]]) -> dict[str, dict[str, Any]]:
        """Open tasks new in To Do that are a task already completed or deleted in Do-able.

        That happens when the task reached To Do but the pairing was never saved (To Do made it
        and the answer was lost), or when To Do made the next occurrence of a repeating task that
        was finished here meanwhile. Taken as new, it would come back. Only a To Do task last
        changed before the one here was finished counts; one added or opened again later is new.
        Returns the Do-able task by To Do id.
        """
        titles = {fields["title"] for _, fields in new}
        gone = [
            t for t in self.tasks.values()
            if t["list_id"] == self.list_id and t["id"] not in self.maps and t["id"] not in self.done
            and t["id"] not in self.state["elsewhere"] and (t["deleted"] or t["completed_at"])
            and any(self._same_title(t, title) for title in titles)
        ]
        if not gone:
            return {}
        deleted_at = await self.sync.store.async_run(Database.ms_deleted_at, [t["id"] for t in gone if t["deleted"]])
        next_ids = {next_occurrence_id(tid) for tid in self.maps}
        out: dict[str, dict[str, Any]] = {}
        for r, fields in new:
            created = _time(r.get("createdDateTime"))
            changed = _time(r.get("lastModifiedDateTime")) or created
            if created is None or changed is None:
                continue
            for t in gone:
                if not self._same_title(t, fields["title"]):
                    continue
                here = _time(t["created_at"])
                # A deleted task is deleted in To Do as well, so there the copy must also be
                # younger than the task here: never something To Do had on its own before.
                if t["deleted"] and (here is None or created < here - CLOCK_LEEWAY):
                    continue
                finished = _time(deleted_at.get(t["id"]) if t["deleted"] else t["completed_at"])
                next_one = t["id"] in next_ids and fields["recurrence"] is not None and fields["due"] == t["due"]
                if next_one or (finished is not None and changed <= finished + CLOCK_LEEWAY):
                    gone.remove(t)
                    out[r["id"]] = t
                    break
        return out

    def _delete_copy(self, t: dict[str, Any], r: dict[str, Any], fields: dict[str, Any]) -> None:
        """Delete in To Do its copy of a task deleted in Do-able; paired, so a failed delete is tried again."""
        self.done.add(t["id"])
        snapshot = {k: None if v is KEEP else v for k, v in fields.items()}
        self.rnd.tasks.append(
            {"task_id": t["id"], "list_id": self.list_id, "remote_id": r["id"], "synced_rev": t["sync_rev"], "snapshot": snapshot}
        )
        self.rnd.remote_deletes.append((t["id"], r["id"]))

    async def push_local_changes(self) -> None:
        """Changed in Do-able only, or deleted or moved away in Do-able."""
        for tid, m in self.maps.items():
            if tid in self.done:
                continue
            if not self.live_here(tid):
                self._gone_here(tid, m["remote_id"])
                continue
            if self.tasks[tid]["sync_rev"] > m["synced_rev"]:
                await self._guarded(self.reconcile, self.tasks[tid], None, m, from_remote=False)

    async def push_new_local(self, free: list[dict[str, Any]]) -> None:
        """New in Do-able, except copies an earlier round made by mistake.

        (A task listed twice in one delta was created twice; only one of them is paired.)
        """
        paired_here = [self.tasks[tid] for tid in self.maps if self.live_here(tid)]
        for t in self.not_waiting(free):
            if _sync_copy(t, paired_here, self.user_id):
                _LOGGER.info("Removing a task Microsoft To Do sync created twice")
                self.rnd.op(t["id"], "delete", "task", t["id"])
                continue
            await self._guarded(self.create_remote, t, from_remote=False)

    # -- one task --------------------------------------------------------------------

    def _new_task_body(self, fields: dict[str, Any]) -> dict[str, Any]:
        """A Graph body to create a task from our sync fields (no empty repeat or reminder)."""
        body = msgraph.task_to_remote(fields, self.tz, fields["due"])
        if body.get("recurrence") is None:
            body.pop("recurrence", None)
        if not fields["reminder"]:
            body.pop("isReminderOn", None)
        return body

    async def delete_remote(self, remote_id: str) -> None:
        await self._delete(f"{self.base_url}/{remote_id}")

    async def _delete(self, url: str) -> None:
        """Delete in To Do; something already gone there is fine."""
        try:
            await self.client.request("DELETE", url)
        except GraphError as err:
            if err.status != 404:
                raise

    def _same_title(self, t: dict[str, Any], remote_title: str) -> bool:
        """Whether a task and a To Do title are the same item ("Eggs" with quantity 3 is "Eggs 3")."""
        if quantity.join(t["title"], t.get("quantity")).strip() == remote_title:
            return True
        return self.shopping and (t["title"], t.get("quantity")) == quantity.parse(remote_title)

    def _read_quantity(self, remote: dict[str, Any], *known: str) -> None:
        """Put a quantity typed in a shopping list's To Do title in the form Do-able shows it.

        "Eggs 3" reads as "Eggs (3)", so it compares equal to the item here and To Do can keep it
        as typed. A title already known in that exact form was not just typed there: it stays.
        """
        if self.shopping and remote["title"] not in known:
            remote["title"] = quantity.join(*quantity.parse(remote["title"]))

    def _local_values(self, t: dict[str, Any], to_local: dict[str, Any], r: dict[str, Any] | None):
        values: dict[str, Any] = {}
        base: dict[str, Any] = {}
        for field, value in to_local.items():
            if field == "reminder":
                continue
            if field == "done":
                values["completed_at"] = msgraph.completed_at_from_remote(r or {}, self.tz) if value else None
                base["completed_at"] = t["completed_at"]
            elif field == "title" and (self.shopping or t.get("quantity")):
                values["title"], values["quantity"] = quantity.split(value)
                base["title"], base["quantity"] = t["title"], t.get("quantity")
            else:
                values[field] = value
                base[field] = bool(t[field]) if field == "important" else t[field]
        return values, base

    def _remote_body(self, to_remote: dict[str, Any], merged: dict[str, Any]) -> dict[str, Any]:
        body = msgraph.task_to_remote(to_remote, self.tz, merged.get("due"))
        if "recurrence" in body and body["recurrence"] and "dueDateTime" not in body:
            body.update(msgraph.task_to_remote({"due": merged["due"]}, self.tz, merged["due"]))
        return body

    async def reconcile(self, t: dict[str, Any], r: dict[str, Any] | None, m: dict[str, Any] | None) -> None:
        """Merge one paired task (r is None when only Do-able changed)."""
        local = msgraph.task_from_local(t, t["remind_at"])
        remote = msgraph.task_from_remote(r, self.tz) if r is not None else dict(m["snapshot"])  # type: ignore[index]
        if r is not None:
            self._read_quantity(remote, local["title"], *([m["snapshot"]["title"]] if m else []))
        merged, to_local, to_remote = msgraph.merge(TASK_FIELDS, m["snapshot"] if m else None, local, remote)
        remote_id = r["id"] if r is not None else m["remote_id"]  # type: ignore[index]
        replace = bool(to_remote) and _must_replace(to_remote, merged, remote)
        if to_remote and not replace:
            await self.client.request("PATCH", f"{self.base_url}/{remote_id}", self._remote_body(to_remote, merged))
        if t["recurrence"]:
            if to_remote.get("done"):
                self.done_here.add(t["id"])
            elif to_local.get("done"):
                self.done_there[merged["title"]] = t["id"]
        values, base = self._local_values(t, to_local, r)
        if values:
            self.rnd.op(t["id"], "update", "task", t["id"], values, base)
        if "reminder" in to_local:
            self._reminder_op(t["id"], to_local["reminder"])
        items = await self._checklist(r, remote_id)
        await self._steps(t, remote_id, items)
        if replace:
            remote_id = await self.replace_remote(t, merged, r, remote_id, keep_body="notes" not in to_remote)
            if m is not None:
                # With the values agreed before: nothing of this round is applied in Do-able if it fails.
                self.rnd.sent_new.append({**m, "remote_id": remote_id})
        self.rnd.tasks.append(
            {"task_id": t["id"], "list_id": self.list_id, "remote_id": remote_id, "synced_rev": t["sync_rev"], "snapshot": merged}
        )

    async def replace_remote(
        self, t: dict[str, Any], merged: dict[str, Any], r: dict[str, Any] | None, old_id: str, keep_body: bool = True
    ) -> str:
        """Put a new copy of a task in To Do in place of the old one; returns its id.

        Graph rejects any update to a task's repeat, and moves a repeating task to its next
        occurrence instead of taking a new due date, but it creates repeating tasks fine. The old
        copy is deleted only once the new one and its steps exist. merged is updated to what To Do
        stored.
        """
        old_url = f"{self.base_url}/{old_id}"
        old = r if r is not None and "body" in r else await self.client.request("GET", old_url)
        body = self._new_task_body(merged)
        if keep_body and old.get("body"):
            # Notes not changed in Do-able: the copy keeps To Do's own body, formatted notes
            # included (Do-able can't read those, so merged holds no value for them).
            body["body"] = old["body"]
        if old.get("categories"):
            body["categories"] = old["categories"]
        want = merged["due"]
        created = await self.client.request("POST", self.base_url, body)
        try:
            got = msgraph.task_from_remote(created, self.tz)["due"]
            if want and got != want and "recurrence" in body:
                # To Do can shift a repeating task's due date by the time zone; UTC dates are kept.
                await self.delete_remote(created["id"])
                body["dueDateTime"] = {"dateTime": f"{want}T00:00:00", "timeZone": "UTC"}
                created = await self.client.request("POST", self.base_url, body)
                got = msgraph.task_from_remote(created, self.tz)["due"]
            if got != want:
                # Take To Do's date, so the two agree and the task is not replaced again next round.
                _LOGGER.warning("Microsoft To Do stored a different due date for a repeating task; using it")
                self.rnd.op(t["id"], "update", "task", t["id"], {"due": got}, {"due": t["due"]})
                merged["due"] = got
            items, _ = await self.client.get_all(f"{old_url}/checklistItems")
            moved: dict[str, str] = {}
            for i in items:
                item = await self.client.request(
                    "POST", f"{self.base_url}/{created['id']}/checklistItems",
                    {"displayName": i.get("displayName") or "", "isChecked": bool(i.get("isChecked"))},
                )
                moved[i["id"]] = item["id"]
            await self.delete_remote(old_id)
        except Exception:
            try:
                await self.delete_remote(created["id"])
            except Exception:  # noqa: BLE001
                _LOGGER.warning("Could not remove a half-made copy of a task in Microsoft To Do")
            raise
        self.rnd.sent_steps += [
            {**sm, "remote_id": moved[sm["remote_id"]]}
            for sm in self.state["step_maps"].values() if sm["task_id"] == t["id"] and sm["remote_id"] in moved
        ]
        for s in self.rnd.steps:
            if s["task_id"] == t["id"] and s["remote_id"] in moved:
                s["remote_id"] = moved[s["remote_id"]]
        return created["id"]

    def _reminder_op(self, task_id: str, at: str | None) -> None:
        if at:
            self.rnd.op(task_id, "update", "reminder", task_id, {"remind_at": at})
        else:
            self.rnd.op(task_id, "delete", "reminder", task_id)

    async def _checklist(self, r: dict[str, Any] | None, remote_id: str) -> list[dict[str, Any]]:
        if r is not None and "checklistItems" in r:
            return r["checklistItems"]
        items, _ = await self.client.get_all(f"{self.base_url}/{remote_id}/checklistItems")
        return items

    async def _steps(self, t: dict[str, Any], remote_id: str, items: list[dict[str, Any]]) -> None:
        steps = {s["id"]: s for s in self.state["steps"].get(t["id"], [])}
        smaps = {sid: sm for sid, sm in self.state["step_maps"].items() if sm["task_id"] == t["id"]}
        remote = {i["id"]: i for i in items}
        paired_remote = {sm["remote_id"] for sm in smaps.values()}
        url = f"{self.base_url}/{remote_id}/checklistItems"
        for sid, sm in smaps.items():
            s = steps.get(sid)
            i = remote.get(sm["remote_id"])
            if s is None or s["deleted"]:
                if i is not None:
                    await self._delete(f"{url}/{i['id']}")
                self.rnd.drop_steps.append(sid)
                continue
            if i is None:
                self.rnd.op(t["id"], "delete", "step", sid)
                self.rnd.drop_steps.append(sid)
                continue
            merged, to_local, to_remote = msgraph.merge(
                STEP_FIELDS, sm["snapshot"], msgraph.step_from_local(s), msgraph.step_from_remote(i)
            )
            if to_remote:
                await self.client.request("PATCH", f"{url}/{i['id']}", msgraph.step_to_remote(to_remote))
            if to_local:
                self.rnd.op(t["id"], "update", "step", sid, dict(to_local))
            self.rnd.steps.append({"step_id": sid, "task_id": t["id"], "remote_id": i["id"], "snapshot": merged})

        free = [s for s in steps.values() if s["id"] not in smaps and not s["deleted"]]
        last = max((s["position"] for s in steps.values() if s["position"]), default=None)
        for i in items:
            if i["id"] in paired_remote:
                continue
            fields = msgraph.step_from_remote(i)
            match = next((s for s in free if s["title"].strip() == fields["title"]), None)
            if match is not None:
                free.remove(match)
                merged, to_local, to_remote = msgraph.merge(STEP_FIELDS, None, msgraph.step_from_local(match), fields)
                if to_local:
                    self.rnd.op(t["id"], "update", "step", match["id"], dict(to_local))
                if to_remote:
                    await self.client.request("PATCH", f"{url}/{i['id']}", msgraph.step_to_remote(to_remote))
                self.rnd.steps.append({"step_id": match["id"], "task_id": t["id"], "remote_id": i["id"], "snapshot": merged})
                continue
            step_id = str(uuid.uuid4())
            last = position_after(last)
            self.rnd.op(t["id"], "create", "step", step_id, {
                "task_id": t["id"], "title": fields["title"] or "Untitled step", "done": fields["done"], "position": last,
            })
            self.rnd.steps.append({"step_id": step_id, "task_id": t["id"], "remote_id": i["id"], "snapshot": fields})
        for s in free:
            fields = msgraph.step_from_local(s)
            created = await self.client.request("POST", url, msgraph.step_to_remote(fields))
            self.rnd.steps.append({"step_id": s["id"], "task_id": t["id"], "remote_id": created["id"], "snapshot": fields})

    def not_waiting(self, tasks: list[dict[str, Any]]) -> list[dict[str, Any]]:
        """Tasks new in Do-able to send to To Do now.

        Do-able's next occurrence of a task just completed in Do-able waits a round: To Do makes
        its own, which pairs with it by title next round. If To Do makes none, it goes then.
        """
        waiting: set[str] = set()
        for tid in self.done_here:
            # If that next one was completed too, the one after it waits as well, and so on.
            while (tid := next_occurrence_id(tid)) in self.tasks and tid not in waiting:
                waiting.add(tid)
        return [t for t in tasks if t["id"] not in waiting]

    def next_occurrence_for(self, fields: dict[str, Any]) -> str | None:
        """Do-able's id for an open task from To Do that is the next occurrence of one completed there now."""
        after = None if fields["done"] else self.done_there.get(fields["title"])
        return next_occurrence_id(after) if after else None

    async def create_local(self, r: dict[str, Any], fields: dict[str, Any], task_id: str | None = None) -> None:
        """A task new in Microsoft becomes a task in Do-able, with its steps and the person's reminder.

        task_id is given for To Do's next occurrence of a repeating task: Do-able makes that task
        itself (with the steps copied), so its steps are left to pair by title next round.
        """
        next_of_repeat = task_id is not None
        task_id = task_id or str(uuid.uuid4())
        # New tasks go on top, as in the app; they come oldest first, so the newest ends on top.
        self.first_position = position_before(self.first_position)
        values: dict[str, Any] = {
            "list_id": self.list_id,
            "title": fields["title"] or "Untitled task",
            "position": self.first_position,
            "important": fields["important"],
        }
        if self.shopping:
            values["title"], values["quantity"] = quantity.split(values["title"])
        snapshot = dict(fields)
        if fields["notes"] is not KEEP and fields["notes"]:
            values["notes"] = fields["notes"]
        if fields["notes"] is KEEP:
            snapshot["notes"] = ""
        if fields["due"]:
            values["due"] = fields["due"]
        if fields["recurrence"] is not KEEP and fields["recurrence"]:
            values["recurrence"] = fields["recurrence"]
        if fields["recurrence"] is KEEP:
            snapshot["recurrence"] = None
        if fields["done"]:
            values["completed_at"] = msgraph.completed_at_from_remote(r, self.tz)
        self.rnd.op(task_id, "create", "task", task_id, values)
        self.rnd.created_local.add(task_id)
        if fields["reminder"]:
            self._reminder_op(task_id, fields["reminder"])
        items = [] if next_of_repeat else await self._checklist(r, r["id"])
        last = None
        for i in items:
            step = msgraph.step_from_remote(i)
            step_id = str(uuid.uuid4())
            last = position_after(last)
            self.rnd.op(task_id, "create", "step", step_id, {
                "task_id": task_id, "title": step["title"] or "Untitled step", "done": step["done"], "position": last,
            })
            self.rnd.steps.append({"step_id": step_id, "task_id": task_id, "remote_id": i["id"], "snapshot": step})
        self.rnd.tasks.append(
            {"task_id": task_id, "list_id": self.list_id, "remote_id": r["id"], "synced_rev": 0, "snapshot": snapshot}
        )

    async def create_remote(self, t: dict[str, Any]) -> None:
        """A task new in Do-able is created in Microsoft, with its steps."""
        fields = msgraph.task_from_local(t, t["remind_at"])
        body = self._new_task_body(fields)
        created = await self.client.request("POST", self.base_url, body)
        # Paired before its steps are sent: if one fails, the next round sends the missing ones.
        pair = {
            "task_id": t["id"], "list_id": self.list_id, "remote_id": created["id"],
            "synced_rev": t["sync_rev"], "snapshot": fields,
        }
        self.rnd.tasks.append(pair)
        self.rnd.sent_new.append(pair)
        url = f"{self.base_url}/{created['id']}/checklistItems"
        for s in self.state["steps"].get(t["id"], []):
            if s["deleted"]:
                continue
            step = msgraph.step_from_local(s)
            item = await self.client.request("POST", url, msgraph.step_to_remote(step))
            self.rnd.steps.append({"step_id": s["id"], "task_id": t["id"], "remote_id": item["id"], "snapshot": step})
