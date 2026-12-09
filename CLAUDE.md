# Do-able

Self-hosted replacement for Microsoft To Do (retiring 30 June 2027): a Home Assistant custom integration plus a native Android app. The full plan is in `docs/PLAN.md`; read it before making design decisions. Screen mockups are in `docs/designs/`.

## Repo layout

- `custom_components/doable/` – HA custom integration (Python), installable as a custom repository from the HA Marketplace (formerly HACS; `hacs.json` at repo root). It must stay in a root `custom_components/` folder or the repository check fails.
- `tests/` – pytest with `pytest-homeassistant-custom-component`
- `android/` – Android app (Kotlin, Jetpack Compose, Material 3, Room, OkHttp, WorkManager, Glance)
- `docs/` – plan, designs, decisions

## Fixed decisions

- Integration domain `doable`; display name "Do-able"; Android package `com.michaelp.doable` (never change it after the first install: Android would treat it as a different app).
- Storage: one SQLite file `/config/doable.db` (WAL), Python `sqlite3` on one connection in a dedicated single-thread executor owned by the integration (not HA's shared pool). No ORM, minimal dependencies.
- API: custom websocket commands `doable/*` (bootstrap, changes, subscribe, mutate, share, users, settings); HTTP only for file uploads under `/api/doable/files`.
- Sync: household-wide revision counter + `changes` log; client-generated UUIDs; `client_id` idempotency; field-level conflict detection using base values; explicit `revoked`/`gone` events when someone loses access (rules in PLAN.md).
- Auth: HA's standard OAuth2 login flow in the app; refresh token in encrypted storage. No long-lived tokens, no certificate pinning.
- Remote access: existing nginx reverse proxy with Let's Encrypt on a public IP. Nothing in the code may assume Nabu Casa.
- Reminders: per user (`reminders` table), local AlarmManager alarms on the phone; shared-activity notifications via HA `notify.mobile_app_*`. No Firebase.
- Lists can optionally be exposed as HA `todo` entities (`expose_entity`).

## Security rules (non-negotiable)

- Every command and every subscription/change event goes through one central membership check; add a test for cross-user access for each new command.
- Never write attachments to `/config/www`; sanitise file names; 25 MB limit; serve as downloads.
- Render task text as plain text in any web UI.
- Never commit secrets, tokens, keystores or the user's HA URL.

## Working rules

- Build phase 1 first (see roadmap in PLAN.md); integration before the Android app.
- Develop and test against a separate test HA instance (dev container), never the live home server.
- Run `ruff check custom_components tests`, `pytest` and hassfest before declaring integration work done; run `./gradlew test lint` for Android work.
- Keep PLAN.md as the source of truth: if a decision changes, update it in the same change.
- Bump the version in `custom_components/doable/manifest.json` in every change that will be merged (minor version per change); the release workflow publishes it and the app reads it.
