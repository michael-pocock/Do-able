"""Async front for the database: runs every call on one dedicated thread."""

from __future__ import annotations

from collections.abc import Callable
from concurrent.futures import ThreadPoolExecutor
import functools
from typing import Any, TypeVar

from homeassistant.core import HomeAssistant, callback
from homeassistant.helpers.dispatcher import async_dispatcher_send

from .const import SIGNAL_CHANGED
from .db import Database

T = TypeVar("T")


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

    async def _run_raw(self, func: Callable[..., T], *args: Any) -> T:
        return await self.hass.loop.run_in_executor(self._executor, functools.partial(func, *args))

    async def async_read(self, method: str, *args: Any) -> Any:
        """Run a read on the database thread."""
        assert self._db is not None
        return await self._run_raw(getattr(self._db, method), *args)

    async def async_write(self, method: str, *args: Any) -> Any:
        """Run a write on the database thread, then tell listeners what changed."""
        assert self._db is not None
        db = self._db

        def run() -> tuple[Any, set[str], bool]:
            before = db.rev
            result = getattr(db, method)(*args)
            touched = set(db.touched_lists) if db.rev != before else set()
            return result, touched, db.rev != before

        result, touched, changed = await self._run_raw(run)
        if changed:
            self._announce(touched)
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
