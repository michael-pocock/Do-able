# First prompt for Claude Code

Paste this into Claude Code from the repo root, after copying this starter folder in.

---

Read CLAUDE.md and docs/PLAN.md. We're starting phase 1 with the Home Assistant integration only; the Android app comes later.

1. Set up the repo layout from CLAUDE.md: `integration/custom_components/doable/` with manifest.json, hacs.json at the root, a dev container or script that runs a separate test Home Assistant instance, and pytest with pytest-homeassistant-custom-component. Add a hassfest GitHub Action.
2. Implement storage: the SQLite schema from PLAN.md (phase 1 tables), WAL mode, migrations by schema version, and the revision counter plus `changes` log.
3. Implement the websocket commands `doable/bootstrap`, `doable/changes`, `doable/subscribe`, `doable/mutate`, `doable/share`, `doable/users` and `doable/settings`, with one central membership check, client_id idempotency, field-level conflict detection and the "Losing access" events as described in PLAN.md.
4. Implement repeating tasks (complete one → create the next occurrence) and the per-user My Day.
5. Expose lists with `expose_entity` as `todo` entities that support the standard todo actions.
6. Write tests for every command, including cross-user access attempts and conflict cases from the conflict rules table.
7. Later in phase 1, as its own piece of work: the Microsoft To Do import through Microsoft Graph (see Migration in PLAN.md).

Before writing code, give me a short plan of the files you'll create and ask anything that's unclear. Don't touch my live Home Assistant.
