"""Websocket commands: doable/bootstrap, changes, subscribe, mutate, share, leave, users, settings, ms/*."""

from __future__ import annotations

import asyncio
import logging
from typing import Any

import voluptuous as vol

from homeassistant.components import websocket_api
from homeassistant.core import HomeAssistant, callback

from .const import DOMAIN, MAX_OPS_PER_MUTATION, MS_SYNC
from .db import Database, OpError
from .msgraph import GraphError
from .mssync import ListBusy
from .store import DoableStore

_LOGGER = logging.getLogger(__name__)

OP_SCHEMA = vol.Schema(
    {
        vol.Required("op"): vol.In(["create", "update", "delete", "restore"]),
        vol.Required("entity"): vol.In(["list", "task", "step", "reminder", "my_day", "list_pref", "group"]),
        vol.Required("id"): str,
        vol.Optional("values", default=dict): dict,
        vol.Optional("base", default=dict): dict,
    }
)


@callback
def async_register(hass: HomeAssistant) -> None:
    for handler in (
        ws_bootstrap,
        ws_changes,
        ws_subscribe,
        ws_mutate,
        ws_share,
        ws_leave,
        ws_deleted_tasks,
        ws_ms_status,
        ws_ms_link,
        ws_ms_unlink,
        ws_ms_pause,
        ws_ms_lists,
        ws_ms_list_sync,
        ws_ms_list_status,
        ws_ms_sync,
        ws_users,
        ws_settings,
    ):
        websocket_api.async_register_command(hass, handler)


def _store(hass: HomeAssistant) -> DoableStore:
    return hass.data[DOMAIN]


def _user_id(connection: websocket_api.ActiveConnection) -> str:
    user = connection.user
    if user is None or not user.is_active or user.system_generated:
        raise websocket_api.Unauthorized
    return user.id


def _error(connection, msg_id: int, err: OpError) -> None:
    connection.send_error(msg_id, err.code, str(err))


@websocket_api.websocket_command({vol.Required("type"): "doable/bootstrap"})
@websocket_api.async_response
async def ws_bootstrap(hass, connection, msg) -> None:
    """Everything the user may see, and the current revision."""
    user_id = _user_id(connection)
    result = await _store(hass).async_write(Database.bootstrap, user_id)
    connection.send_result(msg["id"], result)


@websocket_api.websocket_command(
    {vol.Required("type"): "doable/changes", vol.Required("since_rev"): vol.All(int, vol.Range(min=0))}
)
@websocket_api.async_response
async def ws_changes(hass, connection, msg) -> None:
    """Changes after since_rev that the user may see."""
    user_id = _user_id(connection)
    result = await _store(hass).async_run(Database.changes_for, user_id, msg["since_rev"])
    connection.send_result(msg["id"], result)


@websocket_api.websocket_command(
    {vol.Required("type"): "doable/subscribe", vol.Optional("since_rev"): vol.All(int, vol.Range(min=0))}
)
@websocket_api.async_response
async def ws_subscribe(hass, connection, msg) -> None:
    """Live stream of changes. Each event has the same shape as doable/changes."""
    user_id = _user_id(connection)
    store = _store(hass)
    msg_id = msg["id"]
    state: dict[str, Any] = {"rev": msg.get("since_rev")}
    if state["rev"] is None:
        state["rev"] = await store.async_run(Database.current_rev)
    lock = asyncio.Lock()
    pending = {"again": False}

    async def push() -> None:
        if lock.locked():
            pending["again"] = True
            return
        async with lock:
            while True:
                pending["again"] = False
                result = await store.async_run(Database.changes_for, user_id, state["rev"])
                if not Database.is_empty(result):
                    connection.send_message(websocket_api.event_message(msg_id, result))
                state["rev"] = result["rev"]
                if not pending["again"]:
                    break

    @callback
    def notify() -> None:
        hass.async_create_background_task(push(), "doable subscription")

    connection.subscriptions[msg_id] = store.async_add_subscriber(notify)
    connection.send_result(msg_id, {"rev": state["rev"]})
    if "since_rev" in msg:
        notify()


@websocket_api.websocket_command(
    {
        vol.Required("type"): "doable/mutate",
        vol.Required("client_id"): vol.All(str, vol.Length(min=8, max=64)),
        vol.Required("ops"): vol.All([OP_SCHEMA], vol.Length(min=1, max=MAX_OPS_PER_MUTATION)),
    }
)
@websocket_api.async_response
async def ws_mutate(hass, connection, msg) -> None:
    """Apply a batch of changes. Each op is applied, in conflict, or refused."""
    user_id = _user_id(connection)
    store = _store(hass)
    result = await store.async_write(Database.mutate, user_id, msg["client_id"], msg["ops"])
    created = [
        op["id"] for op, res in zip(msg["ops"], result.get("results", []), strict=False)
        if op["op"] == "create" and op["entity"] == "list" and res.get("status") == "applied"
    ]
    if created:
        await _default_share(hass, user_id, created)
    connection.send_result(msg["id"], result)


async def _default_share(hass, user_id: str, list_ids: list[str]) -> None:
    """Share lists the person just made with the people in their default sharing setting.

    Only lists made from an app (here), not ones Microsoft To Do sync brings in. People who are
    no longer in the household are skipped; a list that can't be shared is left as it is.
    """
    store = _store(hass)
    settings = await store.async_run(Database.settings, user_id)
    wanted = settings.get("default_share_users")
    if not settings.get("default_share") or not isinstance(wanted, list):
        return
    allowed = {u["id"] for u in await _people(hass)}
    users = [u for u in wanted if isinstance(u, str) and u in allowed and u != user_id]
    if not users:
        return
    for list_id in list_ids:
        try:
            await store.async_write(Database.share, user_id, list_id, users, None)
        except OpError as err:
            _LOGGER.debug("Default sharing skipped for a new list: %s", err)


@websocket_api.websocket_command(
    {
        vol.Required("type"): "doable/share",
        vol.Required("list_id"): str,
        vol.Required("user_ids"): [str],
        vol.Optional("expose_entity"): bool,
    }
)
@websocket_api.async_response
async def ws_share(hass, connection, msg) -> None:
    """Set the members of a list (owner only)."""
    user_id = _user_id(connection)
    allowed = {u["id"] for u in await _people(hass)}
    # Someone already on the list stays allowed after their HA account is switched off, so the
    # owner can still change the rest of the sharing (the app sends the whole member set).
    current = {m["user_id"] for m in await _store(hass).async_run(Database.members, [msg["list_id"]])}
    unknown = set(msg["user_ids"]) - allowed - current
    if unknown:
        connection.send_error(msg["id"], "unknown_user", "Not a household member")
        return
    try:
        result = await _store(hass).async_write(
            Database.share, user_id, msg["list_id"], msg["user_ids"], msg.get("expose_entity")
        )
    except OpError as err:
        _error(connection, msg["id"], err)
        return
    connection.send_result(msg["id"], result)


@websocket_api.websocket_command({vol.Required("type"): "doable/leave", vol.Required("list_id"): str})
@websocket_api.async_response
async def ws_leave(hass, connection, msg) -> None:
    """Leave a list someone else shared with you."""
    user_id = _user_id(connection)
    try:
        result = await _store(hass).async_write(Database.leave, user_id, msg["list_id"])
    except OpError as err:
        _error(connection, msg["id"], err)
        return
    connection.send_result(msg["id"], result)


@websocket_api.websocket_command({vol.Required("type"): "doable/deleted_tasks", vol.Required("list_id"): str})
@websocket_api.async_response
async def ws_deleted_tasks(hass, connection, msg) -> None:
    """A list's recycle bin. Restoring is the ordinary "restore" op through doable/mutate."""
    user_id = _user_id(connection)
    try:
        tasks = await _store(hass).async_run(Database.deleted_tasks, user_id, msg["list_id"])
    except OpError as err:
        _error(connection, msg["id"], err)
        return
    connection.send_result(msg["id"], {"tasks": tasks})


async def _people(hass: HomeAssistant) -> list[dict[str, str]]:
    users = await hass.auth.async_get_users()
    return sorted(
        (
            {"id": u.id, "name": u.name or ""}
            for u in users
            if u.is_active and not u.system_generated
        ),
        key=lambda u: u["name"].lower(),
    )


@websocket_api.websocket_command({vol.Required("type"): "doable/users"})
@websocket_api.async_response
async def ws_users(hass, connection, msg) -> None:
    """HA users who can be added to lists."""
    _user_id(connection)
    connection.send_result(msg["id"], {"users": await _people(hass)})


@websocket_api.websocket_command(
    {vol.Required("type"): "doable/settings", vol.Optional("values"): dict}
)
@websocket_api.async_response
async def ws_settings(hass, connection, msg) -> None:
    """Read the user's settings, or change some of them."""
    user_id = _user_id(connection)
    store = _store(hass)
    try:
        if msg.get("values"):
            result = await store.async_write(Database.set_settings, user_id, msg["values"])
        else:
            result = await store.async_run(Database.settings, user_id)
    except OpError as err:
        _error(connection, msg["id"], err)
        return
    connection.send_result(msg["id"], {"settings": result})


# -- Microsoft To Do sync: each person links and unlinks only their own account ------------


def _ms(hass: HomeAssistant):
    return hass.data.get(MS_SYNC)


@websocket_api.websocket_command({vol.Required("type"): "doable/ms/status"})
@websocket_api.async_response
async def ws_ms_status(hass, connection, msg) -> None:
    """Whether sync is set up in HA, and the person's own link."""
    user_id = _user_id(connection)
    sync = _ms(hass)
    if sync is None:
        connection.send_result(msg["id"], {"configured": False, "linked": False})
        return
    connection.send_result(msg["id"], await sync.async_status(user_id))


@websocket_api.websocket_command({vol.Required("type"): "doable/ms/link"})
@websocket_api.async_response
async def ws_ms_link(hass, connection, msg) -> None:
    """Start linking: returns the code to enter at the verification address."""
    user_id = _user_id(connection)
    sync = _ms(hass)
    if sync is None or not sync.configured:
        connection.send_error(msg["id"], "not_configured", "Microsoft To Do sync is not set up in Home Assistant")
        return
    try:
        result = await sync.async_link_start(user_id)
    except GraphError as err:
        connection.send_error(msg["id"], "microsoft_error", err.code)
        return
    connection.send_result(msg["id"], result)


@websocket_api.websocket_command({vol.Required("type"): "doable/ms/unlink"})
@websocket_api.async_response
async def ws_ms_unlink(hass, connection, msg) -> None:
    """Forget the person's Microsoft account. Lists stay on both sides."""
    user_id = _user_id(connection)
    sync = _ms(hass)
    if sync is not None:
        await sync.async_unlink(user_id)
    connection.send_result(msg["id"], {"linked": False})


@websocket_api.websocket_command({vol.Required("type"): "doable/ms/pause", vol.Required("paused"): bool})
@websocket_api.async_response
async def ws_ms_pause(hass, connection, msg) -> None:
    """Pause or resume the person's own sync. Pausing keeps the link and pairings, unlike unlinking."""
    user_id = _user_id(connection)
    sync = _ms(hass)
    if sync is None or not await sync.async_pause(user_id, msg["paused"]):
        connection.send_error(msg["id"], "not_linked", "Microsoft To Do is not linked")
        return
    connection.send_result(msg["id"], {"paused": msg["paused"]})


@websocket_api.websocket_command({vol.Required("type"): "doable/ms/lists"})
@websocket_api.async_response
async def ws_ms_lists(hass, connection, msg) -> None:
    """The caller's own lists on both sides and whether each syncs with To Do."""
    user_id = _user_id(connection)
    sync = _ms(hass)
    if sync is None:
        connection.send_result(msg["id"], {"lists": []})
        return
    connection.send_result(msg["id"], {"lists": await sync.async_lists(user_id)})


@websocket_api.websocket_command({vol.Required("type"): "doable/ms/list_status", vol.Required("list_id"): str})
@websocket_api.async_response
async def ws_ms_list_status(hass, connection, msg) -> None:
    """Whether one of the caller's own lists syncs with To Do (for the list's menu)."""
    user_id = _user_id(connection)
    sync = _ms(hass)
    status = None
    if sync is not None and await sync.store.async_run(Database.ms_account, user_id) is not None:
        status = await sync.async_list_status(user_id, msg["list_id"])
    if status is None:
        connection.send_error(msg["id"], "not_found", "No such list of yours, or To Do is not linked")
        return
    connection.send_result(msg["id"], status)


@websocket_api.websocket_command(
    {
        vol.Required("type"): "doable/ms/list_sync",
        vol.Exclusive("list_id", "list"): str,
        vol.Exclusive("remote_id", "list"): str,
        vol.Required("enabled"): bool,
    }
)
@websocket_api.async_response
async def ws_ms_list_sync(hass, connection, msg) -> None:
    """Switch syncing of one of the caller's own lists (a Do-able list or a To Do list) on or off."""
    user_id = _user_id(connection)
    sync = _ms(hass)
    list_id, remote_id = msg.get("list_id"), msg.get("remote_id")
    result = None
    if sync is not None and (list_id is not None or remote_id is not None):
        try:
            result = await sync.async_set_list_sync(user_id, list_id, remote_id, msg["enabled"])
        except ListBusy:
            connection.send_error(msg["id"], "busy", "Wait for the last list change to finish")
            return
    if result is None:
        connection.send_error(msg["id"], "not_found", "No such list of yours")
        return
    connection.send_result(msg["id"], result)


@websocket_api.websocket_command({vol.Required("type"): "doable/ms/sync", vol.Optional("list_id"): str})
@websocket_api.async_response
async def ws_ms_sync(hass, connection, msg) -> None:
    """Start the person's sync round now; doable/ms/status shows when it has finished.

    With list_id (pull to refresh in a list), only that list of the caller's own syncs, and the
    answer comes when it has finished: ok, error (with the error), busy, or not_synced.
    """
    user_id = _user_id(connection)
    sync = _ms(hass)
    if sync is None or not sync.configured:
        connection.send_error(msg["id"], "not_configured", "Microsoft To Do sync is not set up in Home Assistant")
        return
    status = await sync.async_status(user_id)
    if not status["linked"]:
        connection.send_result(msg["id"], {"status": "not_linked"})
        return
    if status.get("paused"):
        connection.send_result(msg["id"], {"status": "paused"})
        return
    if "list_id" in msg:
        one = await sync.async_list_status(user_id, msg["list_id"])
        if one is None:
            connection.send_error(msg["id"], "not_found", "No such list of yours")
            return
        if not one["synced"]:
            connection.send_result(msg["id"], {"status": "not_synced"})
            return
        result = await sync.async_sync_user(user_id, msg["list_id"])
        connection.send_result(msg["id"], {k: v for k, v in result.items() if k in ("status", "error")})
        return
    hass.async_create_background_task(sync.async_sync_user(user_id), "doable microsoft sync")
    connection.send_result(msg["id"], {"status": "started"})
