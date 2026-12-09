"""Async front for the database: runs every call on one dedicated thread.

Callers name the Database method itself, `await store.async_run(Database.get_list, list_id)`, so
renames and wrong arguments show up in tools and type checks rather than at run time.
"""

from __future__ import annotations

from collections.abc import Callable
from concurrent.futures import ThreadPoolExecutor
import functools
from typing import Any, Concatenate

from homeassistant.core import HomeAssistant, callback
from homeassistant.helpers.dispatcher import async_dispatcher_send

from .const import SIGNAL_ACTIVITY, SIGNAL_CHANGED
from .db import Database


class DoableStore:
    """Owns the database and its thread, and announces changes."""

    def __init__(self, hass: HomeAssistant, path: str) -> None:
        self.hass = hass
        self.path = path
        self._executor = ThreadPoolExecutor(max_workers=1, thread_name_prefix="doable_db")
        self._db: Database | None = None
        self._subscribers: set[Callable[[], None]] = set()

    async def async_open(self) -> None:
        self._db = await self._run_raw(Database, self.path)

    async def async_close(self) -> None:
        if self._db is not None:
            await self._run_raw(self._db.close)
            self._db = None
        self._executor.shutdown(wait=False)

    async def _run_raw[T](self, func: Callable[..., T], *args: Any) -> T:
        return await self.hass.loop.run_in_executor(self._executor, functools.partial(func, *args))

    async def async_run[**P, T](self, method: Callable[Concatenate[Database, P], T], *args: P.args, **kwargs: P.kwargs) -> T:
        """Run a Database method on the database thread without announcing anything.

        For reads, and for writes that phones never see (Microsoft To Do pairings and status,
        pruning the change log).
        """
        assert self._db is not None
        return await self._run_raw(functools.partial(method, self._db, *args, **kwargs))

    async def async_write[**P, T](self, method: Callable[Concatenate[Database, P], T], *args: P.args, **kwargs: P.kwargs) -> T:
        """Run a Database write on the database thread, then tell listeners what changed.

        The store owns the write's bookkeeping: which lists it touched and what shared activity it
        made start empty for every write, so no Database method has to remember to clear them.
        """
        assert self._db is not None
        db = self._db

        def run() -> tuple[T, set[str], bool, list[dict[str, Any]]]:
            before = db.rev
            db.touched_lists = set()
            db.activity = []
            result = method(db, *args, **kwargs)
            changed = db.rev != before
            touched = set(db.touched_lists) if changed else set()
            activity = list(db.activity) if changed else []
            return result, touched, changed, activity

        result, touched, changed, activity = await self._run_raw(run)
        if changed:
            self._announce(touched)
        if activity:
            async_dispatcher_send(self.hass, SIGNAL_ACTIVITY, activity)
        return result

    @callback
    def _announce(self, touched: set[str]) -> None:
        async_dispatcher_send(self.hass, SIGNAL_CHANGED, touched)
        for notify in list(self._subscribers):
            notify()

    @callback
    def async_add_subscriber(self, notify: Callable[[], None]) -> Callable[[], None]:
        """Call notify after every committed change. Returns a remove function."""
        self._subscribers.add(notify)
        return lambda: self._subscribers.discard(notify)
