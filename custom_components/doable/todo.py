"""Lists with expose_entity on, as standard HA todo entities."""

from __future__ import annotations

from datetime import UTC, date, datetime
from typing import Any

from homeassistant.components.todo import (
    TodoItem,
    TodoItemStatus,
    TodoListEntity,
    TodoListEntityFeature,
)
from homeassistant.core import HomeAssistant, callback
from homeassistant.exceptions import HomeAssistantError
from homeassistant.helpers.dispatcher import async_dispatcher_connect
from homeassistant.helpers.entity_platform import AddConfigEntryEntitiesCallback

from . import DoableConfigEntry
from . import quantity
from .const import DOMAIN, SIGNAL_CHANGED
from .db import Database, OpError
from .store import DoableStore


async def async_setup_entry(
    hass: HomeAssistant,
    entry: DoableConfigEntry,
    async_add_entities: AddConfigEntryEntitiesCallback,
) -> None:
    """Add an entity per exposed list, and keep the set in step with the database."""
    store = entry.runtime_data
    entities: dict[str, DoableTodoList] = {}

    async def sync_entities(_touched: set[str] | None = None) -> None:
        exposed = {row["id"]: row for row in await store.async_run(Database.exposed_lists)}
        new = [DoableTodoList(store, row) for list_id, row in exposed.items() if list_id not in entities]
        for list_id in list(entities):
            if list_id not in exposed:
                entity = entities.pop(list_id)
                await entity.async_remove(force_remove=True)
        for entity in new:
            entities[entity.list_id] = entity
        if new:
            async_add_entities(new)
        for list_id, row in exposed.items():
            entities[list_id].set_list_row(row)

    await sync_entities()

    @callback
    def on_change(touched: set[str]) -> None:
        hass.async_create_task(sync_entities(touched))

    entry.async_on_unload(async_dispatcher_connect(hass, SIGNAL_CHANGED, on_change))


class DoableTodoList(TodoListEntity):
    """A Do-able list as a todo entity."""

    _attr_has_entity_name = False
    _attr_should_poll = False
    _attr_supported_features = (
        TodoListEntityFeature.CREATE_TODO_ITEM
        | TodoListEntityFeature.UPDATE_TODO_ITEM
        | TodoListEntityFeature.DELETE_TODO_ITEM
        | TodoListEntityFeature.SET_DUE_DATE_ON_ITEM
        | TodoListEntityFeature.SET_DESCRIPTION_ON_ITEM
    )

    def __init__(self, store: DoableStore, row: dict[str, Any]) -> None:
        self._store = store
        self.list_id = row["id"]
        self._attr_unique_id = f"{DOMAIN}_{row['id']}"
        self._attr_name = row["name"]
        self._attr_todo_items = []
        self._tasks: dict[str, dict[str, Any]] = {}
        self._shopping = False

    @callback
    def set_list_row(self, row: dict[str, Any]) -> None:
        if row["name"] != self._attr_name:
            self._attr_name = row["name"]
            if self.hass is not None and self.entity_id:
                self.async_write_ha_state()

    async def async_added_to_hass(self) -> None:
        await self._refresh()
        self.async_on_remove(
            async_dispatcher_connect(self.hass, SIGNAL_CHANGED, self._on_change)
        )

    @callback
    def _on_change(self, touched: set[str]) -> None:
        if self.list_id in touched:
            self.hass.async_create_task(self._refresh())

    async def _refresh(self) -> None:
        tasks = await self._store.async_run(Database.list_tasks, self.list_id)
        # Starred tasks first, as in the app; otherwise the list's own order (newest on top).
        tasks = sorted(tasks, key=lambda t: not t["important"])
        lst = await self._store.async_run(Database.get_list, self.list_id)
        self._shopping = bool(lst and lst.get("kind") == "shopping")
        self._tasks = {t["id"]: t for t in tasks}
        self._attr_todo_items = [
            TodoItem(
                uid=t["id"],
                summary=quantity.join(t["title"], t.get("quantity")),
                status=TodoItemStatus.COMPLETED if t["completed_at"] else TodoItemStatus.NEEDS_ACTION,
                due=date.fromisoformat(t["due"]) if t["due"] else None,
                description=t["notes"] or None,
            )
            for t in tasks
        ]
        if self.hass is not None and self.entity_id:
            self.async_write_ha_state()

    def _values(self, item: TodoItem, current: dict[str, Any] | None = None) -> dict[str, Any]:
        """The task fields for an item. current is the task an update changes."""
        values: dict[str, Any] = {}
        shown = quantity.join(current["title"], current.get("quantity")) if current else None
        if item.summary is not None and item.summary != shown:
            # Shopping lists read a quantity as someone types or says it ("eggs 3", "two milk").
            # Another task that has one shows "Title (quantity)", so read that back out.
            # An unchanged summary leaves title and quantity alone.
            values["title"] = item.summary
            if self._shopping:
                values["title"], values["quantity"] = quantity.parse(item.summary)
            elif current and current.get("quantity"):
                values["title"], values["quantity"] = quantity.split(item.summary)
        if item.status is not None:
            values["completed_at"] = (
                datetime.now(UTC).isoformat(timespec="seconds")
                if item.status == TodoItemStatus.COMPLETED
                else None
            )
        due = item.due
        if isinstance(due, datetime):
            due = due.date()
        values["due"] = due.isoformat() if due else None
        values["notes"] = item.description or ""
        return values

    def _user(self) -> str | None:
        return self._context.user_id if self._context else None

    async def async_create_todo_item(self, item: TodoItem) -> None:
        try:
            await self._store.async_write(Database.entity_create, self._user(), self.list_id, self._values(item))
        except OpError as err:
            raise HomeAssistantError(str(err)) from err

    async def async_update_todo_item(self, item: TodoItem) -> None:
        values = self._values(item, self._tasks.get(item.uid or ""))
        if item.status == TodoItemStatus.COMPLETED:
            current = next((i for i in self._attr_todo_items or [] if i.uid == item.uid), None)
            if current and current.status == TodoItemStatus.COMPLETED:
                values.pop("completed_at")  # keep the original completion time
        try:
            await self._store.async_write(Database.entity_update, self._user(), self.list_id, item.uid, values)
        except OpError as err:
            raise HomeAssistantError(str(err)) from err

    async def async_delete_todo_items(self, uids: list[str]) -> None:
        try:
            await self._store.async_write(Database.entity_delete, self._user(), self.list_id, uids)
        except OpError as err:
            raise HomeAssistantError(str(err)) from err
