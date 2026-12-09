"""Shared-activity notifications through the HA Companion app (notify.mobile_app_*).

When a task is assigned to someone, or completed in a shared list, the people concerned get a
short notification on their phones. Completions are gathered for a little while per person and
list, so ticking off a shopping list sends one notification, not one per item. Each person can
switch either kind off in Do-able's settings (notify_assigned, notify_completed).
"""

from __future__ import annotations

from collections.abc import Callable
import logging
from typing import Any

from homeassistant.core import HomeAssistant, callback
from homeassistant.helpers.dispatcher import async_dispatcher_connect
from homeassistant.helpers.event import async_call_later
from homeassistant.util import slugify

from .const import SIGNAL_ACTIVITY
from .db import Database
from .store import DoableStore

_LOGGER = logging.getLogger(__name__)

# Completions by one person in one list within this many seconds go out as one notification.
GATHER_SECONDS = 60
SETTING = {"assigned": "notify_assigned", "completed": "notify_completed"}
APP_PACKAGE = "com.michaelp.doable"


def phones(hass: HomeAssistant, user_id: str) -> list[str]:
    """The notify services of the Companion app phones signed in as this HA user."""
    out = []
    for entry in hass.config_entries.async_entries("mobile_app"):
        if entry.data.get("user_id") != user_id:
            continue
        service = f"mobile_app_{slugify(entry.data.get('device_name') or '')}"
        if hass.services.has_service("notify", service):
            out.append(service)
    return out


def message(kind: str, actor: str, titles: list[str], list_name: str) -> tuple[str, str]:
    """The notification's title and text. Kept short: it may pass through Google's push service."""
    if kind == "assigned":
        return f"{actor} assigned you a task", f"{titles[0]} (in {list_name})"
    if len(titles) == 1:
        return f"{actor} completed a task", f"{titles[0]} (in {list_name})"
    shown = ", ".join(titles[:3]) + ("…" if len(titles) > 3 else "")
    return f"{actor} completed {len(titles)} tasks in {list_name}", shown


class Notifier:
    """Listens for shared activity and sends the notifications."""

    def __init__(self, hass: HomeAssistant, store: DoableStore) -> None:
        self.hass = hass
        self.store = store
        # (recipient, list_id, actor) -> gathered completions and the timer that sends them
        self._pending: dict[tuple[str, str, str | None], dict[str, Any]] = {}
        self._unsub: Callable[[], None] | None = None

    @callback
    def async_start(self) -> None:
        self._unsub = async_dispatcher_connect(self.hass, SIGNAL_ACTIVITY, self._activity)

    @callback
    def async_stop(self) -> None:
        if self._unsub:
            self._unsub()
            self._unsub = None
        for pending in self._pending.values():
            pending["cancel"]()
        self._pending.clear()

    @callback
    def _activity(self, items: list[dict[str, Any]]) -> None:
        for item in items:
            for recipient in item["recipients"]:
                if item["kind"] == "assigned":
                    self.hass.async_create_background_task(
                        self._send(recipient, "assigned", item["actor"], [item], item["list_name"]), "doable notify"
                    )
                else:
                    self._gather(recipient, item)

    @callback
    def _gather(self, recipient: str, item: dict[str, Any]) -> None:
        key = (recipient, item["list_id"], item["actor"])
        pending = self._pending.get(key)
        if pending is None:

            @callback
            def fire(_now) -> None:
                done = self._pending.pop(key, None)
                if done:
                    self.hass.async_create_background_task(
                        self._send(recipient, "completed", item["actor"], done["items"], done["list_name"]), "doable notify"
                    )

            pending = {"items": [], "list_name": item["list_name"], "cancel": async_call_later(self.hass, GATHER_SECONDS, fire)}
            self._pending[key] = pending
        if all(i["task_id"] != item["task_id"] for i in pending["items"]):
            pending["items"].append(item)

    async def _send(self, recipient: str, kind: str, actor_id: str | None, items: list[dict[str, Any]], list_name: str) -> None:
        settings = await self.store.async_run(Database.settings, recipient)
        if settings.get(SETTING[kind]) is False:
            return
        # Still allowed to see it? (The person may have left the list in the meantime.)
        visible = [i for i in items if await self.store.async_run(Database.can_see_task, recipient, i["task_id"])]
        if not visible:
            return
        services = phones(self.hass, recipient)
        if not services:
            return
        actor = "Someone"
        if actor_id and (user := await self.hass.auth.async_get_user(actor_id)) is not None:
            actor = user.name or actor
        title, text = message(kind, actor, [i["title"] for i in visible], list_name)
        first = visible[0]
        target = f"task/{first['task_id']}" if kind == "assigned" or len(visible) == 1 else f"list/{first['list_id']}"
        data = {
            # The Companion app opens Android intent URIs: this one opens Do-able on the task or list.
            "clickAction": f"intent://{target}#Intent;scheme=doable;package={APP_PACKAGE};end",
            "tag": f"doable-{kind}-{first['task_id'] if kind == 'assigned' else first['list_id']}",
            "group": "doable",
            "channel": "Do-able",
        }
        for service in services:
            try:
                await self.hass.services.async_call(
                    "notify", service, {"title": title, "message": text, "data": data}, blocking=True
                )
            except Exception as err:  # noqa: BLE001 - one phone failing must not stop the others
                _LOGGER.warning("Do-able notification to a phone failed: %s", err)
