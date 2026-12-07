"""Tables for Microsoft To Do sync: linked accounts and which rows pair with which.

None of this is sent to phones and none of it is in the changes log.
"""

from __future__ import annotations

from datetime import UTC, datetime
import json
from typing import Any

MS_SCHEMA = """
CREATE TABLE ms_accounts (
    user_id TEXT PRIMARY KEY,
    refresh_token TEXT NOT NULL,
    account TEXT NOT NULL DEFAULT '',
    linked_at TEXT NOT NULL,
    last_sync TEXT,
    last_error TEXT
);
CREATE TABLE ms_lists (
    user_id TEXT NOT NULL,
    list_id TEXT NOT NULL,
    remote_id TEXT NOT NULL,
    name TEXT NOT NULL,
    delta_link TEXT,
    PRIMARY KEY (user_id, list_id)
);
CREATE UNIQUE INDEX ms_lists_remote ON ms_lists (user_id, remote_id);
CREATE TABLE ms_tasks (
    user_id TEXT NOT NULL,
    task_id TEXT NOT NULL,
    list_id TEXT NOT NULL,
    remote_id TEXT NOT NULL,
    synced_rev INTEGER NOT NULL,
    snapshot TEXT NOT NULL,
    PRIMARY KEY (user_id, task_id)
);
CREATE UNIQUE INDEX ms_tasks_remote ON ms_tasks (user_id, remote_id);
CREATE TABLE ms_steps (
    user_id TEXT NOT NULL,
    step_id TEXT NOT NULL,
    task_id TEXT NOT NULL,
    remote_id TEXT NOT NULL,
    snapshot TEXT NOT NULL,
    PRIMARY KEY (user_id, step_id)
);
CREATE INDEX ms_steps_task ON ms_steps (user_id, task_id);
"""

# Schema 5: which lists a person syncs. A choice is kept per side: ("local", list id) or
# ("remote", To Do list id). Without one, a To Do list syncs, and a Do-able list syncs only
# once it is paired (by name with a To Do list) or switched on. ms_remote_lists keeps the
# names of the person's To Do lists from the last round, for the list switches.
MS_CHOICES_SCHEMA = """
CREATE TABLE ms_choices (
    user_id TEXT NOT NULL,
    side TEXT NOT NULL,
    id TEXT NOT NULL,
    enabled INTEGER NOT NULL,
    PRIMARY KEY (user_id, side, id)
);
CREATE TABLE ms_remote_lists (
    user_id TEXT NOT NULL,
    remote_id TEXT NOT NULL,
    name TEXT NOT NULL,
    wellknown TEXT,
    PRIMARY KEY (user_id, remote_id)
)
"""

SYNC_REV = """
    MAX(t.rev,
        COALESCE((SELECT MAX(s.rev) FROM steps s WHERE s.task_id = t.id), 0),
        COALESCE((SELECT r.rev FROM reminders r WHERE r.task_id = t.id AND r.user_id = :user), 0))
"""


class MsTables:
    """Mixed into Database; runs on the database thread."""

    conn: Any

    def _tx(self, work) -> Any:
        self.conn.execute("BEGIN IMMEDIATE")
        try:
            result = work()
            self.conn.execute("COMMIT")
        except Exception:
            self.conn.execute("ROLLBACK")
            raise
        return result

    # -- accounts ------------------------------------------------------------

    def ms_account(self, user_id: str) -> dict[str, Any] | None:
        row = self.conn.execute("SELECT * FROM ms_accounts WHERE user_id = ?", (user_id,)).fetchone()
        return dict(row) if row else None

    def ms_linked_users(self) -> list[str]:
        """People whose rounds run: linked and not paused."""
        return [r[0] for r in self.conn.execute("SELECT user_id FROM ms_accounts WHERE paused = 0 ORDER BY user_id")]

    def ms_set_paused(self, user_id: str, paused: bool) -> bool:
        cur = self.conn.execute("UPDATE ms_accounts SET paused = ? WHERE user_id = ?", (int(paused), user_id))
        return cur.rowcount > 0

    def ms_link(self, user_id: str, refresh_token: str, account: str) -> None:
        now = datetime.now(UTC).replace(microsecond=0).isoformat()
        self.conn.execute(
            "INSERT INTO ms_accounts (user_id, refresh_token, account, linked_at) VALUES (?, ?, ?, ?)"
            " ON CONFLICT(user_id) DO UPDATE SET refresh_token = excluded.refresh_token,"
            " account = excluded.account, linked_at = excluded.linked_at, last_error = NULL",
            (user_id, refresh_token, account, now),
        )

    def ms_set_token(self, user_id: str, refresh_token: str) -> None:
        self.conn.execute("UPDATE ms_accounts SET refresh_token = ? WHERE user_id = ?", (refresh_token, user_id))

    def ms_set_status(self, user_id: str, last_sync: str | None, last_error: str | None) -> None:
        if last_sync:
            self.conn.execute(
                "UPDATE ms_accounts SET last_sync = ?, last_error = ? WHERE user_id = ?", (last_sync, last_error, user_id)
            )
        else:
            self.conn.execute("UPDATE ms_accounts SET last_error = ? WHERE user_id = ?", (last_error, user_id))

    def ms_unlink(self, user_id: str) -> None:
        """Forget the account, its token and every pairing. Lists and tasks stay on both sides."""

        def work() -> None:
            # Which lists sync (ms_choices) is kept for when the person links again.
            for table in ("ms_steps", "ms_tasks", "ms_lists", "ms_remote_lists", "ms_accounts"):
                self.conn.execute(f"DELETE FROM {table} WHERE user_id = ?", (user_id,))

        self._tx(work)

    # -- lists ----------------------------------------------------------------

    def ms_owned_lists(self, user_id: str) -> list[dict[str, Any]]:
        """Lists the person owns (deleted ones too), which are the ones that sync."""
        rows = self.conn.execute(
            "SELECT id, name, icon, inbox_of, deleted FROM lists WHERE owner_id = ? ORDER BY created_at, id", (user_id,)
        )
        return [dict(r) | {"deleted": bool(r["deleted"])} for r in rows]

    def ms_list_maps(self, user_id: str) -> list[dict[str, Any]]:
        return [dict(r) for r in self.conn.execute("SELECT * FROM ms_lists WHERE user_id = ?", (user_id,))]

    def ms_save_list_map(self, user_id: str, list_id: str, remote_id: str, name: str, delta_link: str | None) -> None:
        self.conn.execute(
            "INSERT INTO ms_lists (user_id, list_id, remote_id, name, delta_link) VALUES (?, ?, ?, ?, ?)"
            " ON CONFLICT(user_id, list_id) DO UPDATE SET remote_id = excluded.remote_id, name = excluded.name,"
            " delta_link = excluded.delta_link",
            (user_id, list_id, remote_id, name, delta_link),
        )

    # -- which lists sync ------------------------------------------------------------

    def ms_choices(self, user_id: str) -> dict[tuple[str, str], bool]:
        rows = self.conn.execute("SELECT side, id, enabled FROM ms_choices WHERE user_id = ?", (user_id,))
        return {(r["side"], r["id"]): bool(r["enabled"]) for r in rows}

    def ms_set_choices(self, user_id: str, choices: list[tuple[str, str, bool | None]]) -> None:
        """Set (side, id, enabled) choices; None forgets one."""

        def work() -> None:
            for side, obj_id, enabled in choices:
                if enabled is None:
                    self.conn.execute(
                        "DELETE FROM ms_choices WHERE user_id = ? AND side = ? AND id = ?", (user_id, side, obj_id)
                    )
                else:
                    self.conn.execute(
                        "INSERT INTO ms_choices (user_id, side, id, enabled) VALUES (?, ?, ?, ?)"
                        " ON CONFLICT(user_id, side, id) DO UPDATE SET enabled = excluded.enabled",
                        (user_id, side, obj_id, int(enabled)),
                    )

        self._tx(work)

    def ms_save_remote_lists(self, user_id: str, lists: list[dict[str, Any]]) -> None:
        def work() -> None:
            self.conn.execute("DELETE FROM ms_remote_lists WHERE user_id = ?", (user_id,))
            for r in lists:
                self.conn.execute(
                    "INSERT INTO ms_remote_lists (user_id, remote_id, name, wellknown) VALUES (?, ?, ?, ?)",
                    (user_id, r["id"], r.get("displayName") or "", r.get("wellknownListName")),
                )

        self._tx(work)

    def ms_remote_lists(self, user_id: str) -> list[dict[str, Any]]:
        rows = self.conn.execute("SELECT * FROM ms_remote_lists WHERE user_id = ? ORDER BY name", (user_id,))
        return [dict(r) for r in rows]

    def ms_drop_list_map(self, user_id: str, list_id: str) -> None:
        def work() -> None:
            self.conn.execute(
                "DELETE FROM ms_steps WHERE user_id = ? AND task_id IN"
                " (SELECT task_id FROM ms_tasks WHERE user_id = ? AND list_id = ?)",
                (user_id, user_id, list_id),
            )
            self.conn.execute("DELETE FROM ms_tasks WHERE user_id = ? AND list_id = ?", (user_id, list_id))
            self.conn.execute("DELETE FROM ms_lists WHERE user_id = ? AND list_id = ?", (user_id, list_id))

        self._tx(work)

    # -- tasks ----------------------------------------------------------------

    def ms_list_state(self, user_id: str, list_id: str) -> dict[str, Any]:
        """Tasks of a list as sync sees them: in the list now, or paired with it at the last round."""
        params = {"user": user_id, "list": list_id}
        rows = self.conn.execute(
            f"SELECT t.*, {SYNC_REV} AS sync_rev,"
            " (SELECT r.remind_at FROM reminders r WHERE r.task_id = t.id AND r.user_id = :user AND r.deleted = 0)"
            " AS remind_at FROM tasks t WHERE t.list_id = :list"
            " OR t.id IN (SELECT task_id FROM ms_tasks WHERE user_id = :user AND list_id = :list)",
            params,
        ).fetchall()
        tasks = {r["id"]: dict(r) for r in rows}
        ids = list(tasks)
        steps: dict[str, list[dict[str, Any]]] = {i: [] for i in ids}
        for start in range(0, len(ids), 500):
            chunk = ids[start : start + 500]
            marks = ",".join("?" * len(chunk))
            for s in self.conn.execute(f"SELECT * FROM steps WHERE task_id IN ({marks}) ORDER BY position, id", chunk):
                steps[s["task_id"]].append(dict(s))
        maps = {
            r["task_id"]: dict(r) | {"snapshot": json.loads(r["snapshot"])}
            for r in self.conn.execute("SELECT * FROM ms_tasks WHERE user_id = ? AND list_id = ?", (user_id, list_id))
        }
        step_maps: dict[str, dict[str, Any]] = {}
        for start in range(0, len(ids), 500):
            chunk = ids[start : start + 500]
            marks = ",".join("?" * len(chunk))
            for r in self.conn.execute(
                f"SELECT * FROM ms_steps WHERE user_id = ? AND task_id IN ({marks})", [user_id, *chunk]
            ):
                step_maps[r["step_id"]] = dict(r) | {"snapshot": json.loads(r["snapshot"])}
        return {"tasks": tasks, "steps": steps, "maps": maps, "step_maps": step_maps}

    def ms_sync_revs(self, user_id: str, task_ids: list[str]) -> dict[str, int]:
        out: dict[str, int] = {}
        for start in range(0, len(task_ids), 500):
            chunk = task_ids[start : start + 500]
            marks = ",".join("?" * len(chunk))
            rows = self.conn.execute(
                f"SELECT t.id, {SYNC_REV.replace(':user', '?')} AS sync_rev FROM tasks t WHERE t.id IN ({marks})",
                [user_id, *chunk],
            )
            out.update({r["id"]: r["sync_rev"] for r in rows})
        return out

    def ms_save_pairs(
        self,
        user_id: str,
        tasks: list[dict[str, Any]],
        steps: list[dict[str, Any]],
        drop_tasks: list[str],
        drop_steps: list[str],
    ) -> None:
        """Store the pairings and agreed values of one round, in one transaction."""

        def work() -> None:
            for task_id in drop_tasks:
                self.conn.execute("DELETE FROM ms_steps WHERE user_id = ? AND task_id = ?", (user_id, task_id))
                self.conn.execute("DELETE FROM ms_tasks WHERE user_id = ? AND task_id = ?", (user_id, task_id))
            for step_id in drop_steps:
                self.conn.execute("DELETE FROM ms_steps WHERE user_id = ? AND step_id = ?", (user_id, step_id))
            for t in tasks:
                self.conn.execute("DELETE FROM ms_tasks WHERE user_id = ? AND remote_id = ? AND task_id != ?",
                                  (user_id, t["remote_id"], t["task_id"]))
                self.conn.execute(
                    "INSERT INTO ms_tasks (user_id, task_id, list_id, remote_id, synced_rev, snapshot)"
                    " VALUES (?, ?, ?, ?, ?, ?) ON CONFLICT(user_id, task_id) DO UPDATE SET"
                    " list_id = excluded.list_id, remote_id = excluded.remote_id,"
                    " synced_rev = excluded.synced_rev, snapshot = excluded.snapshot",
                    (user_id, t["task_id"], t["list_id"], t["remote_id"], t["synced_rev"], json.dumps(t["snapshot"])),
                )
            for s in steps:
                self.conn.execute(
                    "INSERT INTO ms_steps (user_id, step_id, task_id, remote_id, snapshot) VALUES (?, ?, ?, ?, ?)"
                    " ON CONFLICT(user_id, step_id) DO UPDATE SET task_id = excluded.task_id,"
                    " remote_id = excluded.remote_id, snapshot = excluded.snapshot",
                    (user_id, s["step_id"], s["task_id"], s["remote_id"], json.dumps(s["snapshot"])),
                )

        self._tx(work)
