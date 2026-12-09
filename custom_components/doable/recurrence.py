"""Repeat rules (iCalendar RRULE) for repeating tasks."""

from __future__ import annotations

import calendar
from datetime import date, datetime, timedelta

from dateutil.rrule import DAILY, MONTHLY, WEEKLY, YEARLY, rrulestr

ALLOWED_FREQS = {DAILY, WEEKLY, MONTHLY, YEARLY}
MAX_RULE_LENGTH = 200


class InvalidRule(ValueError):
    """The repeat rule cannot be used."""


def _parse(rule: str, start: datetime):
    if not isinstance(rule, str) or not rule or len(rule) > MAX_RULE_LENGTH:
        raise InvalidRule("rule must be a short RRULE string")
    if rule.upper().startswith("RRULE:"):
        rule = rule[6:]
    if "\n" in rule or "DTSTART" in rule.upper():
        raise InvalidRule("only a single RRULE without DTSTART is allowed")
    try:
        parsed = rrulestr(f"RRULE:{rule}", dtstart=start)
    except (ValueError, TypeError) as err:
        raise InvalidRule(str(err)) from err
    if parsed._freq not in ALLOWED_FREQS:  # noqa: SLF001
        raise InvalidRule("repeat at most daily")
    return parsed


def _parts(rule: str) -> dict[str, str]:
    body = rule[6:] if rule.upper().startswith("RRULE:") else rule
    return dict(p.split("=", 1) for p in body.upper().split(";") if "=" in p)


def _plain_months(rule: str) -> int | None:
    """Months between occurrences of a plain monthly or yearly rule (no BY... parts), else None."""
    parts = _parts(rule)
    freq = parts.pop("FREQ", None)
    interval = parts.pop("INTERVAL", "1")
    parts.pop("WKST", None)
    parts.pop("UNTIL", None)
    if parts or freq not in ("MONTHLY", "YEARLY") or not interval.isdigit() or int(interval) < 1:
        return None
    return int(interval) * (12 if freq == "YEARLY" else 1)


def validate(rule: str) -> str:
    """Check that a rule parses and repeats daily or less often."""
    if _parse(rule, datetime(2026, 1, 1))._count is not None:  # noqa: SLF001
        # Each next date is worked out from the last one alone, so a count would never run out.
        raise InvalidRule("COUNT is not supported; use UNTIL")
    return rule


def next_date(rule: str, after: date) -> date | None:
    """Return the first occurrence strictly after the given date, or None if the rule has ended.

    A plain monthly or yearly repeat moves to the same day in the next month or year, or to that
    month's last day when it is shorter (31 Jan -> 28 Feb), as To Do does, instead of skipping
    the months that have no such day.
    """
    months = _plain_months(rule)
    if months is not None:
        until = _parse(rule, datetime(after.year, after.month, after.day))._until  # noqa: SLF001
        year, month = divmod(after.year * 12 + after.month - 1 + months, 12)
        month += 1
        nxt = date(year, month, min(after.day, calendar.monthrange(year, month)[1]))
        return None if until is not None and nxt > until.date() else nxt
    start = datetime(after.year, after.month, after.day)
    nxt = _parse(rule, start).after(start, inc=False)
    return nxt.date() if nxt else None


def next_datetime(rule: str, after: datetime) -> datetime | None:
    """Return the first occurrence strictly after a reminder time, keeping the time of day."""
    naive = after.replace(tzinfo=None)
    nxt = _parse(rule, naive).after(naive, inc=False)
    if nxt is None:
        return None
    return nxt.replace(tzinfo=after.tzinfo)


def shift(value: datetime, days: int) -> datetime:
    """Move a datetime by whole days."""
    return value + timedelta(days=days)
