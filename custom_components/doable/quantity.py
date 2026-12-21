"""Shopping item quantities, such as "16 oz", and how they are read from text.

Places that only hold a title (Microsoft To Do, Home Assistant todo items) show the quantity
at the end of the title in brackets, "Milk (16 oz)". In shopping lists, text that someone typed
or said is read with parse(), which also knows "Milk 2", "2 milk", "milk x2" and "two milk".

The app has the same rules in ShoppingEntry.kt. Both are tested with
tests/shopping_entry_cases.json: change the two together.
"""

from __future__ import annotations

import re

MAX_QUANTITY = 32
_TRAILING = re.compile(rf"^(.*\S)\s*\(([^()]{{1,{MAX_QUANTITY}}})\)\s*$")

_WORDS = {
    "one": "1", "two": "2", "three": "3", "four": "4", "five": "5", "six": "6", "seven": "7",
    "eight": "8", "nine": "9", "ten": "10", "eleven": "11", "twelve": "12",
}
_WORD = "|".join(_WORDS)
_UNIT = (
    r"(?:oz|ounces?|lbs?|pounds?(?!\s+cake)|g|grams?|kg|mg|ml|l|cl|dl|lit(?:er|re)s?|gal|gallons?|qt|quarts?"
    r"|pt|pints?|packs?|pks?|pkgs?|packages?|packets?|bags?|box|boxes|cans?|jars?|bottles?|cartons?|dozen|doz"
    r"|bunch|bunches|loaf|loaves|pcs?|pieces?|rolls?|ct|count)\.?"
)
_AMOUNT = r"\d+/\d+|\d+(?:[.,]\d+)?"


def _re(pattern: str) -> re.Pattern[str]:
    return re.compile(pattern, re.IGNORECASE)


# "Milk x2", "milk 2x", "eggsx6"
_TIMES_AFTER = _re(r"(.+?)(?:\s+[x×]\s*|(?<=[a-z]{3})[x×])(\d+)")
_AFTER_TIMES = _re(r"(.+?)\s+(\d+)\s?[x×]")
# "2x milk", "2 x milk", "x2 milk"
_TIMES_BEFORE = _re(r"(?:(\d+)\s*[x×]|[x×]\s*(\d+))\s+(.+)")
# "16 oz milk", "3lbs butter", "two bags of rice"; "a dozen eggs", "a bag of rice"
_UNIT_BEFORE = _re(rf"(?:({_AMOUNT})\s*|({_WORD})\s+)({_UNIT})\s+(?:of\s+)?(.+)")
_ONE_UNIT_BEFORE = _re(rf"(?:(?:an?\s+)?(dozen)\s+(?:of\s+)?|an?\s+({_UNIT})\s+of\s+)(.+)")
# "2 milk", "two milk"
_BEFORE = _re(rf"(?:(\d+(?:[.,]\d+)?)|({_WORD}))\s+(.+)")
# "Milk 16 oz", "ground beef 2lbs"
_UNIT_AFTER = _re(rf"(.+?)[\s,:–-]*\s(?:({_AMOUNT})\s*|({_WORD})\s+)({_UNIT})")
# "Milk 2", "milk, 2", "milk two", "Butter2"
_AFTER = _re(rf"(.+?)(?:[\s,:–-]*\s|(?<=[a-z]{{3}}))([1-9]\d?)|(.+?)[\s,:–-]*\s({_WORD})")

# A number that starts a name or a size: "7 up", "five spice", "36 inch laces", "1 1/2 inch screws".
_NAME_START = _re(
    r"(?:(?:7|seven)\s+up\b|(?:5|five)\s+spice\b|(?:3|three)\s+bean\b|(?:4|four)\s+cheese\s"
    r"|\S+\s+(?:\d+/\d|(?:inch(?:es)?|in|ft|foot|feet|yds?|yards?|mm|cm|grain|ply|way|grit|gauge|amp|watt|volt)\b)).*"
)
# A number after one of these belongs to the name: "diapers size 3", "Omega 3", "snacks for 30".
_NAME_END = _re(
    r"(?:.*[^\w])?(?:sizes?|stage|for|and|or|to|no|number|nr|type|model|grade|step|part|page|ages?|over|under"
    r"|least|most|about|omega|wd|spf|factor|formula|heinz|vitamin|b|v|x|\d\S*)\.?|.*[#$€£+&/=×]"
)
_BARE_NUMBER = re.compile(r"\d+(?:\s|$)")
_UNIT_ONLY = _re(_UNIT)
_TIMES_WORD = _re(r"[x×]\s")


def join(title: str, quantity: str | None) -> str:
    quantity = (quantity or "").strip()
    return f"{title} ({quantity})" if quantity else title


def split(text: str) -> tuple[str, str | None]:
    """'Milk (16 oz)' -> ('Milk', '16 oz'); text without a bracketed ending is all title."""
    m = _TRAILING.match(text or "")
    if not m:
        return text, None
    return m.group(1), m.group(2).strip() or None


def parse(text: str) -> tuple[str, str | None]:
    """The name and quantity in a shopping item as someone wrote or said it."""
    t = (text or "").strip()
    name, quantity = split(t)
    if quantity:
        return name, quantity
    return _times(t) or _leading(t) or _trailing(t) or (t, None)


def _digits(number: str | None, spelled: str | None) -> str:
    return number or _WORDS[(spelled or "").lower()]


def _times(t: str) -> tuple[str, str] | None:
    if (m := _TIMES_AFTER.fullmatch(t) or _AFTER_TIMES.fullmatch(t)) and not _NAME_END.fullmatch(m[1]):
        return m[1], m[2]
    if (m := _TIMES_BEFORE.fullmatch(t)) and not _BARE_NUMBER.match(m[3]):
        return m[3], m[1] or m[2]
    return None


def _leading(t: str) -> tuple[str, str] | None:
    if m := _UNIT_BEFORE.fullmatch(t):
        return m[4], f"{_digits(m[1], m[2])} {m[3]}"
    if m := _ONE_UNIT_BEFORE.fullmatch(t):
        return m[3], f"1 {m[1] or m[2]}"
    if not (m := _BEFORE.fullmatch(t)):
        return None
    # "One a day vitamins" is a name; "2 kg" and "2 x 4 board" have no item of their own to count.
    is_name = (
        _NAME_START.fullmatch(t) or (m[2] or "").lower() == "one" or _UNIT_ONLY.fullmatch(m[3]) or _TIMES_WORD.match(m[3])
    )
    return None if is_name else (m[3], _digits(m[1], m[2]))


def _trailing(t: str) -> tuple[str, str] | None:
    if (m := _UNIT_AFTER.fullmatch(t)) and not _NAME_END.fullmatch(m[1]):
        return m[1], f"{_digits(m[2], m[3])} {m[4]}"
    if (m := _AFTER.fullmatch(t)) and not _NAME_END.fullmatch(m[1] or m[3]):
        return m[1] or m[3], _digits(m[2], m[4])
    return None
