"""Fold the database's WAL into the main file before a backup."""

from __future__ import annotations

from homeassistant.core import HomeAssistant

from .const import DOMAIN
from .db import Database


async def async_pre_backup(hass: HomeAssistant) -> None:
    store = hass.data.get(DOMAIN)
    if store is not None:
        await store.async_run(Database.checkpoint)


async def async_post_backup(hass: HomeAssistant) -> None:
    """Nothing to undo after a backup."""
