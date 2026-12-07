"""Sort keys for appending, the same as the app's Positions.after."""

from __future__ import annotations

DIGITS = "0123456789ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz"


def position_after(last: str | None) -> str:
    """A key that sorts after `last` and stays short however many tasks are appended.

    The first digit of `last` that can grow is increased and the rest dropped, so a key
    only gets longer once its digits up to there are all 'z': 61 appends per digit, so
    about 15,000 tasks fit in the 255 characters a position may have.
    Never ends in '0', so a key can always be put before it.
    """
    if not last:
        return "V"
    lo = last
    for i, ch in enumerate(lo):
        d = DIGITS.find(ch)
        if 0 <= d < len(DIGITS) - 1:
            return lo[:i] + DIGITS[d + 1]
        if d < 0:
            break
    return lo + "1"
