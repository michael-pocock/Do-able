"""Repeat rules (iCalendar RRULE) for repeating tasks."""

from __future__ import annotations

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


def validate(rule: str) -> str:
    """Check that a rule parses and repeats daily or less often."""
    _parse(rule, datetime(2026, 1, 1))
    return rule


def next_date(rule: str, after: date) -> date | None:
    """Return the first occurrence strictly after the given date, or None if the rule has ended."""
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
