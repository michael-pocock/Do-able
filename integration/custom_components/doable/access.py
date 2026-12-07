"""The one membership check.

Every command, every change sent to a client and every subscription event is
filtered through this class. Do not query list_members for permission
anywhere else.
"""

from __future__ import annotations

import sqlite3


class Access:
    """Answers "may this user see this list?"."""

    def __init__(self, conn: sqlite3.Connection) -> None:
        self._conn = conn

    def is_member(self, user_id: str | None, list_id: str | None) -> bool:
        """True if the user is a current member (or owner) of the list."""
        if not user_id or not list_id:
            return False
        row = self._conn.execute(
            "SELECT 1 FROM list_members WHERE list_id = ? AND user_id = ? AND removed = 0",
            (list_id, user_id),
        ).fetchone()
        return row is not None

    def active_lists(self, user_id: str) -> set[str]:
        """Ids of all lists the user is a current member of."""
        rows = self._conn.execute(
            "SELECT list_id FROM list_members WHERE user_id = ? AND removed = 0", (user_id,)
        )
        return {r[0] for r in rows}
