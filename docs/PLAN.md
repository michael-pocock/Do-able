# Do-able: integration plan and app design

As of 7 December 2026.

## Goal and scope

Build a free, self-hosted replacement for Microsoft To Do before it retires on 30 June 2027: a Home Assistant custom integration that stores and syncs the lists, and an Android app that matches To Do's features for a household on Android phones.

- **Users:** a few household members, each with their own HA user account, all on Android.
- **Backend:** a Python custom integration inside HA, domain `doable`, shown to people as Do-able. No separate server, no extra port, no own auth.
- **Clients:** a native Android app (Kotlin, Jetpack Compose), plus a sidebar panel in HA for desktop use.
- **Compatibility:** shared lists can also show up as standard HA `todo` entities, so voice ("add milk to the shopping list"), automations and dashboard cards keep working.
- **Out of scope:** iPhone, Windows and Mac native apps; Outlook flagged emails; Microsoft 365 Copilot features.

## Feature parity with Microsoft To Do

Phase 1 replaces daily use, phase 2 reaches parity, phase 3 adds extras. Outlook flagged email is the only feature dropped.

| Area | To Do feature | How we do it | Phase |
| --- | --- | --- | --- |
| Lists | Custom lists with name, emoji and colour | List record with `name`, `icon`, `color` | 1 |
| Lists | List groups (folders) | `group_id` on a list; groups are per user | 1 |
| Lists | Reorder lists by drag | `position` per user | 1 |
| Lists | Default "Tasks" list | One inbox list per user, created on first login | 1 |
| Lists | Duplicate list | Server command copies list and open tasks | 3 |
| Smart lists | My Day | Per-user `my_day` rows; clears itself at midnight | 1 |
| Smart lists | My Day suggestions | Overdue, due today, due soon, recently added | 2 |
| Smart lists | Important | Filter on `important = true` | 1 |
| Smart lists | Planned (Overdue, Today, Tomorrow, This week, Later) | Filter on `due` or `reminder_at`, grouped by date | 1 |
| Smart lists | Assigned to me | Filter on `assignee = me`; shown on Home while something is assigned to me (done in 0.27.0) | 2 |
| Smart lists | All, Completed | Filters across all lists | 2 |
| Smart lists | Show or hide each smart list | Per-user setting | 2 |
| Tasks | Title, complete, star | Core fields | 1 |
| Tasks | Due date | `due` (date) | 1 |
| Tasks | Reminder at date and time | Per-user `reminders` row (datetime), alarm scheduled on that person's phone | 1 |
| Tasks | Repeat: daily, weekdays, weekly, monthly, yearly, custom | iCalendar RRULE string | 1 |
| Tasks | Steps (subtasks) with progress "1 of 3" | Ordered `steps`, each with title and done | 1 |
| Tasks | Promote a step to a task | Server command | 3 |
| Tasks | Notes | `notes` (plain text, links clickable) | 1 |
| Tasks | Categories (coloured tags) | Shared category set per household | 2 |
| Shopping | Shopping lists: items with a quantity ("16 oz", "2"), + and − for whole-number amounts, keeping any unit ("1 gal" -> "2 gal"), "Purchased" section (ticked items, which also feed autofill), sort by quantity (most first) instead of due date or My Day, quick entry ("milk 2", "2 milk", "milk x2", "16 oz milk", "ground beef 2lbs", "two milk"; numbers that belong to the name, as in "diapers size 3", stay there) and autofill from items added before (up to four: this list's own first, most recent first, then those of other shopping lists; deleted items are left out) | `lists.kind` = `shopping`, `tasks.quantity` (free text, up to 32 characters); schema 6. Due date, reminder, repeat, My Day and steps are hidden (kept, not deleted). The Tasks list is always a task list | 1 |
| Lists | List settings (from the list menu): type (Tasks or Shopping), Sync with Microsoft To Do, and Remove duplicate completed items | `lists.dedup_done` (schema 7). When on, the server keeps only the latest completed task of each name (case and spacing ignored; quantity is a separate field so it never matters) and moves the rest to the recycle bin; it runs when the setting is switched on and whenever a task is completed or moved in. Open tasks are never touched. Completed tasks don't count toward To Do sync's 20-delete safety limit | 1 |
| Shopping | Aisle grouping, in the shop's walking order | Later; only for native lists that don't sync with To Do | 3 |
| Tasks | File attachments (To Do: up to 25 MB) | Stored under `/config/doable/files/`, 25 MB limit | 3 |
| Tasks | Move task to another list | `list_id` change | 1 |
| Tasks | "Created" and "Completed by" info | `created_at`, `completed_at`, `completed_by` | 1 |
| Sharing | Share a list with others | Members chosen from HA users, no invite links | 1 |
| Sharing | Remove member, leave list, owner | Owner and member roles | 2 |
| Sharing | Assign a task to a member | `assignee` (HA user id), set from the task screen of a shared list and shown on the task row. Only a member of the task's list can be assigned; moving the task to a list the assignee can't see, or the assignee leaving the list, clears it (done in 0.27.0) | 2 |
| Sharing | Notifications for assigned or completed tasks | `notify.mobile_app_*` of each of the person's Companion phones (`notify.py`). Completions by one person in one list within 60 s come as one notification. Settings `notify_assigned` and `notify_completed` (on unless switched off). Tapping opens the task or list (`doable://task/<id>`, `doable://list/<id>`) (done in 0.27.0) | 2 |
| Views | Sort: importance, due date, My Day, A to Z, created | Client-side sort, saved per list per user | 1 |
| Views | Show or hide completed tasks | Per list, per user | 1 |
| Views | Search titles, notes and steps | Local search in the app's database | 1 |
| Views | Search inside one list | Search button on every list and smart list; filters titles, notes and quantity in place (every word must match) | 1 |
| Views | Pull down to refresh a list | Catches up with HA and sends the outbox; in a list synced with To Do it also runs that list's To Do sync at once (`doable/ms/sync` with `list_id`, answered when done) | 1 |
| App | Built-in updater | Checks the latest GitHub release (each time the app opens, at most every 15 minutes; a release whose APK isn't attached yet is looked at again next time); "Update" on Home downloads the signed APK attached to the release by the Android workflow, checks its SHA-256 and installs it with PackageInstaller. Android only accepts an APK signed with the same key. Debug builds don't update. Settings shows the app version with "Check for updates" (checks at once) or "Update". A failed check keeps the last result. | 1 |
| App | Settings screen; default sharing | Home's menu has Settings: Microsoft To Do sync, and "Share new lists automatically" with the people to share with. Stored as the user's settings `default_share` and `default_share_users`; the server shares each list created through `doable/mutate` with those people who are still household members (not lists Microsoft To Do sync brings in) | 1 |
| Views | Swipe a task to complete or delete it | Swiping a task row one way ticks it off (or back on, for a done one); the other way deletes it, with Undo, and it goes to the list's recycle bin (done in 0.52.0). Settings > App chooses "Right to complete, left to delete" (default), "Left to complete, right to delete" or off; "right" means on screen, also in right-to-left languages. Kept on the phone only (`meta.swipe_complete`), not per user on the server. Off while selecting or dragging. A swipe acts once: a row that scrolls away before it has slid back (a task just completed moves to Completed, often off screen) comes back settled, not swiped again (before 0.53.0 it ticked the task again, so completed items came back and items put back went away). Undo on the delete snackbar is for the latest delete only and the snackbar goes after a while (done in 0.53.0). The add-task bar sits above the navigation bar (gesture or 3-button) and the keyboard, as the app draws edge to edge (done in 0.51.0) | 1 |
| Views | Drag to reorder tasks, drag to another list | Fractional `position` (base-62 key, at most 255 characters; appending increments the key and putting on top decrements it, so it stays short) | 1 |
| Views | New tasks go on top; starred tasks stay pinned above the rest | A new task (app, HA todo entity, or new in To Do) gets a position before the list's first. The person's own order (no sort chosen) shows starred tasks first, each part in position order; a drag moves a task only within its part. HA todo entities show starred first too | 1 |
| Views | List themes and backgrounds | Colour per list; photos in phase 3 | 2 |
| Settings | Add new tasks on top, starred to top, confirm delete, completion sound | Per-user settings | 2 |
| Platform | Works offline, syncs later | Local database plus change queue (outbox) | 1 |
| Platform | Home screen widget | Glance widget per list or smart list | 2 |
| Platform | Dark mode | Material 3 dynamic colour | 1 |
| Platform | Print or email a list | Android share sheet as text: open tasks only ("Send a copy"); "Send a copy with completed" adds the completed ones | 3 |
| Platform | Outlook flagged email | Dropped | None |

## List kinds

The app holds three kinds of list side by side in one list drawer, each marked with a small icon.

| Kind | Stored | Sharing | Features | Phase |
| --- | --- | --- | --- | --- |
| Do-able list | `doable` integration on the HA server | With HA users | Everything in the parity table | 1 |
| Local list | Only on this phone (Room database) | None | Everything except sharing, assigning and HA voice or automations | 2 |
| Linked HA list | Its own integration (Local To-do, Shopping List, Todoist and others) | Through HA | Title, done, due date or time, description | 3 |

- **Creating lists:** the app creates Do-able lists in HA through `doable/mutate`; if the list is exposed to HA, its `todo` entity appears at once, without a restart. Local lists are created on the phone only.
- **Moving lists:** "Move to Home Assistant" uploads a local list with its tasks and steps, after which it syncs and can be shared. "Keep on this phone only" does the reverse for lists you own; other members lose access, after a confirmation.
- **Linked lists:** pick any existing HA `todo` entity to show in the app. Features the source cannot store (steps, reminders, repeat, star) are hidden for that list. Linked lists are never copied into Do-able's database.
- **Who can be added:** Home Assistant users only. Guests without an HA account are out of scope for now (decided 7 Dec 2026).
- **Sharing from the app:** the list's share button opens the Share screen. The owner adds or removes Home Assistant people and turns the HA to-do entity on or off. Sharing needs a connection (it goes straight to `doable/share`, not the outbox), because other people see it at once. Shared lists are exposed to HA by default when first shared. Members see who has the list.
- **Leaving:** a member can leave a shared list from the list's menu (`doable/leave`, needs a connection). The owner deletes the list instead.
- **Recycle bin:** deleting a task only marks it deleted, so every list has a recycle bin in its menu (`doable/deleted_tasks`, needs a connection). Restore is the ordinary `restore` op; the change that brings a restored task back carries its steps, so a phone set up after the delete gets them too. With Microsoft To Do sync on, a restored task is created in To Do again.
- **Selecting tasks (app):** hold a task without moving it to select it (holding and dragging still reorders), then tap tasks to add or remove them. The top bar shows the count, X cancels, and its menu has Select all, Mark as important, Move, Copy and Delete tasks (with Undo). Copies bring their steps along.
- **Home and list menus (app):** on Home, hold a list or group and drag to move it; a list held over a group's header (its middle; the header lights up with "Drop to add") goes to the end of that group, also when the group is closed. A list dropped right under an open group's header or between its lists joins that group; one dropped just after a group's last list stays outside it, unless it was already in that group (then pulling it left takes it out). The dragged row stays alive when it scrolls out of view, and holding it at the top or bottom edge keeps scrolling. Group headers have a menu (rename, ungroup). Everything else about a list is in the list's own menu: rename (title, emoji and colour together), move to group, share, sort by, reorder tasks (hold and drag), send a copy, recycle bin, duplicate, delete or leave. List colour is the list's shared `color` (one of darkblue, blue, purple, pink, red, green, teal, grey, or none); an emoji typed at the start of a title becomes the list's icon.
- **Backup:** Do-able lists are in HA backups; local lists only in Android's own phone backup, which the app opts into.

## Architecture

We build two things, the integration and the Android app; HA supplies login, remote access, backups, voice and notifications.

```
Android phone                                   Home Assistant server
+---------------------------+                   +------------------------------------------+
| Do-able app               |  websocket+HTTPS  | doable integration (custom_components)   |
|  - Compose screens        | <---------------> |  - commands: bootstrap, changes,         |
|  - Room database + outbox |   via nginx on    |    subscribe, mutate, share, users ...   |
|  - local reminder alarms  |   the public IP   |  - SQLite /config/doable.db              |
+---------------------------+                   |  - sync log, conflict checks, repeats    |
                                                |  - optional todo entity per list         |
+---------------------------+  shared activity  |  - notify.mobile_app_* for activity      |
| HA Companion app          | <---------------- +------------------------------------------+
|  - shows notifications    |                     | Sidebar panel | Voice / automations |
+---------------------------+                     +---------------+---------------------+
```

The app reads only its local copy and syncs over HA's websocket. Shared-activity alerts reach phones through the Companion app, so our app needs no push server.

### Remote access through nginx

The app uses the same public HTTPS address as the Companion app: HA behind nginx, port-forwarded on the UniFi gateway, Let's Encrypt certificate, UniFi geo-blocking to allowed countries. No new port or forward is needed.

- **nginx, websocket:** keep the `Upgrade` and `Connection` headers on `/api/websocket` and set `proxy_read_timeout 90s`; the app pings every 30 seconds.
- **nginx, uploads:** set `client_max_body_size 25m`; the 1 MB default would reject attachments.
- **HA:** `use_x_forwarded_for: true` and `trusted_proxies` set to the nginx address, so login bans see the real client IP.
- **Security:** every household user gets two-factor login (TOTP), `ip_ban_enabled` stays on. The app trusts only public certificates (no pinning; Let's Encrypt renews). The integration adds no endpoint without HA's login.

### Authentication

The app uses HA's standard OAuth2 login flow (the same one the Companion app uses): the user signs in once (password + MFA) in a browser tab, the app receives a refresh token (PKCE S256 protects the code on HA 2026.10 and later; only https addresses are accepted), stores it encrypted (Android Keystore), and silently exchanges it for 30-minute access tokens. No long-lived access tokens, no certificate pinning. Re-login only if the token is revoked from the HA profile page. Signing out revokes the refresh token at `/auth/revoke`.

**Client id (needed before the Android app):** HA's login follows IndieAuth: the `client_id` is a URL, and a redirect to the app (`doable://auth-callback`) is only accepted if it is on the same host as the `client_id`, or if the page at the `client_id` lists it with `<link rel="redirect_uri" href="doable://auth-callback">`. HA's own Companion apps are special-cased in HA's code; Do-able is not. So Do-able needs a small static page that HA can fetch at login time. It is `site/index.html`, published by GitHub Pages at `https://michael-pocock.github.io/Do-able/`, which is the app's `client_id`.

## Data model

Data lives in one SQLite file in HA's config folder (`/config/doable.db`, WAL mode), so HA backups include it. Use Python's built-in `sqlite3` through `hass.async_add_executor_job`; no extra dependencies. Every write bumps a household-wide revision counter, which drives sync.

| Table | Key fields | Notes |
| --- | --- | --- |
| `lists` | id, name, icon, color, owner_id, inbox_of, expose_entity, kind, dedup_done, created_at, rev, deleted | Shared data; `deleted` is a tombstone so offline phones learn about deletes |
| `list_members` | list_id, user_id, role, rev, removed | Role is `owner` or `member`; user_id is the HA user id; `removed` is kept so the removed person's phone learns about it |
| `list_prefs` | user_id, list_id, group_id, position, sort, show_completed, rev | Per-user view of a list |
| `groups` | user_id, id, name, position, rev, deleted | List groups (folders) are personal, as in To Do; deleting one moves its lists out. Added in schema 2 |
| `tasks` | id, list_id, title, notes, important, due, recurrence, assignee, position, created_at, created_by, completed_at, completed_by, quantity, rev, deleted | `completed_at` set means done; `recurrence` is an RRULE such as `FREQ=WEEKLY;BYDAY=MO,WE` |
| `steps` | id, task_id, title, done, position, rev, deleted | Ordered by `position` |
| `reminders` | user_id, task_id, remind_at, rev, deleted | Per user, as in To Do: on a shared list only the person who set a reminder is reminded |
| `my_day` | user_id, task_id, date, rev, deleted | Per user: each person plans their own day, even on shared lists. `date` is the phone's local date, so "clears at midnight" needs no server time zone |
| `categories` | id, name, color | One set per household |
| `task_categories` | task_id, category_id | Many to many |
| `attachments` | id, task_id, filename, mime, size, path | Files under `/config/doable/files/` (never `/config/www`) |
| `user_settings` | user_id, key, value, rev | Smart list toggles, add-on-top, completion sound |
| `linked_lists` | user_id, entity_id, position, group_id | Each person's chosen linked HA lists |
| `changes` | rev, entity, entity_id, op, list_id, prev_list_id, scope_user, target_user, fields, user_id, at | Change log for delta sync; pruned after 90 days. `list_id`/`prev_list_id` decide who may see a change, `scope_user` marks per-user rows (My Day, reminders, prefs, settings), `target_user` is the person added to or removed from a list |
| `applied_mutations` | client_id, rev, at | Idempotency: a retried change is applied only once |

- **Ids:** UUIDs generated by the client, so offline-created items keep their id. The next occurrence of a repeating task gets the derived id `uuid5(namespace, "next:" + task_id)` so a phone can create it offline with the same id. The inbox list is created by the server on first bootstrap with a random id (a derived inbox id could be claimed by another user first).
- **Every synced row has `rev`**, and every row that can be deleted has a tombstone (`deleted` or `removed`), so deletes reach phones that were offline.
- **Repeating tasks** behave like To Do: completing one marks it done and creates the next occurrence as a new task, with steps reset, categories copied and the due date and everyone's reminders moved forward. The server creates it; the phone may create the same id optimistically. A plain monthly or yearly repeat moves to the same day, or to the last day of a shorter month (31 Jan to 28 Feb), never skipping a month. Rules with `COUNT` are refused (each next date comes from the last one alone, so a count would never run out); `UNTIL` works.
- **Positions** are fractional strings (for example `a0`, `a0V`, `a1`), so a drag writes one row instead of renumbering the list.
- **Threading:** one SQLite connection, used only from one dedicated worker thread (a single-thread executor owned by the integration), so writes never race and SQLite never reports "database is locked". Not HA's shared executor pool.
- **Local lists** use the same tables in the phone's Room database, with `kind = local`; their changes never enter the outbox.

## API

The app talks to HA over HA's own websocket connection, using custom commands registered with `websocket_api.async_register_command`; only file uploads use HTTP (`HomeAssistantView`, `requires_auth = True`). Every command checks that the user is a member of the list it touches.

| Command | Sends | Returns |
| --- | --- | --- |
| `doable/bootstrap` | nothing | Everything the user can see, plus the current `rev` |
| `doable/changes` | `since_rev` | Current rows of everything changed after that revision that this user may see, `gone` ids for items that left their view, `revoked` lists, the full contents of newly shared lists, the new `rev`; or `reset: true` if the log was pruned |
| `doable/subscribe` | nothing | A live stream: one event per change the user may see, with its `rev` |
| `doable/mutate` | `client_id`, a list of ops (create, update, delete) with base values | Per op: `applied` with new `rev`, `conflict` with the server's current values, or `error`; an op that fails is refused on its own and the rest of the batch still applies. An update may carry only some fields (a list pref or group with just a new `position`); a list pref position change also carries the list's `group_id`, so the server never keeps an older group |
| `doable/share` | `list_id`, `user_ids` (the full set of members besides the owner; owner only), optional `expose_entity` | The updated member list |
| `doable/leave` | `list_id` (a member removes themselves; the owner deletes the list instead) | `list_id`, `rev`; the member gets a `revoked` event |
| `doable/deleted_tasks` | `list_id` (members only) | `tasks`: the list's deleted tasks, newest first (at most 500), with `steps_total`, `deleted_at` and `deleted_by` while the change log still has them |
| `doable/users` | nothing | HA users who can be added to lists (people, not system users) |
| `doable/settings` | key and value (or nothing, to read) | The user's settings |
| `POST /api/doable/files` | multipart file, `task_id` | Attachment record (25 MB limit) |
| `GET /api/doable/files/{id}` | nothing | The file (as a download), after a membership check |

**HA entities:** lists with `expose_entity = true` are `todo` entities. Built-in actions (`todo.add_item`, `todo.update_item`, `todo.get_items`, `todo.remove_item`) map to title, done, due and notes, so voice and automations work; anything richer goes through the commands above.

**Linked lists** use HA's own to-do API, not ours: the websocket commands `todo/item/list` and `todo/item/subscribe`, and the `todo.*` actions.

## Sync, offline and conflicts

Conflicts are detected per field, not per task, so two people editing different parts of the same task never collide.

**How a change travels**

1. The app writes the change to its local database at once, so the screen updates even offline.
2. It adds an op to an outbox: the entity id, the new values, and the values it saw before the edit (the base).
3. When online, the app first fetches changes since its last `rev`, then sends the outbox in order.
4. The server compares each changed field's base with its current value. Equal: applied. Different: that field is a conflict; the other fields still apply.
5. Every phone with the app open receives the result through `subscribe` within a second.
6. A batch HA can't take at all (Do-able reloading, a server error) stays in the outbox and is sent again later with the same `client_id`; only a batch HA calls malformed (`invalid_format`) is dropped. On the server an op that fails unexpectedly is refused on its own (`server_error`). When a batch or an op is refused, the app loads everything again (`bootstrap`), so the phone shows what the server kept.

**Losing access**

The membership check filters by who is on a list now, so leaving a list needs its own events, or the person's phone would keep a stale copy forever.

- **Removed from a list:** the removal is logged with `target_user`; that person gets one `revoked` event for the list and their phone deletes it and its tasks.
- **Task moved to a list you can't see:** the move is logged with `prev_list_id`; members of the old list who are not members of the new one get the task id in `gone`.
- **Added to a list:** that person's next `changes` (or `subscribe` event) carries the whole list, since its history is older than their `since_rev`.
- `subscribe` events are built by the same function as `changes`, so the one permission check covers both.

**Conflict rules**

| Case | Result |
| --- | --- |
| Different fields of one task | Both changes kept |
| Steps added by two people | Both kept (steps are separate rows) |
| Same field, e.g. both rename a task | Server value stays; the app shows "Anna changed this" with a Keep mine button |
| Notes edited by both | Server value stays; your version is kept as a draft you can restore |
| Done vs not done | Done wins |
| Edit on a deleted task | Delete stays; the app offers Restore (tombstones are kept 90 days) |
| Two drags to the same spot | Both land, ordered by task id |
| My Day, sort, list order | Per user, so never in conflict |

## Reminders and notifications

- **Own reminders:** reminders are per person (`reminders` table). The app schedules an exact alarm (`AlarmManager`) for each of the user's own reminders. It rings offline and survives reboots. Notification buttons: Complete, Snooze 1 hour, Open. Android 14+ needs the exact-alarm permission: ask on first reminder, fall back to inexact alarms. (Done in 0.34.0: `reminders/Reminders.kt` keeps one alarm per reminder of mine on an open task in step with Room, sets them again after a restart or an update, and the first time a reminder is set asks for notifications, then (once allowed) opens the exact-alarm setting. Snooze moves my reminder an hour on, so it syncs like any edit. A reminder whose time passed while the phone was off does not ring late.)
- **Shared activity:** when a task is assigned to you, or someone completes a task on a shared list, the integration calls HA's `notify.mobile_app_<phone>` service for the members who opted in. Keep notification text short (it may pass through Google's push service). Tapping opens our app on that task.
- **Automations:** at each reminder time the integration fires an HA event, `doable_reminder`, with the task and user (phase 2).
- **Per-user control:** each person chooses which shared-activity notifications they get.

## Android app architecture

A single-activity Kotlin app where the local database is the only thing the screens read.

| Layer | Choice | Job |
| --- | --- | --- |
| UI | Jetpack Compose, Material 3 | Screens, drag and drop, dynamic colour and dark mode |
| State | ViewModels with Kotlin Flow | Screens observe database queries and redraw on change |
| Local data | Room (SQLite) | Mirror of the user's lists, tasks and steps, local lists, plus the outbox |
| Sync | OkHttp websocket client, WorkManager | Live subscription while open; outbox flush and catch-up every 15 minutes in the background |
| Auth | HA OAuth login, tokens in encrypted storage | Connects through the existing nginx proxy |
| Reminders | AlarmManager exact alarms | Local reminder notifications |
| Widget | Jetpack Glance | Home screen widget for My Day or any list |
| Recurrence | A small RRULE library | Shows "Every 2 weeks on Mon, Wed" and computes the next date |

Package name `com.michaelp.doable`; installed from a signed APK; no Play Store account needed. Keep the signing key safe.

**Build:** GitHub Actions builds the app (`.github/workflows/android.yml`): unit tests, lint, a debug APK, and a signed release APK when the `DOABLE_KEYSTORE_BASE64` and `DOABLE_KEYSTORE_PASSWORD` secrets are set. Every release must be signed with the same key, or phones refuse the update.

## Repository and install

- The integration lives in a root `custom_components/doable/` folder, as the HA Marketplace (formerly HACS) requires. Households install it with Marketplace > Add from link and the repository URL.
- CI runs hassfest, the Marketplace repository check and the tests on every push.
- **Versions:** one version for the integration and the app, set in `custom_components/doable/manifest.json` (the app's `versionName` and `versionCode` are read from it). Every merged change bumps the minor version (0.19.0, 0.20.0, ...). A push to main that changes it runs `release.yml`, which publishes GitHub release `vX.Y.Z` with generated notes, so the Marketplace shows version numbers and release notes.
- A dev container runs a throwaway HA with the integration linked in, on port 8123 of the dev machine, never the live server.

**Icon:** a house with a tick, white on #1F5FBF (`docs/icon/`); the same mark is the integration's brand icon in Home Assistant.

Screen designs (static HTML mockups, 390x844) are in `docs/designs/`: Home, My Day, a shared list with a conflict notice, Task detail, Share a list. Look: Figtree font, warm My Day tint (#FBF3E6), green shared-list tint (#EAF4EE), accent blue #1F5FBF, star orange #C2410C. They reference a `support.js` from the design tool, so read the markup rather than opening them in a browser.

## Security requirements

1. **Entity exposure:** HA users can read all entity states, so a list becomes a `todo` entity only when `expose_entity` is on (default on for shared lists, off for single-owner lists). Only the list's owner can switch it.
2. **One central permission check** for every command and every `subscribe`/`changes` event: a user only ever receives data from lists they are a member of. Tests must try to read another user's list.
3. **Minimal dependencies:** the integration runs with full HA access; use the standard library where possible and pin versions.
4. **Attachments:** never in `/config/www`; sanitise file names (no path traversal), enforce 25 MB, serve with `Content-Disposition: attachment`.
5. **Sidebar panel:** render all task text as plain text (no HTML injection), since the panel runs with the user's HA session.
6. **Lost phone:** family accounts are non-admin in HA; tokens revocable from the HA profile.
7. **Backups:** HA backups stay encrypted (default); the database uses WAL and a pre-backup checkpoint.
8. **Microsoft tokens:** each person links their own Microsoft account; the refresh token is stored in `doable.db` (like HA's own tokens in `.storage`), never sent to phones, and deleted when the person unlinks or at switch-over.

## Microsoft To Do sync (until switch-over)

Two-way sync through the Microsoft Graph To Do API (works with personal accounts), so the household can use both apps side by side until switching over before 30 June 2027. It replaces the one-off import.

- **Linking:** the HA admin enters the Application (client) ID of an Entra app registration (personal accounts allowed, public client flows on, delegated `Tasks.ReadWrite` and `offline_access`) in the integration's options. Each person then links their own Microsoft account from the app with the device-code flow (`doable/ms/link`): the app shows a code and opens microsoft.com/devicelogin; HA polls for the token. No client secret; the token stays in HA.
- **What syncs:** lists the person owns on both sides. Microsoft's Tasks list (`wellknownListName = defaultList`) pairs with the person's Tasks list. Lists shared with the person (on either side) are synced by their owner only, so nothing is duplicated. Flagged-email lists are skipped. Lists created on either side appear on the other.
- **Choosing lists:** the settings switches list only the person's To Do lists (`doable/ms/lists`; schema 5 adds `ms_choices` and `ms_remote_lists`). Switching one off (`doable/ms/list_sync` with `remote_id`) unpairs it and removes the Do-able copy (soft delete, so it is in the undo window); To Do is never touched. Switching off asks Remove, Convert or Cancel: Remove deletes the list for everyone it is shared with; Convert keeps it in Do-able with its sharing and stops syncing (as the list menu does). The Tasks list can only be converted. One switch at a time per person: another is refused (`busy`) until the change, and the round that brings a list in, have finished; status shows `syncing` meanwhile and the app locks the switches. A To Do list that is off is not brought in; switched on, it comes in again, pairing with a Do-able list of the same name instead of copying. A list's own menu converts it instead (`list_sync` with `list_id`, status from `doable/ms/list_status`): "Stop syncing with To Do" keeps the list in both apps and stops syncing; "Sync with To Do" links a Do-able-only list. A Do-able list with no choice pairs with a To Do list of the same name, but one only in Do-able stays native until linked. Pairing back matches tasks by title, so nothing is copied twice. Choices are kept when a person unlinks.
- **How:** HA runs a sync round per linked person every 2 minutes and about 3 seconds after a change in Do-able; a change made while a round is running starts another round as soon as it ends. Each round reads the lists, then each list's task delta (`/tasks/delta`, delta links saved), up to 4 lists at once, and pushes local changes since the last round. The access token is kept in memory and reused until shortly before it expires (a refused token is renewed once and the round retried). Graph change notifications could bring To Do edits in within seconds later; they need a public webhook and are reported to miss some events, so polling would stay as the backup. Changes from Microsoft are applied as that person's ops, so phones see them like any other edit.
- **Conflicts:** three-way per field against the values both sides agreed at the last round. A field changed on one side takes that side; changed on both, Do-able's value wins, except that done wins over not done.
- **Deletes:** deleted tasks and steps are deleted on the other side. Deleting a whole list is not passed on: the pair is unlinked and the other side keeps its copy. A list deleted in Do-able is also switched off (`ms_choices`), so To Do's copy is not brought in again unless the person switches it on (before 0.57.0 it came back two rounds later).
- **Delete safety:** a task is deleted in To Do only when its row in Do-able exists and is deleted or moved to another list. A task from To Do is paired only once Do-able has saved it; if saving fails, the round keeps its delta link so the same changes are read again, and the status shows the problem. A pairing without a task in Do-able is dropped and the list read again in full, never deleted in To Do. More than 20 deletes in To Do for one list in one round are held back and shown as an error. Each list round is logged at info level. Unlinking stops a running round at once. A person can pause their sync (`doable/ms/pause`, schema 4 adds `ms_accounts.paused`): rounds stop, including one that is running, and the link and pairings stay, so resuming carries on without duplicates. A task listed more than once in one delta is taken once.
- **Completing a repeating task:** both sides make the next occurrence (Do-able's server, and To Do itself). To Do's copy of a task completed in To Do takes the id Do-able derives for its next occurrence, so they are one task; Do-able's next occurrence of a task completed in Do-able waits one round and then pairs with To Do's by title (or is created in To Do if To Do made none).
- **Moves:** a task moved to another synced list is deleted and recreated on the other side (Microsoft gives it a new id). The new list waits until the old list's round has deleted the old copy, so no copy is left behind; such moves don't count toward the 20-delete limit.

| To Do (Graph) | Ours |
| --- | --- |
| `todoTaskList` displayName | `lists.icon` + `lists.name`: To Do keeps a list's icon as an emoji at the start of the name, so a leading emoji is split off into the icon and the two are joined again for To Do |
| task title, body (text) | `title`, `notes` |
| importance `high` | `important = true` |
| status `completed`, completedDateTime | `completed_at` |
| dueDateTime (date in HA's time zone) | `due` |
| reminderDateTime, isReminderOn | the linked person's `reminders` row |
| recurrence: daily, weekly (days), absoluteMonthly, absoluteYearly, with interval | RRULE `FREQ=…;INTERVAL=…;BYDAY=…` |
| checklistItems displayName, isChecked | `steps` title, done |

- **Not synced:** My Day, list groups, list colour, categories, attachments, relative monthly/yearly repeats (kept as they are on each side).
- **Repeat and due date changes from Do-able:** Graph rejects any update to a task's `recurrence` (400, "Error converting value … to type 'Microsoft.OData.Edm.Date'") and moves a repeating task to its next occurrence instead of taking a new `dueDateTime`. So when Do-able changes a task's repeat (including turning it off), or the due date of a repeating task, sync creates a new copy in To Do (with steps, categories and unreadable formatted notes copied from the old one), checks the stored due date (retrying with a UTC date if To Do shifted it, else taking To Do's date), and only then deletes the old copy. The Do-able task keeps its id. To Do's created date, attachments and My Day flag on that task are lost.
- **Shopping quantities:** To Do has no quantity, so it travels at the end of the title in brackets, "Milk (16 oz)", and is read back out for shopping lists (and for any task that has a quantity). HA todo entities show it the same way. In shopping lists, items added or renamed in To Do, in HA or by voice are read with the app's quick entry rules, so "Eggs 3" added in To Do becomes Eggs with quantity 3. To Do keeps the title as typed until the item's name or quantity changes in Do-able. The rules live in `quantity.py` and `ShoppingEntry.kt`, both tested with `tests/shopping_entry_cases.json`.
- **Per-task failures:** a 4xx from Graph on one task (other than 401, 403, 429) skips that task; the rest of the list syncs, the delta is read again next round when the change came from To Do, and the status shows "N tasks couldn't sync with To Do in list X". Sign-in, throttling and server errors still stop the round; a round stopped halfway still saves the pairings of tasks it already created in To Do, so the next round never takes them for new tasks from To Do (before 0.53.0 a task deleted in Do-able meanwhile came back as a copy). The same goes for tasks it replaced there and tasks whose steps failed (0.57.0). When To Do made a task but its answer was lost, nothing can be saved: an open unpaired To Do task with the title of an unpaired task that was completed or deleted here is then taken as that task, and completed or deleted in To Do too, but only if To Do last changed it before that (within a minute), and for a delete only if it is also no older than the task here. Creating is never retried after a 504, which would make two. A task's pairing is marked synced up to the round's own change of it only if nobody else changed it after the round read it; otherwise that edit goes to To Do next round (before 0.53.0 it was skipped).

## Roadmap

| Phase | Target | Contents |
| --- | --- | --- |
| 1: Replace daily use | Dec 2026 to Mar 2027 | Integration storage, sync and API; lists, tasks, steps, notes; due dates, reminders, repeat; My Day, Important, Planned; sharing with household members; offline outbox, search, sort; two-way Microsoft To Do sync |
| Gate: switch-over | ~Apr 2027 | All lists synced, 2 weeks of daily use without To Do; unlink Microsoft |
| 2: Match To Do | Apr to Jun 2027 | List groups, categories; assign tasks, Assigned to me; shared-activity notifications; My Day suggestions; home screen widget; sidebar panel in HA; settings, colours, local lists |
| Gate: 30 Jun 2027 | | To Do apps retire; parity reached |
| 3: Extras | From Jul 2027 | File attachments; promote a step to a task; duplicate a list; print or share a list; photo backgrounds; linked HA lists |

## Open questions

- Is 25 MB per attachment right for the HA disk?

## Risks

| Risk | Impact | Mitigation |
| --- | --- | --- |
| An HA update breaks the integration | Sync stops until fixed | Small API surface; hassfest + tests against HA beta monthly |
| Android 14+ denies exact alarms by default | Reminders arrive late | Ask for permission; fall back to inexact alarms |
| Battery saving closes the live connection | Shared changes appear only when the app opens | Background catch-up every 15 minutes; Companion notifications |
| Backup taken mid-write | Damaged database in the backup | WAL mode plus HA's pre-backup hook to checkpoint |
| Graph API access ends before switch-over | Lists stop syncing | Sync built in phase 1; Do-able already holds everything |
| Scope grows past spare time | Not ready by June 2027 | Ship phase 1 first |
