"""Do-able: household to-do lists stored in Home Assistant."""

from __future__ import annotations

from datetime import timedelta

from homeassistant.config_entries import ConfigEntry
from homeassistant.const import Platform
from homeassistant.core import HomeAssistant
from homeassistant.helpers.event import async_track_time_interval

from . import websocket_api
from .const import CONF_MS_CLIENT_ID, CONF_MS_TENANT, DB_FILENAME, DOMAIN, MS_SYNC
from .db import Database
from .mssync import MsSync
from .notify import Notifier
from .store import DoableStore

PLATFORMS = [Platform.TODO]

type DoableConfigEntry = ConfigEntry[DoableStore]


async def async_setup_entry(hass: HomeAssistant, entry: DoableConfigEntry) -> bool:
    """Open the database, register the commands and the todo platform."""
    store = DoableStore(hass, hass.config.path(DB_FILENAME))
    await store.async_open()
    entry.runtime_data = store
    hass.data[DOMAIN] = store

    if not hass.data.get(f"{DOMAIN}_ws"):
        websocket_api.async_register(hass)
        hass.data[f"{DOMAIN}_ws"] = True

    async def prune(_now=None) -> None:
        await store.async_run(Database.prune)

    entry.async_on_unload(async_track_time_interval(hass, prune, timedelta(days=1)))
    hass.async_create_background_task(prune(), "doable prune")

    notifier = Notifier(hass, store)
    notifier.async_start()
    entry.async_on_unload(notifier.async_stop)

    sync = MsSync(hass, store, entry.options.get(CONF_MS_CLIENT_ID, ""), entry.options.get(CONF_MS_TENANT, ""))
    hass.data[MS_SYNC] = sync
    sync.async_start()
    entry.async_on_unload(sync.async_stop)
    entry.async_on_unload(entry.add_update_listener(_options_updated))

    await hass.config_entries.async_forward_entry_setups(entry, PLATFORMS)
    return True


async def _options_updated(hass: HomeAssistant, entry: DoableConfigEntry) -> None:
    """A new Microsoft app ID takes effect after a reload."""
    await hass.config_entries.async_reload(entry.entry_id)


async def async_unload_entry(hass: HomeAssistant, entry: DoableConfigEntry) -> bool:
    """Close the database."""
    unloaded = await hass.config_entries.async_unload_platforms(entry, PLATFORMS)
    if unloaded:
        await entry.runtime_data.async_close()
        hass.data.pop(DOMAIN, None)
        hass.data.pop(MS_SYNC, None)
    return unloaded
