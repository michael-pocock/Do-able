# Do-able

Household to-do lists stored in Home Assistant, replacing Microsoft To Do (retiring 30 June 2027). A custom integration plus an Android app. See [docs/PLAN.md](docs/PLAN.md).

## Status

Phase 1. Integration: storage, sync, sharing, repeating tasks, My Day, `todo` entities and two-way Microsoft To Do sync. Android app: login, offline sync, lists, tasks, steps, My Day, Important, Planned and search.

## Install

In Home Assistant 2026.11 or newer, open the Marketplace (formerly HACS), choose **Add from link** and enter this repository's URL. Install Do-able, restart Home Assistant, then add the Do-able integration under Settings > Devices & services.

## Microsoft To Do sync

Optional, until you switch over. In the Microsoft Entra admin centre, use an app registration that allows personal Microsoft accounts, has **Allow public client flows** turned on, and has the delegated Microsoft Graph permissions `Tasks.ReadWrite` and `offline_access` (no client secret). In Home Assistant, open Settings > Devices & services > Do-able > **Configure** and enter its Application (client) ID. Then each person opens **Microsoft To Do sync** from the app's menu and links their own account with the code it shows.

## Develop

Open the repo in the dev container (or run `scripts/setup`), then:

- `scripts/test` runs the tests.
- `scripts/develop` starts a throwaway Home Assistant on port 8123 with Do-able linked in. It never touches your live server.

## Android app

`android/` holds the app (package `com.michaelp.doable`). GitHub Actions builds it on every push: open the latest **Android** run under Actions and download the `doable-apk` artifact (signed) or `doable-debug-apk`. Sign in with your Home Assistant address; the app uses Home Assistant's normal login, identified by [the Do-able login page](https://michael-pocock.github.io/Do-able/).

## Websocket API

All commands need a logged-in HA user and only ever return lists that user is a member of.

| Command | Fields | Result |
| --- | --- | --- |
| `doable/bootstrap` | | `lists`, `members`, `tasks`, `steps`, `reminders`, `my_day`, `list_prefs`, `groups`, `settings`, `rev` |
| `doable/changes` | `since_rev` | Same keys with changed rows, plus `gone.tasks`, `revoked`, `rev`; or `reset: true` |
| `doable/subscribe` | optional `since_rev` | Result `{rev}`, then events shaped like `doable/changes` |
| `doable/mutate` | `client_id`, `ops[]` | `results[]` (`applied`, `conflict` with `fields` and `current`, or `error`), `rev` |
| `doable/share` | `list_id`, `user_ids` (all members besides the owner), optional `expose_entity` | `members`, `rev` |
| `doable/leave` | `list_id` (a member leaves a list shared with them; not the owner) | `list_id`, `rev` |
| `doable/deleted_tasks` | `list_id` (members only) | `tasks`: the recycle bin, newest first; restore with the `restore` op |
| `doable/ms/status` | none | `configured`, `linked`, `account`, `last_sync`, `last_error`, `syncing`, `pending` (a sign-in code) |
| `doable/ms/link` | none (links the caller's own Microsoft account) | `user_code`, `verification_uri`, `expires_at` |
| `doable/ms/unlink` | none | `linked: false` |
| `doable/ms/pause` | `paused` (bool; the caller's own sync; pausing stops a running round and keeps the link) | `paused` |
| `doable/ms/lists` | none | `lists`: the caller's To Do lists (`list_id` when synced into Do-able, `remote_id`, `name`, `icon`, `inbox`, `synced`) |
| `doable/ms/list_status` | `list_id` (the caller's own list) | `list_id`, `remote_id`, `synced` |
| `doable/ms/list_sync` | `list_id` or `remote_id`, `enabled` (the caller's own lists only; off by `list_id` converts the list, off by `remote_id` removes the Do-able copy, never To Do's) | `enabled`, `removed`; error `busy` while the last switch is still under way |
| `doable/ms/sync` | none (starts the caller's round) | `status`: `started`, `paused` or `not_linked` |
| `doable/users` | | `users[]` with `id`, `name` |
| `doable/settings` | optional `values` | `settings` |

An op is `{op: create|update|delete|restore, entity: list|task|step|reminder|my_day|list_pref|group, id, values, base}`. For `reminder` and `my_day` the id is the task id; for `list_pref` it is the list id. Groups (`name`, `position`) are personal folders; put a list in one with `list_pref` `group_id`.

## Licence

MIT, see [LICENSE](LICENSE).
