"""Do-able: household to-do lists stored in Home Assistant."""

from __future__ import annotations

from datetime import timedelta

from homeassistant.config_entries import ConfigEntry
from homeassistant.const import Platform
from homeassistant.core import HomeAssistant
from homeassistant.helpers.event import async_track_time_interval

from . import websocket_api
from .const import DB_FILENAME, DOMAIN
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
        await store.async_read("prune")

    entry.async_on_unload(async_track_time_interval(hass, prune, timedelta(days=1)))
    hass.async_create_background_task(prune(), "doable prune")

    await hass.config_entries.async_forward_entry_setups(entry, PLATFORMS)
    return True


async def async_unload_entry(hass: HomeAssistant, entry: DoableConfigEntry) -> bool:
    """Close the database."""
    unloaded = await hass.config_entries.async_unload_platforms(entry, PLATFORMS)
    if unloaded:
        await entry.runtime_data.async_close()
        hass.data.pop(DOMAIN, None)
    return unloaded
