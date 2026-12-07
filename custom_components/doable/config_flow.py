"""Config flow for Do-able: one entry; options hold the Microsoft To Do sync app."""

from __future__ import annotations

import re
from typing import Any

import voluptuous as vol

from homeassistant.config_entries import ConfigEntry, ConfigFlow, ConfigFlowResult, OptionsFlow
from homeassistant.core import callback

from .const import CONF_MS_CLIENT_ID, CONF_MS_TENANT, DOMAIN

GUID = re.compile(r"^[0-9a-fA-F]{8}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{12}$")
TENANTS = ("consumers", "common", "organizations")


class DoableConfigFlow(ConfigFlow, domain=DOMAIN):
    """Set up Do-able."""

    VERSION = 1

    async def async_step_user(self, user_input: dict[str, Any] | None = None) -> ConfigFlowResult:
        if user_input is not None:
            return self.async_create_entry(title="Do-able", data={})
        return self.async_show_form(step_id="user")

    @staticmethod
    @callback
    def async_get_options_flow(config_entry: ConfigEntry) -> OptionsFlow:
        return DoableOptionsFlow()


class DoableOptionsFlow(OptionsFlow):
    """Microsoft To Do sync: the app registration everyone links through."""

    async def async_step_init(self, user_input: dict[str, Any] | None = None) -> ConfigFlowResult:
        errors: dict[str, str] = {}
        if user_input is not None:
            client_id = user_input.get(CONF_MS_CLIENT_ID, "").strip()
            tenant = user_input.get(CONF_MS_TENANT, "consumers").strip() or "consumers"
            if client_id and not GUID.match(client_id):
                errors[CONF_MS_CLIENT_ID] = "invalid_client_id"
            if tenant not in TENANTS and not GUID.match(tenant):
                errors[CONF_MS_TENANT] = "invalid_tenant"
            if not errors:
                return self.async_create_entry(data={CONF_MS_CLIENT_ID: client_id, CONF_MS_TENANT: tenant})
        options = self.config_entry.options
        schema = vol.Schema(
            {
                vol.Optional(CONF_MS_CLIENT_ID, default=options.get(CONF_MS_CLIENT_ID, "")): str,
                vol.Optional(CONF_MS_TENANT, default=options.get(CONF_MS_TENANT, "consumers")): str,
            }
        )
        return self.async_show_form(step_id="init", data_schema=schema, errors=errors)
