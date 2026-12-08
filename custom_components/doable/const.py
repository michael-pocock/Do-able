"""Constants for Do-able."""

from __future__ import annotations

import uuid

DOMAIN = "doable"
DB_FILENAME = "doable.db"

# Sent with the set of list ids that changed, after every committed write.
SIGNAL_CHANGED = f"{DOMAIN}_changed"
# Shared activity to tell people about (assigned to them, completed in a shared list).
SIGNAL_ACTIVITY = f"{DOMAIN}_activity"

# Changes log and idempotency records older than this are pruned.
RETENTION_DAYS = 90

# Namespace for ids that phones must be able to derive offline.
ID_NAMESPACE = uuid.UUID("6f6d1d0e-4c55-4b8e-9d4e-2f0b5f6a1c01")

MAX_OPS_PER_MUTATION = 500
MAX_SETTINGS = 50
MAX_SETTING_BYTES = 2048

ROLE_OWNER = "owner"
ROLE_MEMBER = "member"

# Options: the Microsoft Entra app used for Microsoft To Do sync.
CONF_MS_CLIENT_ID = "ms_client_id"
CONF_MS_TENANT = "ms_tenant"

# hass.data key of the Microsoft To Do sync manager.
MS_SYNC = f"{DOMAIN}_ms_sync"

# The recycle bin shows at most this many deleted tasks of a list.
MAX_BIN_TASKS = 500
