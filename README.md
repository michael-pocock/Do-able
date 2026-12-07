# Do-able

Household to-do lists stored in Home Assistant, replacing Microsoft To Do (retiring 30 June 2027). A custom integration plus an Android app. See [docs/PLAN.md](docs/PLAN.md).

## Status

Phase 1, integration only: storage, sync, sharing, repeating tasks, My Day and `todo` entities. No Android app yet.

## Install

In Home Assistant 2026.11 or newer, open the Marketplace (formerly HACS), choose **Add from link** and enter this repository's URL. Install Do-able, restart Home Assistant, then add the Do-able integration under Settings > Devices & services.

## Develop

Open the repo in the dev container (or run `scripts/setup`), then:

- `scripts/test` runs the tests.
- `scripts/develop` starts a throwaway Home Assistant on port 8123 with Do-able linked in. It never touches your live server.

## Websocket API

All commands need a logged-in HA user and only ever return lists that user is a member of.

| Command | Fields | Result |
| --- | --- | --- |
| `doable/bootstrap` | | `lists`, `members`, `tasks`, `steps`, `reminders`, `my_day`, `list_prefs`, `settings`, `rev` |
| `doable/changes` | `since_rev` | Same keys with changed rows, plus `gone.tasks`, `revoked`, `rev`; or `reset: true` |
| `doable/subscribe` | optional `since_rev` | Result `{rev}`, then events shaped like `doable/changes` |
| `doable/mutate` | `client_id`, `ops[]` | `results[]` (`applied`, `conflict` with `fields` and `current`, or `error`), `rev` |
| `doable/share` | `list_id`, `user_ids` (all members besides the owner), optional `expose_entity` | `members`, `rev` |
| `doable/users` | | `users[]` with `id`, `name` |
| `doable/settings` | optional `values` | `settings` |

An op is `{op: create|update|delete|restore, entity: list|task|step|reminder|my_day|list_pref, id, values, base}`. For `reminder` and `my_day` the id is the task id; for `list_pref` it is the list id.

## Licence

MIT, see [LICENSE](LICENSE).
