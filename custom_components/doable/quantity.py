"""Shopping item quantities, such as "16 oz", and their text form "Milk (16 oz)".

Places that only hold a title (Microsoft To Do, Home Assistant todo items) carry the quantity
at the end of the title in brackets; shopping lists read it back out.
"""

from __future__ import annotations

import re

MAX_QUANTITY = 32
_TRAILING = re.compile(rf"^(.*\S)\s*\(([^()]{{1,{MAX_QUANTITY}}})\)\s*$")


def join(title: str, quantity: str | None) -> str:
    quantity = (quantity or "").strip()
    return f"{title} ({quantity})" if quantity else title


def split(text: str) -> tuple[str, str | None]:
    """'Milk (16 oz)' -> ('Milk', '16 oz'); text without a bracketed ending is all title."""
    m = _TRAILING.match(text or "")
    if not m:
        return text, None
    return m.group(1), m.group(2).strip() or None
