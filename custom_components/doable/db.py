"""SQLite storage, sync log and conflict rules for Do-able.

Everything in this module is synchronous and must only run on the integration's
single database thread (see store.py). It has no Home Assistant imports so it
can be tested on its own.
"""

from __future__ import annotations

from collections.abc import Callable, Iterable
from datetime import UTC, date, datetime, timedelta
import json
import logging
import re
import sqlite3
from typing import Any
import uuid

from . import recurrence
from .access import Access
from .db_ms import MS_CHOICES_SCHEMA, MS_SCHEMA, MsTables
from .const import (
    ID_NAMESPACE,
    MAX_BIN_TASKS,
    MAX_SETTING_BYTES,
    MAX_SETTINGS,
    RETENTION_DAYS,
    ROLE_MEMBER,
    ROLE_OWNER,
)
from .positions import position_after
from .quantity import MAX_QUANTITY

# Sort keys grow when tasks are inserted between others; see positions.py.
MAX_POSITION = 255

_LOGGER = logging.getLogger(__name__)

SCHEMA_VERSION = 7

MIGRATIONS: dict[int, str] = {
    1: """
    CREATE TABLE lists (
        id TEXT PRIMARY KEY,
        name TEXT NOT NULL,
        icon TEXT,
        color TEXT,
        owner_id TEXT NOT NULL,
        inbox_of TEXT UNIQUE,
        expose_entity INTEGER NOT NULL DEFAULT 0,
        created_at TEXT NOT NULL,
        rev INTEGER NOT NULL,
        deleted INTEGER NOT NULL DEFAULT 0
    );
    CREATE TABLE list_members (
        list_id TEXT NOT NULL,
        user_id TEXT NOT NULL,
        role TEXT NOT NULL,
        rev INTEGER NOT NULL,
        removed INTEGER NOT NULL DEFAULT 0,
        PRIMARY KEY (list_id, user_id)
    );
    CREATE INDEX list_members_user ON list_members (user_id);
    CREATE TABLE list_prefs (
        user_id TEXT NOT NULL,
        list_id TEXT NOT NULL,
        group_id TEXT,
        position TEXT,
        sort TEXT,
        show_completed INTEGER NOT NULL DEFAULT 1,
        rev INTEGER NOT NULL,
        deleted INTEGER NOT NULL DEFAULT 0,
        PRIMARY KEY (user_id, list_id)
    );
    CREATE TABLE tasks (
        id TEXT PRIMARY KEY,
        list_id TEXT NOT NULL,
        title TEXT NOT NULL,
        notes TEXT NOT NULL DEFAULT '',
        important INTEGER NOT NULL DEFAULT 0,
        due TEXT,
        recurrence TEXT,
        assignee TEXT,
        position TEXT NOT NULL DEFAULT '',
        created_at TEXT NOT NULL,
        created_by TEXT,
        completed_at TEXT,
        completed_by TEXT,
        rev INTEGER NOT NULL,
        deleted INTEGER NOT NULL DEFAULT 0
    );
    CREATE INDEX tasks_list ON tasks (list_id);
    CREATE TABLE steps (
        id TEXT PRIMARY KEY,
        task_id TEXT NOT NULL,
        title TEXT NOT NULL,
        done INTEGER NOT NULL DEFAULT 0,
        position TEXT NOT NULL DEFAULT '',
        rev INTEGER NOT NULL,
        deleted INTEGER NOT NULL DEFAULT 0
    );
    CREATE INDEX steps_task ON steps (task_id);
    CREATE TABLE reminders (
        user_id TEXT NOT NULL,
        task_id TEXT NOT NULL,
        remind_at TEXT NOT NULL,
        rev INTEGER NOT NULL,
        deleted INTEGER NOT NULL DEFAULT 0,
        PRIMARY KEY (user_id, task_id)
    );
    CREATE TABLE my_day (
        user_id TEXT NOT NULL,
        task_id TEXT NOT NULL,
        date TEXT NOT NULL,
        rev INTEGER NOT NULL,
        deleted INTEGER NOT NULL DEFAULT 0,
        PRIMARY KEY (user_id, task_id)
    );
    CREATE TABLE user_settings (
        user_id TEXT NOT NULL,
        key TEXT NOT NULL,
        value TEXT NOT NULL,
        rev INTEGER NOT NULL,
        PRIMARY KEY (user_id, key)
    );
    CREATE TABLE changes (
        rev INTEGER PRIMARY KEY,
        entity TEXT NOT NULL,
        entity_id TEXT NOT NULL,
        op TEXT NOT NULL,
        list_id TEXT,
        prev_list_id TEXT,
        scope_user TEXT,
        target_user TEXT,
        fields TEXT,
        user_id TEXT,
        at TEXT NOT NULL
    );
    CREATE INDEX changes_at ON changes (at);
    CREATE TABLE applied_mutations (
        user_id TEXT NOT NULL,
        client_id TEXT NOT NULL,
        result TEXT NOT NULL,
        at TEXT NOT NULL,
        PRIMARY KEY (user_id, client_id)
    );
    """,
    2: """
    CREATE TABLE groups (
        user_id TEXT NOT NULL,
        id TEXT NOT NULL,
        name TEXT NOT NULL,
        position TEXT,
        rev INTEGER NOT NULL,
        deleted INTEGER NOT NULL DEFAULT 0,
        PRIMARY KEY (user_id, id)
    );
    """,
    3: MS_SCHEMA,
    # A person can pause Microsoft To Do sync and keep their pairings.
    4: "ALTER TABLE ms_accounts ADD COLUMN paused INTEGER NOT NULL DEFAULT 0",
    # Which lists sync with Microsoft To Do.
    5: MS_CHOICES_SCHEMA,
    # Shopping lists: a list type, and a quantity per item ("16 oz").
    6: """
    ALTER TABLE lists ADD COLUMN kind TEXT NOT NULL DEFAULT 'tasks';
    ALTER TABLE tasks ADD COLUMN quantity TEXT
    """,
    # A list setting: keep only the latest completed item of each name.
    7: "ALTER TABLE lists ADD COLUMN dedup_done INTEGER NOT NULL DEFAULT 0",
}

LIST_KINDS = ("tasks", "shopping")


class OpError(Exception):
    """An operation was refused. The code is sent to the client."""

    def __init__(self, code: str, message: str = "") -> None:
        super().__init__(message or code)
        self.code = code


# --------------------------------------------------------------------------
# Field validation


def _now() -> str:
    return datetime.now(UTC).isoformat(timespec="seconds")


def _str(max_len: int, nullable: bool = True) -> Callable[[Any], Any]:
    def check(value: Any) -> Any:
        if value is None and nullable:
            return None
        if not isinstance(value, str) or len(value) > max_len:
            raise OpError("invalid_value", f"expected text up to {max_len} characters")
        return value

    return check


def _required_str(max_len: int) -> Callable[[Any], Any]:
    inner = _str(max_len, nullable=False)

    def check(value: Any) -> Any:
        value = inner(value)
        if not value.strip():
            raise OpError("invalid_value", "must not be empty")
        return value

    return check


def _bool(value: Any) -> int:
    if not isinstance(value, bool):
        raise OpError("invalid_value", "expected true or false")
    return int(value)


def _date(nullable: bool = True) -> Callable[[Any], Any]:
    def check(value: Any) -> Any:
        if value is None and nullable:
            return None
        try:
            return date.fromisoformat(value).isoformat()
        except (TypeError, ValueError) as err:
            raise OpError("invalid_value", "expected a date YYYY-MM-DD") from err

    return check


def _datetime(nullable: bool = True) -> Callable[[Any], Any]:
    def check(value: Any) -> Any:
        if value is None and nullable:
            return None
        try:
            parsed = datetime.fromisoformat(value)
        except (TypeError, ValueError) as err:
            raise OpError("invalid_value", "expected an ISO 8601 date and time") from err
        if parsed.tzinfo is None:
            raise OpError("invalid_value", "date and time needs a UTC offset")
        return parsed.isoformat()

    return check


def _rule(value: Any) -> Any:
    if value is None:
        return None
    try:
        return recurrence.validate(value)
    except recurrence.InvalidRule as err:
        raise OpError("invalid_value", f"repeat rule: {err}") from err


def _kind(value: Any) -> str:
    if value not in LIST_KINDS:
        raise OpError("invalid_value", "list type must be tasks or shopping")
    return value


def _quantity(value: Any) -> Any:
    value = _str(MAX_QUANTITY)(value)
    return value.strip() or None if value is not None else None


def _uuid(value: Any) -> str:
    try:
        return str(uuid.UUID(value))
    except (TypeError, ValueError, AttributeError) as err:
        raise OpError("invalid_id") from err


LIST_FIELDS = {
    "name": _required_str(200),
    "icon": _str(32),
    "color": _str(16),
    "expose_entity": _bool,
    "kind": _kind,
    "dedup_done": _bool,
}
TASK_FIELDS = {
    "list_id": _uuid,
    "title": _required_str(1000),
    "notes": _str(100_000, nullable=False),
    "important": _bool,
    "due": _date(),
    "recurrence": _rule,
    "assignee": _str(64),
    "position": _str(MAX_POSITION, nullable=False),
    "completed_at": _datetime(),
    "quantity": _quantity,
}
STEP_FIELDS = {
    "task_id": _uuid,
    "title": _required_str(1000),
    "done": _bool,
    "position": _str(MAX_POSITION, nullable=False),
}
GROUP_FIELDS = {"name": _required_str(200), "position": _str(MAX_POSITION)}
REMINDER_FIELDS = {"remind_at": _datetime(nullable=False)}
MY_DAY_FIELDS = {"date": _date(nullable=False)}
LIST_PREF_FIELDS = {
    "group_id": _str(64),
    "position": _str(MAX_POSITION),
    "sort": _str(32),
    "show_completed": _bool,
}

BOOL_COLUMNS = {
    "expose_entity",
    "dedup_done",
    "deleted",
    "removed",
    "important",
    "done",
    "show_completed",
}

SETTING_KEY = re.compile(r"^[a-z][a-z0-9_]{0,39}$")


def _validate(spec: dict[str, Callable[[Any], Any]], values: dict[str, Any]) -> dict[str, Any]:
    if not isinstance(values, dict):
        raise OpError("invalid_value", "values must be an object")
    out = {}
    for key, value in values.items():
        if key not in spec:
            raise OpError("unknown_field", key)
        out[key] = spec[key](value)
    return out


def _row(row: sqlite3.Row | None) -> dict[str, Any] | None:
    if row is None:
        return None
    out = dict(row)
    for key in BOOL_COLUMNS & out.keys():
        out[key] = bool(out[key])
    return out


def next_occurrence_id(task_id: str) -> str:
    """Id of the task created when a repeating task is completed."""
    return str(uuid.uuid5(ID_NAMESPACE, f"next:{task_id}"))


# --------------------------------------------------------------------------
# Database


class Database(MsTables):
    """The Do-able database. Use from one thread only."""

    def __init__(self, path: str) -> None:
        self.path = path
        self.conn = sqlite3.connect(path, isolation_level=None, check_same_thread=False)
        self.conn.row_factory = sqlite3.Row
        self.conn.execute("PRAGMA journal_mode=WAL")
        self.conn.execute("PRAGMA synchronous=NORMAL")
        self.conn.execute("PRAGMA busy_timeout=5000")
        self._migrate()
        self.access = Access(self.conn)
        # Lists touched by the last write, for entity updates.
        self.touched_lists: set[str] = set()
        # Shared activity of the last write, for notifications (see notify.py). Reset by the store.
        self.activity: list[dict[str, Any]] = []

    # -- setup -------------------------------------------------------------

    def _migrate(self) -> None:
        self.conn.execute("CREATE TABLE IF NOT EXISTS meta (key TEXT PRIMARY KEY, value TEXT NOT NULL)")
        version = int(self._meta("schema_version", "0"))
        if version > SCHEMA_VERSION:
            raise RuntimeError(
                f"doable.db has schema {version}, newer than this version of Do-able ({SCHEMA_VERSION})"
            )
        for target in range(version + 1, SCHEMA_VERSION + 1):
            self.conn.execute("BEGIN IMMEDIATE")
            try:
                for statement in MIGRATIONS[target].split(";"):
                    if statement.strip():
                        self.conn.execute(statement)
                self._set_meta("schema_version", str(target))
                if target == 1:
                    self._set_meta("rev", "0")
                    self._set_meta("pruned_rev", "0")
                self.conn.execute("COMMIT")
            except Exception:
                self.conn.execute("ROLLBACK")
                raise

    def close(self) -> None:
        """Checkpoint and close."""
        self.checkpoint()
        self.conn.close()

    def checkpoint(self) -> None:
        """Fold the WAL into the main file, for example before a backup."""
        self.conn.execute("PRAGMA wal_checkpoint(TRUNCATE)")

    def _meta(self, key: str, default: str) -> str:
        row = self.conn.execute("SELECT value FROM meta WHERE key = ?", (key,)).fetchone()
        return row[0] if row else default

    def _set_meta(self, key: str, value: str) -> None:
        self.conn.execute(
            "INSERT INTO meta (key, value) VALUES (?, ?) "
            "ON CONFLICT(key) DO UPDATE SET value = excluded.value",
            (key, value),
        )

    def current_rev(self) -> int:
        """The current household revision."""
        return self.rev

    @property
    def rev(self) -> int:
        """The current household revision."""
        return int(self._meta("rev", "0"))

    # -- change log --------------------------------------------------------

    def _log(
        self,
        entity: str,
        entity_id: str,
        op: str,
        user_id: str | None,
        *,
        list_id: str | None = None,
        prev_list_id: str | None = None,
        scope_user: str | None = None,
        target_user: str | None = None,
        fields: Iterable[str] | None = None,
    ) -> int:
        rev = self.rev + 1
        self._set_meta("rev", str(rev))
        self.conn.execute(
            "INSERT INTO changes (rev, entity, entity_id, op, list_id, prev_list_id, scope_user,"
            " target_user, fields, user_id, at) VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)",
            (
                rev,
                entity,
                entity_id,
                op,
                list_id,
                prev_list_id,
                scope_user,
                target_user,
                json.dumps(sorted(fields)) if fields is not None else None,
                user_id,
                _now(),
            ),
        )
        if list_id:
            self.touched_lists.add(list_id)
        if prev_list_id:
            self.touched_lists.add(prev_list_id)
        return rev

    # -- reads -------------------------------------------------------------

    def get_list(self, list_id: str) -> dict[str, Any] | None:
        return _row(self.conn.execute("SELECT * FROM lists WHERE id = ?", (list_id,)).fetchone())

    def get_task(self, task_id: str) -> dict[str, Any] | None:
        return _row(self.conn.execute("SELECT * FROM tasks WHERE id = ?", (task_id,)).fetchone())

    def can_see_task(self, user_id: str, task_id: str) -> bool:
        """Whether the person may see this task now (a live task in a list they are a member of)."""
        task = self.get_task(task_id)
        return task is not None and not task["deleted"] and self.access.is_member(user_id, task["list_id"])

    def get_step(self, step_id: str) -> dict[str, Any] | None:
        return _row(self.conn.execute("SELECT * FROM steps WHERE id = ?", (step_id,)).fetchone())

    def exposed_lists(self) -> list[dict[str, Any]]:
        """Lists that are HA todo entities."""
        rows = self.conn.execute(
            "SELECT * FROM lists WHERE expose_entity = 1 AND deleted = 0 ORDER BY created_at"
        )
        return [_row(r) for r in rows]

    def list_tasks(self, list_id: str) -> list[dict[str, Any]]:
        """Live tasks of a list, in order."""
        rows = self.conn.execute(
            "SELECT * FROM tasks WHERE list_id = ? AND deleted = 0 ORDER BY position, id",
            (list_id,),
        )
        return [_row(r) for r in rows]

    def members(self, list_ids: Iterable[str], include_removed: bool = False) -> list[dict[str, Any]]:
        ids = list(list_ids)
        if not ids:
            return []
        marks = ",".join("?" * len(ids))
        where = "" if include_removed else " AND removed = 0"
        rows = self.conn.execute(
            f"SELECT * FROM list_members WHERE list_id IN ({marks}){where}", ids
        )
        return [_row(r) for r in rows]

    def _rows_in(self, table: str, column: str, ids: Iterable[str], live_only: bool) -> list[dict[str, Any]]:
        ids = list(ids)
        out: list[dict[str, Any]] = []
        live = " AND deleted = 0" if live_only else ""
        for start in range(0, len(ids), 500):
            chunk = ids[start : start + 500]
            marks = ",".join("?" * len(chunk))
            rows = self.conn.execute(
                f"SELECT * FROM {table} WHERE {column} IN ({marks}){live}", chunk
            )
            out.extend(_row(r) for r in rows)
        return out

    def _user_rows(self, table: str, user_id: str, live_only: bool) -> list[dict[str, Any]]:
        live = " AND deleted = 0" if live_only else ""
        rows = self.conn.execute(f"SELECT * FROM {table} WHERE user_id = ?{live}", (user_id,))
        return [_row(r) for r in rows]

    def settings(self, user_id: str) -> dict[str, Any]:
        rows = self.conn.execute("SELECT key, value FROM user_settings WHERE user_id = ?", (user_id,))
        return {r["key"]: json.loads(r["value"]) for r in rows}

    # -- inbox -------------------------------------------------------------

    def ensure_inbox(self, user_id: str) -> str:
        """Create the user's Tasks list on first use. Phones learn its id from bootstrap."""
        row = self.conn.execute("SELECT id FROM lists WHERE inbox_of = ?", (user_id,)).fetchone()
        if row is not None:
            return row[0]
        list_id = str(uuid.uuid4())
        self.conn.execute("BEGIN IMMEDIATE")
        try:
            self._create_list(user_id, list_id, {"name": "Tasks"}, inbox=True)
            self.conn.execute("COMMIT")
        except Exception:
            self.conn.execute("ROLLBACK")
            raise
        return list_id

    # -- bootstrap and changes --------------------------------------------

    def bootstrap(self, user_id: str) -> dict[str, Any]:
        """Everything the user can see now."""
        self.ensure_inbox(user_id)
        list_ids = self.access.active_lists(user_id)
        return self._snapshot(user_id, list_ids, live_only=True) | {"rev": self.rev}

    def _snapshot(self, user_id: str, list_ids: set[str], live_only: bool) -> dict[str, Any]:
        lists = self._rows_in("lists", "id", list_ids, live_only)
        tasks = self._rows_in("tasks", "list_id", list_ids, live_only)
        task_ids = {t["id"] for t in tasks}
        own = self._own_rows(user_id, task_ids, list_ids, live_only)
        return {
            "lists": lists,
            "members": self.members(list_ids),
            "tasks": tasks,
            "steps": self._rows_in("steps", "task_id", task_ids, live_only),
            **own,
            "settings": self.settings(user_id),
        }

    def _own_rows(
        self, user_id: str, task_ids: set[str], list_ids: set[str], live_only: bool
    ) -> dict[str, list[dict[str, Any]]]:
        return {
            "reminders": [
                r for r in self._user_rows("reminders", user_id, live_only) if r["task_id"] in task_ids
            ],
            "my_day": [
                r for r in self._user_rows("my_day", user_id, live_only) if r["task_id"] in task_ids
            ],
            "list_prefs": [
                r for r in self._user_rows("list_prefs", user_id, live_only) if r["list_id"] in list_ids
            ],
            "groups": self._user_rows("groups", user_id, live_only),
        }

    def changes_for(self, user_id: str, since_rev: int) -> dict[str, Any]:
        """What changed for this user after since_rev.

        This is the only place that turns the change log into data for a
        user, and both doable/changes and doable/subscribe use it.
        """
        current = self.rev
        if since_rev < int(self._meta("pruned_rev", "0")) or since_rev > current:
            return {"reset": True, "rev": current}

        active = self.access.active_lists(user_id)
        touched: dict[str, set[str]] = {
            "lists": set(),
            "members": set(),
            "tasks": set(),
            "steps": set(),
            "reminders": set(),
            "my_day": set(),
            "list_prefs": set(),
            "groups": set(),
            "settings": set(),
        }
        moved_tasks: set[str] = set()
        granted: set[str] = set()
        revoked: set[str] = set()

        for c in self.conn.execute("SELECT * FROM changes WHERE rev > ? ORDER BY rev", (since_rev,)):
            entity = c["entity"]
            if entity == "members" and c["target_user"] == user_id:
                if c["op"] == "remove":
                    revoked.add(c["list_id"])
                    granted.discard(c["list_id"])
                else:
                    granted.add(c["list_id"])
                    revoked.discard(c["list_id"])
                continue
            if c["scope_user"] is not None:
                if c["scope_user"] == user_id:
                    touched[entity].add(c["entity_id"])
                continue
            if c["list_id"] in active or c["prev_list_id"] in active:
                touched[entity].add(c["entity_id"])
                if entity == "tasks" and (c["prev_list_id"] or c["op"] == "restore"):
                    # Moved into view or back from the recycle bin: its steps come along,
                    # since a phone that set up after the delete never had them.
                    moved_tasks.add(c["entity_id"])

        granted &= active
        revoked -= active

        out: dict[str, Any] = {key: [] for key in touched}
        out["gone"] = {"tasks": []}

        # Lists newly shared with this user arrive whole.
        if granted:
            snap = self._snapshot(user_id, granted, live_only=True)
            for key in ("lists", "members", "tasks", "steps", "reminders", "my_day", "list_prefs"):
                out[key].extend(snap[key])

        def add(key: str, rows: list[dict[str, Any]]) -> None:
            seen = {self._key(key, r) for r in out[key]}
            out[key].extend(r for r in rows if self._key(key, r) not in seen)

        add("lists", [r for r in self._rows_in("lists", "id", touched["lists"], False) if r["id"] in active])
        member_lists = {
            r["list_id"]
            for r in self.conn.execute(
                "SELECT DISTINCT list_id FROM changes WHERE rev > ? AND entity = 'members'", (since_rev,)
            )
        } & active
        add("members", self.members(member_lists, include_removed=True))

        tasks = self._rows_in("tasks", "id", touched["tasks"], False)
        visible_tasks = [t for t in tasks if t["list_id"] in active]
        out["gone"]["tasks"] = sorted(t["id"] for t in tasks if t["list_id"] not in active)
        add("tasks", visible_tasks)
        visible_task_ids = {t["id"] for t in visible_tasks}

        steps = self._rows_in("steps", "id", touched["steps"], False)
        # A task moved into view brings its steps with it.
        steps += self._rows_in("steps", "task_id", moved_tasks & visible_task_ids, True)
        step_tasks = {s["task_id"] for s in steps}
        step_lists = {t["id"]: t["list_id"] for t in self._rows_in("tasks", "id", step_tasks, False)}
        add("steps", [s for s in steps if step_lists.get(s["task_id"]) in active])

        for key, table in (("reminders", "reminders"), ("my_day", "my_day")):
            ids = touched[key]
            if ids:
                # Only rows of tasks the user may still see: never ids from lists they have left.
                seen = {t["id"] for t in self._rows_in("tasks", "id", ids, False) if t["list_id"] in active}
                add(key, [r for r in self._user_rows(table, user_id, False) if r["task_id"] in seen])
        if touched["list_prefs"]:
            add(
                "list_prefs",
                [r for r in self._user_rows("list_prefs", user_id, False) if r["list_id"] in touched["list_prefs"]],
            )
        if touched["groups"]:
            add("groups", [r for r in self._user_rows("groups", user_id, False) if r["id"] in touched["groups"]])
        out["settings"] = self.settings(user_id) if touched["settings"] else {}
        out["revoked"] = sorted(revoked)
        out["rev"] = current
        return out

    @staticmethod
    def _key(kind: str, row: dict[str, Any]) -> tuple:
        if kind == "members":
            return (row["list_id"], row["user_id"])
        if kind in ("reminders", "my_day"):
            return (row["user_id"], row["task_id"])
        if kind == "list_prefs":
            return (row["user_id"], row["list_id"])
        return (row["id"],)

    @staticmethod
    def is_empty(result: dict[str, Any]) -> bool:
        """True if a changes result has nothing for the user."""
        if result.get("reset"):
            return False
        return not any(
            result[key]
            for key in (
                "lists", "members", "tasks", "steps", "reminders", "my_day", "list_prefs", "groups", "settings", "revoked",
            )
        ) and not result["gone"]["tasks"]

    # -- recycle bin -------------------------------------------------------

    def deleted_tasks(self, user_id: str, list_id: str) -> list[dict[str, Any]]:
        """A list's deleted tasks, most recently deleted first, with who deleted them and when if still logged."""
        if not self.access.is_member(user_id, list_id):
            raise OpError("not_found", "list")
        rows = self.conn.execute(
            "SELECT t.*,"
            " (SELECT COUNT(*) FROM steps s WHERE s.task_id = t.id AND s.deleted = 0) AS steps_total,"
            " (SELECT c.at FROM changes c WHERE c.entity = 'tasks' AND c.entity_id = t.id AND c.op = 'delete'"
            "  ORDER BY c.rev DESC LIMIT 1) AS deleted_at,"
            " (SELECT c.user_id FROM changes c WHERE c.entity = 'tasks' AND c.entity_id = t.id AND c.op = 'delete'"
            "  ORDER BY c.rev DESC LIMIT 1) AS deleted_by"
            " FROM tasks t WHERE t.list_id = ? AND t.deleted = 1 ORDER BY t.rev DESC LIMIT ?",
            (list_id, MAX_BIN_TASKS),
        )
        return [_row(r) for r in rows]

    # -- mutate ------------------------------------------------------------

    def mutate(self, user_id: str, client_id: str, ops: list[dict[str, Any]]) -> dict[str, Any]:
        """Apply a batch of ops from one client, at most once per client_id."""
        self.touched_lists = set()
        stored = self.conn.execute(
            "SELECT result FROM applied_mutations WHERE user_id = ? AND client_id = ?",
            (user_id, client_id),
        ).fetchone()
        if stored:
            return json.loads(stored[0]) | {"duplicate": True}

        self.conn.execute("BEGIN IMMEDIATE")
        try:
            results = []
            for index, op in enumerate(ops):
                self.conn.execute(f"SAVEPOINT op{index}")
                noted = len(self.activity)
                try:
                    results.append(self._apply(user_id, op))
                    self.conn.execute(f"RELEASE op{index}")
                except Exception as err:  # noqa: BLE001
                    # One bad op is refused on its own; the rest of the batch still applies. An
                    # unexpected error refuses only that op too, so one op can never make the
                    # phone's whole batch fail again on every retry.
                    self.conn.execute(f"ROLLBACK TO op{index}")
                    del self.activity[noted:]
                    self.conn.execute(f"RELEASE op{index}")
                    if isinstance(err, OpError):
                        results.append({"status": "error", "error": err.code, "message": str(err)})
                    elif isinstance(err, sqlite3.IntegrityError):
                        _LOGGER.warning("Refused %s %s: %s", op.get("op"), op.get("entity"), err)
                        results.append({"status": "error", "error": "invalid_value", "message": str(err)})
                    else:
                        _LOGGER.exception("Error applying %s %s", op.get("op"), op.get("entity"))
                        results.append({"status": "error", "error": "server_error", "message": type(err).__name__})
            result = {"results": results, "rev": self.rev}
            self.conn.execute(
                "INSERT INTO applied_mutations (user_id, client_id, result, at) VALUES (?, ?, ?, ?)",
                (user_id, client_id, json.dumps(result), _now()),
            )
            self.conn.execute("COMMIT")
        except Exception:
            self.conn.execute("ROLLBACK")
            self.touched_lists = set()
            raise
        return result

    def _apply(self, user_id: str, op: dict[str, Any]) -> dict[str, Any]:
        kind = op.get("op")
        entity = op.get("entity")
        obj_id = _uuid(op.get("id"))
        values = op.get("values") or {}
        base = op.get("base") or {}
        handler = {
            "list": self._op_list,
            "task": self._op_task,
            "step": self._op_step,
            "reminder": self._op_reminder,
            "my_day": self._op_my_day,
            "list_pref": self._op_list_pref,
            "group": self._op_group,
        }.get(entity)
        if handler is None or kind not in ("create", "update", "delete", "restore"):
            raise OpError("invalid_op")
        return handler(user_id, kind, obj_id, values, base)

    @staticmethod
    def _applied(rev: int | None, **extra: Any) -> dict[str, Any]:
        return {"status": "applied", "rev": rev, **extra}

    def _merge(
        self, current: dict[str, Any], values: dict[str, Any], base: dict[str, Any]
    ) -> tuple[dict[str, Any], dict[str, Any]]:
        """Split an update into fields to apply and fields in conflict.

        A field conflicts when the client's base differs from the server's
        current value. Done wins over not done.
        """
        apply: dict[str, Any] = {}
        conflicts: dict[str, Any] = {}
        for key, value in values.items():
            now = current.get(key)
            if isinstance(now, bool):
                now = int(now)
            if value == now:
                continue
            if key in base:
                seen = base[key]
                if isinstance(seen, bool):
                    seen = int(seen)
                if key == "completed_at" and seen is not None:
                    try:
                        seen = datetime.fromisoformat(seen).isoformat()
                    except (TypeError, ValueError):
                        pass
                if seen != now:
                    if key == "completed_at" and value is not None and now is None:
                        apply[key] = value  # done wins
                        continue
                    conflicts[key] = current.get(key)
                    continue
            apply[key] = value
        return apply, conflicts

    def _update_row(self, table: str, where: dict[str, Any], values: dict[str, Any], rev: int) -> None:
        sets = ", ".join(f"{k} = ?" for k in values) + (", " if values else "") + "rev = ?"
        cond = " AND ".join(f"{k} = ?" for k in where)
        self.conn.execute(
            f"UPDATE {table} SET {sets} WHERE {cond}",
            [*values.values(), rev, *where.values()],
        )

    # lists

    def _create_list(self, user_id: str, list_id: str, values: dict[str, Any], inbox: bool = False) -> int:
        if "name" not in values:
            raise OpError("missing_field", "name")
        now = _now()
        self.conn.execute(
            "INSERT INTO lists (id, name, icon, color, owner_id, inbox_of, expose_entity, kind, dedup_done, created_at, rev)"
            " VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, 0)",
            (
                list_id,
                values["name"],
                values.get("icon"),
                values.get("color"),
                user_id,
                user_id if inbox else None,
                values.get("expose_entity", 0),
                "tasks" if inbox else values.get("kind", "tasks"),
                values.get("dedup_done", 0),
                now,
            ),
        )
        rev = self._log("lists", list_id, "create", user_id, list_id=list_id, fields=["name"])
        self.conn.execute("UPDATE lists SET rev = ? WHERE id = ?", (rev, list_id))
        self._set_member(user_id, list_id, user_id, ROLE_OWNER)
        return rev

    def _op_list(self, user_id, kind, list_id, values, base):
        values = _validate(LIST_FIELDS, values)
        current = self.get_list(list_id)
        if kind == "create":
            if current is not None:
                if current["owner_id"] == user_id:
                    return self._applied(current["rev"], note="exists")
                raise OpError("exists")
            return self._applied(self._create_list(user_id, list_id, values))
        if current is None or not self.access.is_member(user_id, list_id):
            raise OpError("not_found")
        if kind == "update":
            if current["deleted"]:
                return {"status": "conflict", "reason": "deleted", "current": current}
            if current["inbox_of"] and values.get("kind", "tasks") != "tasks":
                raise OpError("inbox", "the Tasks list is always a task list")
            # Only the owner decides whether every HA user can see the list as a todo entity.
            if (
                "expose_entity" in values
                and current["owner_id"] != user_id
                and bool(values["expose_entity"]) != current["expose_entity"]
            ):
                raise OpError("not_owner", "only the owner can change the HA to-do entity")
            apply, conflicts = self._merge(current, values, base)
            rev = current["rev"]
            if apply:
                rev = self._log("lists", list_id, "update", user_id, list_id=list_id, fields=apply)
                self._update_row("lists", {"id": list_id}, apply, rev)
                if apply.get("dedup_done"):
                    if self._dedup_done(user_id, list_id):
                        rev = self.rev
            return self._result(rev, conflicts, self.get_list(list_id))
        if current["owner_id"] != user_id:
            raise OpError("not_owner")
        if current["inbox_of"]:
            raise OpError("inbox", "the Tasks list cannot be deleted")
        deleted = kind == "delete"
        rev = self._log("lists", list_id, kind, user_id, list_id=list_id, fields=["deleted"])
        self._update_row("lists", {"id": list_id}, {"deleted": int(deleted)}, rev)
        return self._applied(rev)

    def _result(self, rev: int, conflicts: dict[str, Any], current: dict[str, Any]) -> dict[str, Any]:
        if conflicts:
            return {"status": "conflict", "rev": rev, "fields": sorted(conflicts), "current": current}
        return self._applied(rev)

    # tasks

    def _op_task(self, user_id, kind, task_id, values, base):
        values = _validate(TASK_FIELDS, values)
        current = self.get_task(task_id)
        if kind == "create":
            if current is not None:
                if self.access.is_member(user_id, current["list_id"]):
                    return self._applied(current["rev"], note="exists")
                raise OpError("exists")
            list_id = values.get("list_id")
            if not list_id or not self.access.is_member(user_id, list_id):
                raise OpError("not_found", "list")
            if "title" not in values:
                raise OpError("missing_field", "title")
            self._check_assignee(values.get("assignee"), list_id)
            rev = self._insert_task(user_id, task_id, values)
            if values.get("completed_at") and self._dedup_done(user_id, list_id, keep=task_id):
                rev = self.rev
            self._note_task(user_id, None, self.get_task(task_id))
            return self._applied(rev)

        if current is None or not self.access.is_member(user_id, current["list_id"]):
            raise OpError("not_found")
        list_id = current["list_id"]
        if kind in ("delete", "restore"):
            rev = self._log("tasks", task_id, kind, user_id, list_id=list_id, fields=["deleted"])
            self._update_row("tasks", {"id": task_id}, {"deleted": int(kind == "delete")}, rev)
            return self._applied(rev)

        if current["deleted"]:
            return {"status": "conflict", "reason": "deleted", "current": current}
        new_list = values.get("list_id")
        if new_list and new_list != list_id and not self.access.is_member(user_id, new_list):
            raise OpError("not_found", "list")
        target_list = new_list or list_id
        if values.get("assignee"):
            self._check_assignee(values["assignee"], target_list)
        apply, conflicts = self._merge(current, values, base)
        # Moved to a list its assignee can't see: nobody is assigned any more.
        assignee = apply.get("assignee", current["assignee"])
        if "list_id" in apply and assignee and not self.access.is_member(assignee, apply["list_id"]):
            apply["assignee"] = None
        rev = current["rev"]
        extra: dict[str, Any] = {}
        if apply:
            if "completed_at" in apply:
                apply["completed_by"] = user_id if apply["completed_at"] else None
            moved = "list_id" in apply
            rev = self._log(
                "tasks",
                task_id,
                "update",
                user_id,
                list_id=apply.get("list_id", list_id),
                prev_list_id=list_id if moved else None,
                fields=apply,
            )
            self._update_row("tasks", {"id": task_id}, apply, rev)
            if apply.get("completed_at") and current["completed_at"] is None:
                next_id = self._repeat(user_id, self.get_task(task_id))
                if next_id:
                    extra["next_task_id"] = next_id
                    rev = self.rev
            if apply.get("completed_at") or (moved and current["completed_at"]):
                if self._dedup_done(user_id, apply.get("list_id", list_id), keep=task_id):
                    rev = self.rev
            self._note_task(user_id, current, self.get_task(task_id))
        result = self._result(rev, conflicts, self.get_task(task_id))
        result.update(extra)
        return result

    def _check_assignee(self, assignee: str | None, list_id: str) -> None:
        """Only a member of the task's list can be assigned to it."""
        if assignee and not self.access.is_member(assignee, list_id):
            raise OpError("invalid_value", "assignee is not a member of the list")

    def _note_task(self, actor: str | None, before: dict[str, Any] | None, after: dict[str, Any] | None) -> None:
        """Remember shared activity on a task: newly assigned to someone else, or completed in a shared list."""
        if after is None or after["deleted"]:
            return
        lst = self.get_list(after["list_id"])
        if lst is None:
            return
        base = {"task_id": after["id"], "title": after["title"], "list_id": lst["id"], "list_name": lst["name"], "actor": actor}
        assignee = after["assignee"]
        if assignee and assignee != actor and (before is None or before["assignee"] != assignee):
            self.activity.append({**base, "kind": "assigned", "recipients": [assignee]})
        # Only a task that was open and is now done: a task created already done (a copy, a
        # duplicated list, history brought in from Microsoft To Do) is nobody's news.
        if after["completed_at"] and before is not None and before["completed_at"] is None:
            others = [m["user_id"] for m in self.members([lst["id"]]) if m["user_id"] != actor]
            if others:
                self.activity.append({**base, "kind": "completed", "recipients": others})

    def _dedup_done(self, user_id: str | None, list_id: str, keep: str | None = None) -> int:
        """In a list with dedup_done on, delete all but one completed task of each name.

        Names match ignoring case and spacing (a shopping item's quantity is a field of its own,
        so it never matters). The one kept is `keep` when given, else the latest completed.
        Open tasks are never touched. Deleted tasks go to the recycle bin. Returns how many.
        """
        lst = self.get_list(list_id)
        if lst is None or not lst.get("dedup_done"):
            return 0
        rows = self.conn.execute(
            "SELECT id, title, completed_at FROM tasks WHERE list_id = ? AND deleted = 0 AND completed_at IS NOT NULL",
            (list_id,),
        ).fetchall()
        groups: dict[str, list[Any]] = {}
        for r in rows:
            groups.setdefault(" ".join(r["title"].split()).casefold(), []).append(r)
        removed = 0
        for same in groups.values():
            if len(same) < 2:
                continue
            same.sort(key=lambda r: (r["id"] == keep, r["completed_at"] or "", r["id"]), reverse=True)
            for r in same[1:]:
                rev = self._log("tasks", r["id"], "delete", user_id, list_id=list_id, fields=["deleted"])
                self._update_row("tasks", {"id": r["id"]}, {"deleted": 1}, rev)
                removed += 1
        return removed

    def _insert_task(self, user_id: str | None, task_id: str, values: dict[str, Any]) -> int:
        completed_at = values.get("completed_at")
        self.conn.execute(
            "INSERT INTO tasks (id, list_id, title, notes, important, due, recurrence, assignee, position,"
            " created_at, created_by, completed_at, completed_by, quantity, rev) VALUES"
            " (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, 0)",
            (
                task_id,
                values["list_id"],
                values["title"],
                values.get("notes", ""),
                values.get("important", 0),
                values.get("due"),
                values.get("recurrence"),
                values.get("assignee"),
                values.get("position", ""),
                _now(),
                user_id,
                completed_at,
                user_id if completed_at else None,
                values.get("quantity"),
            ),
        )
        rev = self._log("tasks", task_id, "create", user_id, list_id=values["list_id"], fields=values)
        self.conn.execute("UPDATE tasks SET rev = ? WHERE id = ?", (rev, task_id))
        return rev

    def _repeat(self, user_id: str | None, task: dict[str, Any]) -> str | None:
        """Create the next occurrence of a completed repeating task."""
        rule = task["recurrence"]
        if not rule:
            return None
        next_id = next_occurrence_id(task["id"])
        existing = self.get_task(next_id)
        if existing is not None:
            if existing["list_id"] == task["list_id"]:
                return next_id
            next_id = str(uuid.uuid4())  # the derived id is taken elsewhere
        completed = datetime.fromisoformat(task["completed_at"]).date()
        old_due = date.fromisoformat(task["due"]) if task["due"] else None
        new_due = recurrence.next_date(rule, old_due or completed)
        # To Do skips past occurrences when a late task is completed.
        while new_due is not None and new_due < completed:
            new_due = recurrence.next_date(rule, new_due)
        if new_due is None:
            return None  # the rule has ended
        self._insert_task(
            user_id,
            next_id,
            {
                "list_id": task["list_id"],
                "title": task["title"],
                "notes": task["notes"],
                "important": int(task["important"]),
                "due": new_due.isoformat(),
                "recurrence": rule,
                "assignee": task["assignee"],
                "position": task["position"],
                "quantity": task["quantity"],
            },
        )
        for step in self._rows_in("steps", "task_id", [task["id"]], True):
            new_step = str(uuid.uuid5(ID_NAMESPACE, f"next:{step['id']}"))
            self._insert_step(user_id, new_step, next_id, task["list_id"], {
                "title": step["title"], "done": 0, "position": step["position"],
            })
        shift_days = (new_due - old_due).days if old_due else None
        for rem in self.conn.execute(
            "SELECT * FROM reminders WHERE task_id = ? AND deleted = 0", (task["id"],)
        ).fetchall():
            if not self.access.is_member(rem["user_id"], task["list_id"]):
                continue  # someone who has left the list gets nothing of the next occurrence
            at = datetime.fromisoformat(rem["remind_at"])
            new_at = (
                recurrence.shift(at, shift_days)
                if shift_days is not None
                else recurrence.next_datetime(rule, at)
            )
            if new_at is not None:
                self._upsert_user_row(
                    "reminders", "reminders", rem["user_id"], next_id, {"remind_at": new_at.isoformat()}, user_id
                )
        return next_id

    # steps

    def _insert_step(self, user_id, step_id, task_id, list_id, values) -> int:
        self.conn.execute(
            "INSERT INTO steps (id, task_id, title, done, position, rev) VALUES (?, ?, ?, ?, ?, 0)",
            (step_id, task_id, values["title"], values.get("done", 0), values.get("position", "")),
        )
        rev = self._log("steps", step_id, "create", user_id, list_id=list_id, fields=values)
        self.conn.execute("UPDATE steps SET rev = ? WHERE id = ?", (rev, step_id))
        return rev

    def _step_list(self, user_id: str, task_id: str) -> str:
        task = self.get_task(task_id)
        if task is None or not self.access.is_member(user_id, task["list_id"]):
            raise OpError("not_found", "task")
        return task["list_id"]

    def _op_step(self, user_id, kind, step_id, values, base):
        values = _validate(STEP_FIELDS, values)
        current = self.get_step(step_id)
        if kind == "create":
            if "task_id" not in values or "title" not in values:
                raise OpError("missing_field", "task_id and title")
            list_id = self._step_list(user_id, values["task_id"])
            if current is not None:
                if current["task_id"] == values["task_id"]:
                    return self._applied(current["rev"], note="exists")
                raise OpError("exists")
            return self._applied(self._insert_step(user_id, step_id, values["task_id"], list_id, values))
        if current is None:
            raise OpError("not_found")
        list_id = self._step_list(user_id, current["task_id"])
        if "task_id" in values and values["task_id"] != current["task_id"]:
            raise OpError("invalid_value", "steps cannot move between tasks")
        values.pop("task_id", None)
        if kind in ("delete", "restore"):
            rev = self._log("steps", step_id, kind, user_id, list_id=list_id, fields=["deleted"])
            self._update_row("steps", {"id": step_id}, {"deleted": int(kind == "delete")}, rev)
            return self._applied(rev)
        if current["deleted"]:
            return {"status": "conflict", "reason": "deleted", "current": current}
        apply, conflicts = self._merge(current, values, base)
        rev = current["rev"]
        if apply:
            rev = self._log("steps", step_id, "update", user_id, list_id=list_id, fields=apply)
            self._update_row("steps", {"id": step_id}, apply, rev)
        return self._result(rev, conflicts, self.get_step(step_id))

    # per-user rows: reminders, My Day, list view settings. Never in conflict.

    def _upsert_user_row(
        self, table: str, entity: str, owner: str, key_id: str, values: dict[str, Any], actor: str | None
    ) -> int:
        key_col = "list_id" if table == "list_prefs" else "task_id"
        rev = self._log(entity, key_id, "upsert", actor, scope_user=owner, fields=values)
        cols = ["user_id", key_col, *values, "rev", "deleted"]
        updates = ", ".join(f"{c} = excluded.{c}" for c in [*values, "rev", "deleted"])
        self.conn.execute(
            f"INSERT INTO {table} ({', '.join(cols)}) VALUES ({', '.join('?' * len(cols))})"
            f" ON CONFLICT(user_id, {key_col}) DO UPDATE SET {updates}",
            [owner, key_id, *values.values(), rev, 0],
        )
        return rev

    def _op_user_row(self, table, entity, spec, required, user_id, kind, key_id, values, list_of):
        values = _validate(spec, values)
        if kind == "delete":
            rev = self._log(entity, key_id, "delete", user_id, scope_user=user_id, fields=["deleted"])
            self.conn.execute(
                f"UPDATE {table} SET deleted = 1, rev = ? WHERE user_id = ? AND "
                f"{'list_id' if table == 'list_prefs' else 'task_id'} = ?",
                (rev, user_id, key_id),
            )
            return self._applied(rev)
        if not self.access.is_member(user_id, list_of(key_id)):
            raise OpError("not_found")
        if kind == "create" and required and required not in values:
            raise OpError("missing_field", required)
        if not values:
            raise OpError("missing_field")
        return self._applied(self._upsert_user_row(table, entity, user_id, key_id, values, user_id))

    def _task_list_or_none(self, task_id: str) -> str | None:
        task = self.get_task(task_id)
        return task["list_id"] if task else None

    def _op_reminder(self, user_id, kind, task_id, values, base):
        return self._op_user_row(
            "reminders", "reminders", REMINDER_FIELDS, "remind_at", user_id, kind, task_id, values,
            self._task_list_or_none,
        )

    def _op_my_day(self, user_id, kind, task_id, values, base):
        return self._op_user_row(
            "my_day", "my_day", MY_DAY_FIELDS, "date", user_id, kind, task_id, values, self._task_list_or_none
        )

    def _op_list_pref(self, user_id, kind, list_id, values, base):
        group_id = values.get("group_id") if isinstance(values, dict) else None
        if group_id is not None and self._get_group(user_id, str(group_id)) is None:
            raise OpError("invalid_value", "unknown group")
        return self._op_user_row(
            "list_prefs", "list_prefs", LIST_PREF_FIELDS, None, user_id, kind, list_id, values, lambda x: x
        )

    # list groups: personal folders for lists, as in To Do

    def _get_group(self, user_id: str, group_id: str) -> dict[str, Any] | None:
        return _row(
            self.conn.execute(
                "SELECT * FROM groups WHERE user_id = ? AND id = ? AND deleted = 0", (user_id, group_id)
            ).fetchone()
        )

    def _op_group(self, user_id, kind, group_id, values, base):
        values = _validate(GROUP_FIELDS, values)
        exists = self.conn.execute(
            "SELECT deleted FROM groups WHERE user_id = ? AND id = ?", (user_id, group_id)
        ).fetchone()
        if kind == "create":
            if exists is not None and not exists[0]:
                return self._applied(self.rev, note="exists")
            if "name" not in values:
                raise OpError("missing_field", "name")
        elif exists is None:
            raise OpError("not_found")
        if kind == "delete":
            rev = self._log("groups", group_id, "delete", user_id, scope_user=user_id, fields=["deleted"])
            self.conn.execute(
                "UPDATE groups SET deleted = 1, rev = ? WHERE user_id = ? AND id = ?", (rev, user_id, group_id)
            )
            # Lists in a deleted group move out of it, as in To Do.
            for row in self.conn.execute(
                "SELECT list_id FROM list_prefs WHERE user_id = ? AND group_id = ?", (user_id, group_id)
            ).fetchall():
                self._upsert_user_row("list_prefs", "list_prefs", user_id, row[0], {"group_id": None}, user_id)
            return self._applied(rev)
        if kind == "restore":
            values = {}
        rev = self._log("groups", group_id, "upsert", user_id, scope_user=user_id, fields=values)
        if exists is not None:
            # An update may carry only some fields (a new position): change just those.
            sets = ", ".join(f"{c} = ?" for c in [*values, "rev", "deleted"])
            self.conn.execute(
                f"UPDATE groups SET {sets} WHERE user_id = ? AND id = ?",
                [*values.values(), rev, 0, user_id, group_id],
            )
            return self._applied(rev)
        cols = ["user_id", "id", *values, "rev", "deleted"]
        updates = ", ".join(f"{c} = excluded.{c}" for c in [*values, "rev", "deleted"])
        self.conn.execute(
            f"INSERT INTO groups ({', '.join(cols)}) VALUES ({', '.join('?' * len(cols))})"
            f" ON CONFLICT(user_id, id) DO UPDATE SET {updates}",
            [user_id, group_id, *values.values(), rev, 0],
        )
        return self._applied(rev)

    # -- sharing -----------------------------------------------------------

    def _set_member(self, actor: str | None, list_id: str, user_id: str, role: str, removed: bool = False) -> int:
        rev = self._log(
            "members", f"{list_id}:{user_id}", "remove" if removed else "add", actor,
            list_id=list_id, target_user=user_id,
        )
        self.conn.execute(
            "INSERT INTO list_members (list_id, user_id, role, rev, removed) VALUES (?, ?, ?, ?, ?)"
            " ON CONFLICT(list_id, user_id) DO UPDATE SET role = excluded.role, rev = excluded.rev,"
            " removed = excluded.removed",
            (list_id, user_id, role, rev, int(removed)),
        )
        if removed:
            # Someone who leaves a list is no longer assigned to its tasks.
            for row in self.conn.execute(
                "SELECT id FROM tasks WHERE list_id = ? AND assignee = ? AND deleted = 0", (list_id, user_id)
            ).fetchall():
                task_rev = self._log("tasks", row["id"], "update", actor, list_id=list_id, fields=["assignee"])
                self._update_row("tasks", {"id": row["id"]}, {"assignee": None}, task_rev)
        return rev

    def share(
        self, user_id: str, list_id: str, member_ids: list[str], expose_entity: bool | None = None
    ) -> dict[str, Any]:
        """Set who besides the owner is a member of a list. Owner only."""
        self.touched_lists = set()
        list_id = _uuid(list_id)
        current = self.get_list(list_id)
        if current is None or not self.access.is_member(user_id, current["id"]):
            raise OpError("not_found")
        if current["owner_id"] != user_id:
            raise OpError("not_owner")
        if current["inbox_of"]:
            raise OpError("inbox", "the Tasks list cannot be shared")
        if current["deleted"]:
            raise OpError("deleted")
        wanted = set(member_ids) - {user_id}
        self.conn.execute("BEGIN IMMEDIATE")
        try:
            existing = {m["user_id"] for m in self.members([list_id]) if m["role"] != ROLE_OWNER}
            for uid in sorted(wanted - existing):
                self._set_member(user_id, list_id, uid, ROLE_MEMBER)
            for uid in sorted(existing - wanted):
                self._set_member(user_id, list_id, uid, ROLE_MEMBER, removed=True)
            # Shared lists are exposed to HA by default, single-owner lists are not.
            expose = expose_entity
            if expose is None and wanted and not existing:
                expose = True
            if expose is not None and bool(expose) != current["expose_entity"]:
                rev = self._log("lists", list_id, "update", user_id, list_id=list_id, fields=["expose_entity"])
                self._update_row("lists", {"id": list_id}, {"expose_entity": int(expose)}, rev)
            self.conn.execute("COMMIT")
        except Exception:
            self.conn.execute("ROLLBACK")
            raise
        return {"list_id": list_id, "members": self.members([list_id]), "rev": self.rev}

    def leave(self, user_id: str, list_id: str) -> dict[str, Any]:
        """A member removes themselves from a shared list. The owner cannot leave."""
        self.touched_lists = set()
        list_id = _uuid(list_id)
        current = self.get_list(list_id)
        if current is None or not self.access.is_member(user_id, current["id"]):
            raise OpError("not_found")
        if current["owner_id"] == user_id:
            raise OpError("owner", "the owner deletes the list instead")
        self.conn.execute("BEGIN IMMEDIATE")
        try:
            self._set_member(user_id, list_id, user_id, ROLE_MEMBER, removed=True)
            self.conn.execute("COMMIT")
        except Exception:
            self.conn.execute("ROLLBACK")
            raise
        return {"list_id": list_id, "rev": self.rev}

    # -- settings ----------------------------------------------------------

    def set_settings(self, user_id: str, values: dict[str, Any]) -> dict[str, Any]:
        self.touched_lists = set()
        for key, value in values.items():
            if not isinstance(key, str) or not SETTING_KEY.match(key):
                raise OpError("invalid_key", str(key))
            if len(json.dumps(value)) > MAX_SETTING_BYTES:
                raise OpError("invalid_value", key)
        current = self.settings(user_id)
        if len(current.keys() | values.keys()) > MAX_SETTINGS:
            raise OpError("too_many_settings")
        self.conn.execute("BEGIN IMMEDIATE")
        try:
            for key, value in values.items():
                if current.get(key) == value and key in current:
                    continue
                rev = self._log("settings", key, "upsert", user_id, scope_user=user_id)
                self.conn.execute(
                    "INSERT INTO user_settings (user_id, key, value, rev) VALUES (?, ?, ?, ?)"
                    " ON CONFLICT(user_id, key) DO UPDATE SET value = excluded.value, rev = excluded.rev",
                    (user_id, key, json.dumps(value), rev),
                )
            self.conn.execute("COMMIT")
        except Exception:
            self.conn.execute("ROLLBACK")
            raise
        return self.settings(user_id)

    # -- HA todo entity writes (no base values: last writer wins) ----------

    def entity_create(self, user_id: str | None, list_id: str, values: dict[str, Any]) -> str:
        self.touched_lists = set()
        values = _validate(TASK_FIELDS, values | {"list_id": list_id})
        last = self.conn.execute(
            "SELECT MAX(position) FROM tasks WHERE list_id = ? AND deleted = 0", (list_id,)
        ).fetchone()[0]
        values.setdefault("position", position_after(last))
        task_id = str(uuid.uuid4())
        self.conn.execute("BEGIN IMMEDIATE")
        try:
            self._insert_task(user_id, task_id, values)
            self.conn.execute("COMMIT")
        except Exception:
            self.conn.execute("ROLLBACK")
            raise
        return task_id

    def entity_update(self, user_id: str | None, list_id: str, task_id: str, values: dict[str, Any]) -> None:
        self.touched_lists = set()
        values = _validate(TASK_FIELDS, values)
        current = self.get_task(task_id)
        if current is None or current["list_id"] != list_id or current["deleted"]:
            raise OpError("not_found")
        apply, _ = self._merge(current, values, {})
        if not apply:
            return
        if "completed_at" in apply:
            apply["completed_by"] = user_id if apply["completed_at"] else None
        self.conn.execute("BEGIN IMMEDIATE")
        try:
            rev = self._log("tasks", task_id, "update", user_id, list_id=list_id, fields=apply)
            self._update_row("tasks", {"id": task_id}, apply, rev)
            if apply.get("completed_at") and current["completed_at"] is None:
                self._repeat(user_id, self.get_task(task_id))
            if apply.get("completed_at"):
                self._dedup_done(user_id, list_id, keep=task_id)
            self._note_task(user_id, current, self.get_task(task_id))
            self.conn.execute("COMMIT")
        except Exception:
            self.conn.execute("ROLLBACK")
            raise

    def entity_delete(self, user_id: str | None, list_id: str, task_ids: list[str]) -> None:
        self.touched_lists = set()
        self.conn.execute("BEGIN IMMEDIATE")
        try:
            for task_id in task_ids:
                current = self.get_task(task_id)
                if current is None or current["list_id"] != list_id or current["deleted"]:
                    raise OpError("not_found", task_id)
                rev = self._log("tasks", task_id, "delete", user_id, list_id=list_id, fields=["deleted"])
                self._update_row("tasks", {"id": task_id}, {"deleted": 1}, rev)
            self.conn.execute("COMMIT")
        except Exception:
            self.conn.execute("ROLLBACK")
            raise

    # -- housekeeping ------------------------------------------------------

    def prune(self, now: datetime | None = None) -> int:
        """Drop change log and idempotency rows older than the retention period."""
        cutoff = ((now or datetime.now(UTC)) - timedelta(days=RETENTION_DAYS)).isoformat(timespec="seconds")
        self.conn.execute("BEGIN IMMEDIATE")
        try:
            top = self.conn.execute("SELECT MAX(rev) FROM changes WHERE at < ?", (cutoff,)).fetchone()[0]
            removed = 0
            if top is not None:
                removed = self.conn.execute("DELETE FROM changes WHERE rev <= ?", (top,)).rowcount
                self._set_meta("pruned_rev", str(top))
            self.conn.execute("DELETE FROM applied_mutations WHERE at < ?", (cutoff,))
            self.conn.execute("COMMIT")
        except Exception:
            self.conn.execute("ROLLBACK")
            raise
        return removed
