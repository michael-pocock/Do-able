"""Microsoft To Do sync against an in-memory stand-in for Graph."""

from __future__ import annotations

import asyncio
import itertools
import re
from datetime import UTC, date, datetime, timedelta
from typing import Any
from zoneinfo import ZoneInfo

import aiohttp
import pytest
from pytest_homeassistant_custom_component.common import MockConfigEntry

from homeassistant.core import HomeAssistant

from custom_components.doable import msgraph, mssync
from custom_components.doable.const import CONF_MS_CLIENT_ID, DOMAIN, MS_SYNC
from custom_components.doable.db import Database
from custom_components.doable.msgraph import KEEP, GraphError

from .conftest import new_id
from .test_websocket import make_client  # noqa: F401  (fixture)

APP_ID = "11111111-2222-3333-4444-555555555555"


class FakeGraph:
    """Enough of /me/todo for sync: lists, tasks with a delta per list, checklist items."""

    def __init__(self) -> None:
        self.ids = itertools.count(1)
        self.clock = itertools.count(1)
        self.lists: dict[str, dict[str, Any]] = {}
        self.tasks: dict[str, dict[str, dict[str, Any]]] = {}
        self.versions: dict[str, int] = {}
        self.removed: dict[str, list[tuple[int, str]]] = {}
        self.writes: list[tuple[str, str]] = []
        self.reject_titles: set[str] = set()  # PATCHes to tasks with these titles fail with 400
        self.gate: asyncio.Event | None = None  # when set, reads wait for it (a round in progress)
        self.shift_repeat_due = False  # like Graph, move a new repeating task's local-time due a day on
        self.repeat_on_complete = False  # like To Do, completing a weekly task makes its next occurrence
        self.fail_titles: set[str] = set()  # creating tasks with these titles fails with 502
        self.lost_titles: set[str] = set()  # creating tasks with these titles works, but the answer is a 502
        self.fail_steps = False  # creating checklist items fails with 502

    def add_list(self, name: str, wellknown: str = "none", owner: bool = True) -> str:
        lid = f"L{next(self.ids)}"
        self.lists[lid] = {"id": lid, "displayName": name, "wellknownListName": wellknown, "isOwner": owner}
        self.tasks[lid] = {}
        self.removed[lid] = []
        return lid

    def add_task(self, lid: str, title: str, **fields: Any) -> str:
        tid = f"T{next(self.ids)}"
        task = {"id": tid, "title": title, "status": "notStarted", "importance": "normal",
                "body": {"content": "", "contentType": "text"}, "isReminderOn": False,
                "createdDateTime": f"2026-12-0{len(self.tasks[lid]) + 1}T10:00:00Z", "checklistItems": []}
        task.update(fields)
        self.tasks[lid][tid] = task
        self.versions[tid] = next(self.clock)
        return tid

    def next_occurrence(self, lid: str, tid: str) -> str:
        """What To Do does when a weekly task is completed: a new open task a week on."""
        task = self.tasks[lid][tid]
        due = date.fromisoformat(task["dueDateTime"]["dateTime"][:10]) + timedelta(days=7)
        return self.add_task(
            lid, task["title"], recurrence=task["recurrence"], createdDateTime=datetime.now(UTC).isoformat(),
            dueDateTime={**task["dueDateTime"], "dateTime": f"{due.isoformat()}T00:00:00"},
            checklistItems=[{**i, "id": f"C{next(self.ids)}", "isChecked": False} for i in task["checklistItems"]],
        )

    def touch(self, tid: str) -> None:
        self.versions[tid] = next(self.clock)

    def find(self, title: str) -> tuple[str, dict[str, Any]]:
        for lid, tasks in self.tasks.items():
            for task in tasks.values():
                if task["title"] == title:
                    return lid, task
        raise KeyError(title)

    def titles(self, lid: str) -> list[str]:
        return sorted(t["title"] for t in self.tasks[lid].values())

    def delete_task(self, lid: str, tid: str) -> None:
        del self.tasks[lid][tid]
        self.removed[lid].append((next(self.clock), tid))

    async def get_all(self, url: str) -> tuple[list[dict[str, Any]], str | None]:
        if self.gate is not None:
            await self.gate.wait()
        if url == "/me/todo/lists":
            return [dict(v) for v in self.lists.values()], None
        m = re.match(r"(?:delta:(\w+):(\d+))|/me/todo/lists/(\w+)/tasks/delta", url)
        if m:
            lid = m.group(1) or m.group(3)
            since = int(m.group(2) or 0)
            now = next(self.clock)
            out = [
                {k: v for k, v in t.items() if k != "checklistItems" or "$expand" in url}
                for tid, t in self.tasks[lid].items() if self.versions[tid] > since
            ]
            if since:
                out += [{"id": tid, "@removed": {"reason": "deleted"}} for at, tid in self.removed[lid] if at > since]
            return out, f"delta:{lid}:{now}"
        m = re.match(r"/me/todo/lists/(\w+)/tasks/(\w+)/checklistItems$", url)
        if m:
            return [dict(i) for i in self.tasks[m.group(1)][m.group(2)]["checklistItems"]], None
        raise AssertionError(url)

    def _post_task(self, lid: str, body: dict[str, Any]) -> dict[str, Any]:
        if body.get("title") in self.fail_titles:
            raise GraphError(502, "UnknownError")
        due = body.get("dueDateTime")
        if self.shift_repeat_due and body.get("recurrence") and due and due["timeZone"] != "UTC":
            day = date.fromisoformat(due["dateTime"][:10]) + timedelta(days=1)
            body["dueDateTime"] = {**due, "dateTime": f"{day.isoformat()}T00:00:00"}
        now = datetime.now(UTC).isoformat()
        tid = self.add_task(lid, body.pop("title"), **body, createdDateTime=now, lastModifiedDateTime=now)
        if self.tasks[lid][tid]["title"] in self.lost_titles:
            raise GraphError(502, "UnknownError")
        return self.tasks[lid][tid]

    async def request(self, method: str, url: str, body: dict[str, Any] | None = None) -> dict[str, Any]:
        self.writes.append((method, url))
        body = dict(body or {})
        if method == "POST" and url == "/me/todo/lists":
            return self.lists[self.add_list(body["displayName"])]
        m = re.match(r"/me/todo/lists/(\w+)$", url)
        if m and method == "PATCH":
            self.lists[m.group(1)].update(body)
            return self.lists[m.group(1)]
        m = re.match(r"/me/todo/lists/(\w+)/tasks$", url)
        if m and method == "POST":
            return self._post_task(m.group(1), body)
        m = re.match(r"/me/todo/lists/(\w+)/tasks/(\w+)$", url)
        if m:
            lid, tid = m.groups()
            if tid not in self.tasks[lid]:
                raise GraphError(404, "notFound")
            if method == "DELETE":
                self.delete_task(lid, tid)
                return {}
            if method == "GET":
                return dict(self.tasks[lid][tid])
            task = self.tasks[lid][tid]
            if task["title"] in self.reject_titles:
                raise GraphError(400, "invalidRequest", "rejected")
            if "recurrence" in body:
                # Graph can't update a repeat (Error converting value to type 'Microsoft.OData.Edm.Date').
                raise GraphError(400, "invalidRequest", "Invalid JSON, Error converting value")
            if "dueDateTime" in body and task.get("recurrence"):
                body = {k: v for k, v in body.items() if k != "dueDateTime"}  # Graph moves it on instead
            was_open = task["status"] != "completed"
            self.tasks[lid][tid].update(body)
            self.touch(tid)
            if self.repeat_on_complete and was_open and task["status"] == "completed" and task.get("recurrence"):
                self.next_occurrence(lid, tid)
            return self.tasks[lid][tid]
        m = re.match(r"/me/todo/lists/(\w+)/tasks/(\w+)/checklistItems(?:/(\w+))?$", url)
        if m:
            lid, tid, cid = m.groups()
            items = self.tasks[lid][tid]["checklistItems"]
            self.touch(tid)
            if method == "POST" and self.fail_steps:
                raise GraphError(502, "UnknownError")
            if method == "POST":
                item = {"id": f"C{next(self.ids)}", "displayName": body["displayName"], "isChecked": body.get("isChecked", False)}
                items.append(item)
                return item
            item = next(i for i in items if i["id"] == cid)
            if method == "DELETE":
                items.remove(item)
                return {}
            item.update(body)
            return item
        raise AssertionError((method, url))


@pytest.fixture
async def graph(hass: HomeAssistant, monkeypatch):
    fake = FakeGraph()

    async def refresh(session, tenant, client_id, token):
        return {"access_token": "at", "refresh_token": token}

    monkeypatch.setattr(msgraph, "refresh", refresh)
    monkeypatch.setattr(mssync, "GraphClient", lambda *args: fake)
    await hass.config.async_set_time_zone("Europe/Berlin")
    entry = MockConfigEntry(domain=DOMAIN, title="Do-able", options={CONF_MS_CLIENT_ID: APP_ID})
    entry.add_to_hass(hass)
    assert await hass.config_entries.async_setup(entry.entry_id)
    await hass.async_block_till_done()
    yield fake
    assert await hass.config_entries.async_unload(entry.entry_id)


def op(kind: str, entity: str, obj_id: str, values: dict[str, Any] | None = None) -> dict[str, Any]:
    return {"op": kind, "entity": entity, "id": obj_id, "values": values or {}}


async def write(hass, user_id: str, *ops: dict[str, Any]) -> list[dict[str, Any]]:
    result = await hass.data[DOMAIN].async_write(Database.mutate, user_id, new_id(), list(ops))
    assert all(r["status"] == "applied" for r in result["results"]), result
    return result["results"]


async def local_tasks(hass, user_id: str, list_id: str) -> dict[str, dict[str, Any]]:
    tasks = await hass.data[DOMAIN].async_run(Database.list_tasks, list_id)
    return {t["title"]: t for t in tasks}


async def lists_by_name(hass, user_id: str) -> dict[str, str]:
    snap = await hass.data[DOMAIN].async_write(Database.bootstrap, user_id)
    return {lst["name"]: lst["id"] for lst in snap["lists"] if not lst["deleted"]}


async def link(hass, user_id: str) -> None:
    await hass.data[DOMAIN].async_run(Database.ms_link, user_id, "rt", "anna@example.com")


async def round_(hass, user_id: str) -> None:
    result = await hass.data[MS_SYNC].async_sync_user(user_id)
    assert result == {"status": "ok"}, result


async def test_first_round_pairs_and_copies_both_ways(hass, graph):
    user = (await hass.auth.async_create_user("Anna")).id
    remote_inbox = graph.add_list("Tasks", wellknown="defaultList")
    graph.add_task(remote_inbox, "Milk", checklistItems=[{"id": "C1", "displayName": "Oat", "isChecked": True}])
    shopping = graph.add_list("Shopping")
    graph.add_task(shopping, "Eggs", importance="high", dueDateTime={"dateTime": "2026-12-09T00:00:00.0000000", "timeZone": "Europe/Berlin"})
    graph.add_list("Someone else's", owner=False)
    graph.add_list("Flagged email", wellknown="flaggedEmails")

    inbox = await hass.data[DOMAIN].async_write(Database.ensure_inbox, user)
    groceries, shop_local = new_id(), new_id()
    await write(hass, user, op("create", "list", groceries, {"name": "Groceries"}),
                op("create", "list", shop_local, {"name": "shopping"}))
    bread, eggs = new_id(), new_id()
    await write(hass, user, op("create", "task", bread, {"list_id": groceries, "title": "Bread"}),
                op("create", "task", eggs, {"list_id": shop_local, "title": "Eggs"}),
                op("create", "step", new_id(), {"task_id": bread, "title": "Wholemeal"}))

    await link(hass, user)
    # A list only in Do-able goes to To Do once switched on; "shopping" pairs by name anyway.
    await hass.data[DOMAIN].async_run(Database.ms_set_choices, user, [("local", groceries, True)])
    await round_(hass, user)

    names = await lists_by_name(hass, user)
    assert set(names) == {"Tasks", "Groceries", "shopping"}  # nothing from lists shared with Anna
    milk = (await local_tasks(hass, user, inbox))["Milk"]
    steps = await hass.data[DOMAIN].async_run(Database._rows_in, "steps", "task_id", [milk["id"]], True)
    assert [(s["title"], s["done"]) for s in steps] == [("Oat", True)]
    shop_tasks = await local_tasks(hass, user, shop_local)
    assert list(shop_tasks) == ["Eggs"]  # paired by title, not copied twice
    assert shop_tasks["Eggs"]["important"] and shop_tasks["Eggs"]["due"] == "2026-12-09"

    remote_groceries = next(lid for lid, lst in graph.lists.items() if lst["displayName"] == "Groceries")
    assert graph.titles(remote_groceries) == ["Bread"]
    assert graph.find("Bread")[1]["checklistItems"][0]["displayName"] == "Wholemeal"
    assert graph.titles(shopping) == ["Eggs"]


async def test_rounds_settle_and_changes_flow(hass, graph):
    user = (await hass.auth.async_create_user("Anna")).id
    remote_inbox = graph.add_list("Tasks", wellknown="defaultList")
    milk_r = graph.add_task(remote_inbox, "Milk")
    graph.add_task(remote_inbox, "Bin day", dueDateTime={"dateTime": "2026-12-08T00:00:00", "timeZone": "Europe/Berlin"},
                   recurrence={"pattern": {"type": "weekly", "interval": 1, "daysOfWeek": ["tuesday"]},
                               "range": {"type": "noEnd", "startDate": "2026-12-08"}})
    inbox = await hass.data[DOMAIN].async_write(Database.ensure_inbox, user)
    await link(hass, user)
    await round_(hass, user)
    bin_day = (await local_tasks(hass, user, inbox))["Bin day"]
    assert bin_day["recurrence"] == "FREQ=WEEKLY;BYDAY=TU"

    # A round with nothing new writes nothing on either side.
    store = hass.data[DOMAIN]
    rev = await store.async_run(Database.current_rev)
    graph.writes.clear()
    await round_(hass, user)
    await round_(hass, user)
    assert await store.async_run(Database.current_rev) == rev
    assert graph.writes == []

    # Do-able renames Milk; Microsoft completes it: both arrive.
    milk = (await local_tasks(hass, user, inbox))["Milk"]
    await write(hass, user, {**op("update", "task", milk["id"], {"title": "Oat milk"}), "base": {"title": "Milk"}})
    graph.tasks[remote_inbox][milk_r].update(status="completed", completedDateTime={"dateTime": "2026-12-07T09:00:00", "timeZone": "UTC"})
    graph.touch(milk_r)
    await round_(hass, user)
    milk = (await local_tasks(hass, user, inbox))["Oat milk"]
    assert milk["completed_at"] is not None
    assert graph.tasks[remote_inbox][milk_r]["title"] == "Oat milk"

    # Both change the title: Do-able wins.
    await write(hass, user, {**op("update", "task", milk["id"], {"title": "Milk (ours)"}), "base": {"title": "Oat milk"}})
    graph.tasks[remote_inbox][milk_r]["title"] = "Milk (theirs)"
    graph.touch(milk_r)
    await round_(hass, user)
    assert graph.tasks[remote_inbox][milk_r]["title"] == "Milk (ours)"
    assert "Milk (ours)" in await local_tasks(hass, user, inbox)

    # Deleted in Microsoft: deleted here. Deleted here: deleted in Microsoft.
    graph.delete_task(remote_inbox, milk_r)
    bin_day = (await local_tasks(hass, user, inbox))["Bin day"]
    await write(hass, user, op("delete", "task", bin_day["id"]))
    await round_(hass, user)
    assert await local_tasks(hass, user, inbox) == {}
    assert graph.titles(remote_inbox) == []

    # And it settles again.
    rev = await store.async_run(Database.current_rev)
    graph.writes.clear()
    await round_(hass, user)
    assert await store.async_run(Database.current_rev) == rev
    assert graph.writes == []


async def test_steps_and_reminders(hass, graph):
    user = (await hass.auth.async_create_user("Anna")).id
    graph.add_list("Tasks", wellknown="defaultList")
    inbox = await hass.data[DOMAIN].async_write(Database.ensure_inbox, user)
    task_id, step_id = new_id(), new_id()
    await write(hass, user, op("create", "task", task_id, {"list_id": inbox, "title": "Pack"}),
                op("create", "step", step_id, {"task_id": task_id, "title": "Passport"}),
                op("create", "reminder", task_id, {"remind_at": "2026-12-08T09:00:00+01:00"}))
    await link(hass, user)
    await round_(hass, user)
    _, remote = graph.find("Pack")
    assert remote["isReminderOn"] and remote["reminderDateTime"]["dateTime"].startswith("2026-12-08T09:00")
    (item,) = remote["checklistItems"]

    # Ticked in Microsoft, a step added there, our step renamed: all three settle.
    item["isChecked"] = True
    remote["checklistItems"].append({"id": "C99", "displayName": "Tickets", "isChecked": False})
    graph.touch(remote["id"])
    await write(hass, user, {**op("update", "step", step_id, {"title": "Passports"}), "base": {"title": "Passport"}})
    await round_(hass, user)
    steps = await hass.data[DOMAIN].async_run(Database._rows_in, "steps", "task_id", [task_id], True)
    assert sorted((s["title"], s["done"]) for s in steps) == [("Passports", True), ("Tickets", False)]
    assert sorted(i["displayName"] for i in remote["checklistItems"]) == ["Passports", "Tickets"]

    # Reminder turned off in Microsoft.
    remote["isReminderOn"] = False
    graph.touch(remote["id"])
    await round_(hass, user)
    rows = await hass.data[DOMAIN].async_run(Database._user_rows, "reminders", user, True)
    assert rows == []


async def test_list_rename_and_delete_unpair(hass, graph):
    user = (await hass.auth.async_create_user("Anna")).id
    graph.add_list("Tasks", wellknown="defaultList")
    films = graph.add_list("Films")
    await link(hass, user)
    await round_(hass, user)
    names = await lists_by_name(hass, user)
    graph.lists[films]["displayName"] = "Movies"
    await round_(hass, user)
    assert "Movies" in await lists_by_name(hass, user)
    # Deleted in Microsoft: kept here, no longer paired.
    del graph.lists[films]
    await round_(hass, user)
    assert "Movies" in await lists_by_name(hass, user)
    pairs = await hass.data[DOMAIN].async_run(Database.ms_list_maps, user)
    assert names["Films"] not in {p["list_id"] for p in pairs}


async def test_ms_commands_are_per_person(hass, graph, make_client):  # noqa: F811
    anna = await make_client("Anna")
    eve = await make_client("Eve")
    await link(hass, anna.user.id)
    assert (await anna.ok("doable/ms/status"))["linked"] is True
    assert (await eve.ok("doable/ms/status")) == {"configured": True, "linked": False}
    # Eve unlinking removes only her own (absent) link.
    await eve.ok("doable/ms/unlink")
    assert (await anna.ok("doable/ms/status"))["linked"] is True
    assert (await eve.ok("doable/ms/sync")) == {"status": "not_linked"}
    graph.add_list("Tasks", wellknown="defaultList")
    assert (await anna.ok("doable/ms/sync")) == {"status": "started"}
    await hass.async_block_till_done(wait_background_tasks=True)
    status = await anna.ok("doable/ms/status")
    assert status["last_sync"] and status["last_error"] is None and "syncing" not in status
    await anna.ok("doable/ms/unlink")
    assert (await anna.ok("doable/ms/status"))["linked"] is False


async def test_not_configured(hass, make_client):  # noqa: F811
    entry = MockConfigEntry(domain=DOMAIN, title="Do-able")
    entry.add_to_hass(hass)
    assert await hass.config_entries.async_setup(entry.entry_id)
    anna = await make_client("Anna")
    assert (await anna.ok("doable/ms/status"))["configured"] is False
    msg = await anna.call("doable/ms/link")
    assert msg["error"]["code"] == "not_configured"


def test_repeat_patterns_round_trip():
    tz = ZoneInfo("Europe/Berlin")
    for rule, due in [
        ("FREQ=DAILY", "2026-12-08"),
        ("FREQ=WEEKLY;INTERVAL=2;BYDAY=MO,FR", "2026-12-07"),
        ("FREQ=MONTHLY", "2026-12-15"),
        ("FREQ=YEARLY", "2026-12-24"),
    ]:
        pattern = msgraph.pattern_from_rrule(rule, due)
        assert msgraph.rrule_from_pattern(pattern) == rule
    assert msgraph.pattern_from_rrule("FREQ=MONTHLY;BYDAY=1MO", "2026-12-07") is KEEP
    assert msgraph.pattern_from_rrule("FREQ=DAILY", None) is KEEP
    assert msgraph.rrule_from_pattern({"pattern": {"type": "relativeMonthly"}}) is KEEP
    assert msgraph.norm_rule("RRULE:freq=weekly;byday=mo;interval=1") == "FREQ=WEEKLY;BYDAY=MO"
    fields = msgraph.task_from_remote(
        {"title": " Tea ", "dueDateTime": {"dateTime": "2026-12-08T23:00:00.0000000", "timeZone": "UTC"},
         "status": "completed", "importance": "high", "body": {"content": "a\r\nb", "contentType": "text"}},
        tz,
    )
    assert fields["title"] == "Tea" and fields["due"] == "2026-12-09" and fields["done"] and fields["notes"] == "a\nb"


def test_merge_rules():
    fields = ("title", "done")
    base = {"title": "a", "done": False}
    assert msgraph.merge(fields, base, {"title": "b", "done": False}, base) == ({"title": "b", "done": False}, {}, {"title": "b"})
    assert msgraph.merge(fields, base, base, {"title": "c", "done": True}) == ({"title": "c", "done": True}, {"title": "c", "done": True}, {})
    merged, to_local, to_remote = msgraph.merge(fields, base, {"title": "b", "done": False}, {"title": "c", "done": True})
    assert merged == {"title": "b", "done": True}
    merged, _, to_remote = msgraph.merge(("notes",), {"notes": "x"}, {"notes": "x"}, {"notes": KEEP})
    assert to_remote == {}
    assert mssync.position_after(None) == "V" and mssync.position_after("V") > "V"


async def test_link_with_device_code(hass, aioclient_mock, make_client):  # noqa: F811
    entry = MockConfigEntry(domain=DOMAIN, title="Do-able", options={CONF_MS_CLIENT_ID: APP_ID})
    entry.add_to_hass(hass)
    assert await hass.config_entries.async_setup(entry.entry_id)
    login = "https://login.microsoftonline.com/consumers/oauth2/v2.0"
    aioclient_mock.post(f"{login}/devicecode", json={
        "device_code": "dc", "user_code": "ABCD-1234", "verification_uri": "https://microsoft.com/devicelogin",
        "expires_in": 900, "interval": 0,
    })
    claims = "eyJwcmVmZXJyZWRfdXNlcm5hbWUiOiJhbm5hQGV4YW1wbGUuY29tIn0"  # {"preferred_username":"anna@example.com"}
    aioclient_mock.post(f"{login}/token", json={"access_token": "at", "refresh_token": "rt", "id_token": f"x.{claims}.y"})
    anna = await make_client("Anna")
    sync = hass.data[MS_SYNC]
    sync.async_sync_user = _no_round  # the round itself is tested above
    code = await anna.ok("doable/ms/link")
    assert code["user_code"] == "ABCD-1234"
    await hass.async_block_till_done(wait_background_tasks=True)
    status = await anna.ok("doable/ms/status")
    assert status["linked"] and status["account"] == "anna@example.com" and "pending" not in status
    account = await hass.data[DOMAIN].async_run(Database.ms_account, anna.user.id)
    assert account["refresh_token"] == "rt"
    assert await hass.config_entries.async_unload(entry.entry_id)


async def _no_round(user_id):
    return {"status": "ok"}


async def test_failed_save_never_deletes_in_microsoft(hass, graph, monkeypatch):
    """A task from To Do that Do-able refuses is not paired, so it is never taken as deleted here."""
    from custom_components.doable import db as dbmod

    user = (await hass.auth.async_create_user("Anna")).id
    remote_inbox = graph.add_list("Tasks", wellknown="defaultList")
    walmart = graph.add_list("Walmart")
    graph.add_task(walmart, "Bad apple")
    graph.add_task(walmart, "Bread")
    await hass.data[DOMAIN].async_write(Database.ensure_inbox, user)
    real_apply = dbmod.Database._apply

    def refuse(self, user_id, op):
        if op.get("entity") == "task" and (op.get("values") or {}).get("title") == "Bad apple":
            raise dbmod.OpError("invalid", "refused for the test")
        return real_apply(self, user_id, op)

    monkeypatch.setattr(dbmod.Database, "_apply", refuse)
    await link(hass, user)
    for _ in range(3):
        result = await hass.data[MS_SYNC].async_sync_user(user)
        assert result["status"] == "error" and "not saved" in result["error"]
    assert graph.titles(walmart) == ["Bad apple", "Bread"]
    assert ("DELETE", ) not in [(m,) for m, _ in graph.writes]

    # Once Do-able accepts it, the next round brings it over, still without deleting anything.
    monkeypatch.setattr(dbmod.Database, "_apply", real_apply)
    await round_(hass, user)
    local = await local_tasks(hass, user, (await lists_by_name(hass, user))["Walmart"])
    assert sorted(local) == ["Bad apple", "Bread"]
    assert graph.titles(walmart) == ["Bad apple", "Bread"]
    assert remote_inbox in graph.lists


async def test_pairing_without_local_task_does_not_delete(hass, graph):
    user = (await hass.auth.async_create_user("Anna")).id
    graph.add_list("Tasks", wellknown="defaultList")
    walmart = graph.add_list("Walmart")
    graph.add_task(walmart, "Milk")
    await hass.data[DOMAIN].async_write(Database.ensure_inbox, user)
    await link(hass, user)
    await round_(hass, user)
    list_id = (await lists_by_name(hass, user))["Walmart"]
    milk = (await local_tasks(hass, user, list_id))["Milk"]

    # A pairing that points at a task that isn't there (the old failure mode).
    store = hass.data[DOMAIN]
    eggs = graph.add_task(walmart, "Eggs")
    graph.versions[eggs] = 1  # older than the stored delta link: read in an earlier round
    await store.async_run(Database.ms_save_pairs, user, [
        {"task_id": "00000000-0000-4000-8000-000000000000", "list_id": list_id, "remote_id": eggs,
         "synced_rev": 0, "snapshot": {}},
    ], [], [], [])
    await round_(hass, user)
    await round_(hass, user)
    assert graph.titles(walmart) == ["Eggs", "Milk"]
    assert sorted(await local_tasks(hass, user, list_id)) == ["Eggs", "Milk"]
    assert milk["id"] == (await local_tasks(hass, user, list_id))["Milk"]["id"]


async def test_mass_delete_is_held_back(hass, graph):
    user = (await hass.auth.async_create_user("Anna")).id
    graph.add_list("Tasks", wellknown="defaultList")
    walmart = graph.add_list("Walmart")
    for n in range(mssync.MAX_REMOTE_DELETES + 1):
        graph.add_task(walmart, f"Item {n}")
    await hass.data[DOMAIN].async_write(Database.ensure_inbox, user)
    await link(hass, user)
    await round_(hass, user)
    list_id = (await lists_by_name(hass, user))["Walmart"]
    local = await local_tasks(hass, user, list_id)
    await write(hass, user, *[op("delete", "task", t["id"]) for t in local.values()])

    result = await hass.data[MS_SYNC].async_sync_user(user)
    assert result["status"] == "error" and "held back" in result["error"]
    assert len(graph.tasks[walmart]) == mssync.MAX_REMOTE_DELETES + 1

    # A handful of deletes still goes through.
    graph2 = graph.add_list("Aldi")
    for n in range(3):
        graph.add_task(graph2, f"Thing {n}")
    await hass.data[MS_SYNC].async_sync_user(user)
    aldi = await local_tasks(hass, user, (await lists_by_name(hass, user))["Aldi"])
    await write(hass, user, *[op("delete", "task", t["id"]) for t in aldi.values()])
    await hass.data[MS_SYNC].async_sync_user(user)
    assert graph.tasks[graph2] == {}


async def lists_full(hass, user_id: str) -> dict[str, dict[str, Any]]:
    snap = await hass.data[DOMAIN].async_write(Database.bootstrap, user_id)
    return {lst["name"]: lst for lst in snap["lists"] if not lst["deleted"]}


def test_split_list_name():
    split = msgraph.split_list_name
    assert split("🛒Aldi") == ("🛒", "Aldi")
    assert split("🐴 Amish store") == ("🐴", "Amish store")
    assert split("✔️To Do") == ("✔️", "To Do")
    assert split("👨‍👩‍👧 Family") == ("👨‍👩‍👧", "Family")
    assert split("👍🏽 Done") == ("👍🏽", "Done")
    assert split("🇺🇸 Trip") == ("🇺🇸", "Trip")
    assert split("Groceries") == (None, "Groceries")
    assert split("1st list") == (None, "1st list")
    assert split("🎉") == (None, "🎉")
    assert msgraph.norm_list_name("🛒 Aldi") == "🛒Aldi"


async def test_list_icons_follow_to_do(hass, graph):
    user = (await hass.auth.async_create_user("Anna")).id
    graph.add_list("Tasks", wellknown="defaultList")
    aldi = graph.add_list("🛒Aldi")
    amish = graph.add_list("🐴 Amish store")
    await link(hass, user)
    await round_(hass, user)
    lists = await lists_full(hass, user)
    assert (lists["Aldi"]["icon"], lists["Amish store"]["icon"]) == ("🛒", "🐴")
    graph.writes.clear()
    await round_(hass, user)
    assert graph.writes == []  # "🐴 Amish store" and 🐴 + "Amish store" are the same name

    # Renamed in Do-able: icon and name go to To Do together.
    await write(hass, user, {**op("update", "list", lists["Aldi"]["id"], {"name": "Aldi Süd", "icon": "🥕"}),
                             "base": {"name": "Aldi"}})
    await round_(hass, user)
    assert graph.lists[aldi]["displayName"] == "🥕Aldi Süd"

    # Icon changed in To Do.
    graph.lists[amish]["displayName"] = "🐎 Amish store"
    await round_(hass, user)
    assert (await lists_full(hass, user))["Amish store"]["icon"] == "🐎"

    # A new list in Do-able goes to To Do with its icon.
    pets = new_id()
    await write(hass, user, op("create", "list", pets, {"name": "Pets", "icon": "🐶"}))
    await round_(hass, user)
    assert not any(lst["displayName"] == "🐶Pets" for lst in graph.lists.values())  # native until switched on
    await hass.data[DOMAIN].async_run(Database.ms_set_choices, user, [("local", pets, True)])
    await round_(hass, user)
    assert any(lst["displayName"] == "🐶Pets" for lst in graph.lists.values())


async def test_lists_from_before_icons_are_fixed(hass, graph):
    """Lists that kept the emoji in their name, and lists renamed since, get their icon back."""
    user = (await hass.auth.async_create_user("Anna")).id
    graph.add_list("Tasks", wellknown="defaultList")
    aldi = graph.add_list("🛒Aldi")
    walmart = graph.add_list("🏪Walmart")
    await link(hass, user)
    await round_(hass, user)
    store = hass.data[DOMAIN]
    lists = await lists_full(hass, user)
    # What the old version left: emoji in the name, or (after a rename) the emoji gone in To Do.
    await write(hass, user, {**op("update", "list", lists["Aldi"]["id"], {"name": "🛒Aldi", "icon": None}),
                             "base": {"name": "Aldi"}})
    await store.async_run(Database.ms_save_list_map, user, lists["Aldi"]["id"], aldi, "🛒Aldi", None)
    graph.lists[walmart]["displayName"] = "Walmart"
    await store.async_run(Database.ms_save_list_map, user, lists["Walmart"]["id"], walmart, "Walmart", None)
    # Renamed here, then the old sync pulled To Do's name with the emoji back in: the icon shows twice.
    wegmans = graph.add_list("🧁 Wegmans")
    wegmans_id = new_id()
    await write(hass, user, op("create", "list", wegmans_id, {"name": "🧁 Wegmans", "icon": "🧁"}))
    await store.async_run(Database.ms_save_list_map, user, wegmans_id, wegmans, "🧁 Wegmans", None)

    await round_(hass, user)
    lists = await lists_full(hass, user)
    assert lists["Aldi"]["icon"] == "🛒" and lists["Walmart"]["icon"] == "🏪"
    assert graph.lists[aldi]["displayName"] == "🛒Aldi"
    assert graph.lists[walmart]["displayName"] == "🏪Walmart"
    wegmans_list = next(lst for lst in (await lists_full(hass, user)).values() if lst["id"] == wegmans_id)
    assert (wegmans_list["icon"], wegmans_list["name"]) == ("🧁", "Wegmans")
    assert graph.lists[wegmans]["displayName"] == "🧁 Wegmans"  # unchanged: same name as To Do shows it


def test_positions_stay_short():
    from custom_components.doable.positions import position_after

    last = None
    for _ in range(2000):
        nxt = position_after(last)
        assert last is None or nxt > last
        assert not nxt.endswith("0")
        last = nxt
    assert len(last) <= 40  # 2000 appends
    # Keys the old scheme made long still get a short successor.
    assert position_after("zzzzzzzzzzzzzzzzzzzzzzzzzzzzzzzzzzzzzzzzzzzzzzzzzzzzzzzzzzzzzzzV") > "zzzzzzzzzzzzzzzzzzzzzzzzzzzzzzzzzzzzzzzzzzzzzzzzzzzzzzzzzzzzzzzV"
    assert position_after("VkrvxyzV") == "W"
    assert position_after("z") == "z1"


async def test_long_list_from_to_do_saves(hass, graph):
    user = (await hass.auth.async_create_user("Anna")).id
    graph.add_list("Tasks", wellknown="defaultList")
    walmart = graph.add_list("Walmart")
    for n in range(450):
        graph.add_task(walmart, f"Item {n}", status="completed" if n % 2 else "notStarted")
    await hass.data[DOMAIN].async_write(Database.ensure_inbox, user)
    await link(hass, user)
    await round_(hass, user)
    local = await local_tasks(hass, user, (await lists_by_name(hass, user))["Walmart"])
    assert len(local) == 450


async def test_unlink_stops_a_running_round(hass, graph, monkeypatch):
    import asyncio

    user = (await hass.auth.async_create_user("Anna")).id
    graph.add_list("Tasks", wellknown="defaultList")
    await link(hass, user)
    started = asyncio.Event()
    real = graph.get_all

    async def slow(url):
        started.set()
        await asyncio.sleep(3600)
        return await real(url)

    monkeypatch.setattr(graph, "get_all", slow)
    sync = hass.data[MS_SYNC]
    round_task = hass.async_create_task(sync.async_sync_user(user))
    await started.wait()
    await asyncio.wait_for(sync.async_unlink(user), 5)
    assert await round_task == {"status": "stopped"}
    assert await hass.data[DOMAIN].async_run(Database.ms_account, user) is None


async def test_task_listed_twice_in_delta_is_created_once(hass, graph, monkeypatch):
    user = (await hass.auth.async_create_user("Anna")).id
    graph.add_list("Tasks", wellknown="defaultList")
    aldi = graph.add_list("Aldi")
    graph.add_task(aldi, "Cottage cheese")
    graph.add_task(aldi, "Ground beef")
    real = graph.get_all

    async def twice(url):
        items, link = await real(url)
        return items + [dict(i) for i in items if i.get("title") == "Cottage cheese"], link

    monkeypatch.setattr(graph, "get_all", twice)
    await hass.data[DOMAIN].async_write(Database.ensure_inbox, user)
    await link(hass, user)
    await round_(hass, user)
    await round_(hass, user)
    list_id = (await lists_by_name(hass, user))["Aldi"]
    tasks = await hass.data[DOMAIN].async_run(Database.list_tasks, list_id)
    assert sorted(t["title"] for t in tasks) == ["Cottage cheese", "Ground beef"]
    assert graph.titles(aldi) == ["Cottage cheese", "Ground beef"]


async def test_copies_made_by_the_old_sync_are_removed(hass, graph):
    import sqlite3

    import custom_components.doable as integration

    user = (await hass.auth.async_create_user("Anna")).id
    graph.add_list("Tasks", wellknown="defaultList")
    aldi = graph.add_list("Aldi")
    graph.add_task(aldi, "Vegetable soup")
    graph.add_task(aldi, "Milk")
    await hass.data[DOMAIN].async_write(Database.ensure_inbox, user)
    await link(hass, user)
    await round_(hass, user)
    list_id = (await lists_by_name(hass, user))["Aldi"]
    soup = (await local_tasks(hass, user, list_id))["Vegetable soup"]

    # What the old sync left: an unpaired copy made at the same moment. And a "Milk" the
    # person added an hour later, which is theirs and goes to To Do.
    copy_id, milk_id = new_id(), new_id()
    await write(hass, user, op("create", "task", copy_id, {"list_id": list_id, "title": "Vegetable soup"}),
                op("create", "task", milk_id, {"list_id": list_id, "title": "Milk"}))
    conn = sqlite3.connect(integration.DB_FILENAME)
    conn.execute("UPDATE tasks SET created_at = ? WHERE id = ?", (soup["created_at"], copy_id))
    conn.execute("UPDATE tasks SET created_at = '2030-01-01T00:00:00+00:00' WHERE id = ?", (milk_id,))
    conn.commit()
    conn.close()

    await round_(hass, user)
    tasks = await hass.data[DOMAIN].async_run(Database.list_tasks, list_id)
    assert sorted(t["title"] for t in tasks) == ["Milk", "Milk", "Vegetable soup"]
    assert copy_id not in {t["id"] for t in tasks}
    assert graph.titles(aldi) == ["Milk", "Milk", "Vegetable soup"]


async def test_pause_and_resume(hass, graph, make_client):  # noqa: F811
    import asyncio

    anna = await make_client("Anna")
    eve = await make_client("Eve")
    remote_inbox = graph.add_list("Tasks", wellknown="defaultList")
    graph.add_task(remote_inbox, "Milk")
    await link(hass, anna.user.id)
    await round_(hass, anna.user.id)

    # Eve can't pause anyone: she has no link of her own, and the command acts on the caller only.
    msg = await eve.call("doable/ms/pause", paused=True)
    assert msg["error"]["code"] == "not_linked"
    assert not (await anna.ok("doable/ms/status"))["paused"]

    # Pausing stops a running round and keeps the link and pairings.
    started = asyncio.Event()
    real = graph.get_all

    async def slow(url):
        started.set()
        await asyncio.sleep(3600)
        return await real(url)

    graph.get_all = slow
    round_task = hass.async_create_task(hass.data[MS_SYNC].async_sync_user(anna.user.id))
    await started.wait()
    assert (await anna.ok("doable/ms/pause", paused=True)) == {"paused": True}
    assert await asyncio.wait_for(round_task, 5) == {"status": "stopped"}
    graph.get_all = real
    status = await anna.ok("doable/ms/status")
    assert status["linked"] and status["paused"]
    assert len(await hass.data[DOMAIN].async_run(Database.ms_list_maps, anna.user.id)) == 1

    # Paused: no rounds, and Sync now says so.
    graph.add_task(remote_inbox, "Bread")
    await hass.data[MS_SYNC].async_sync_all()
    inbox = await hass.data[DOMAIN].async_write(Database.ensure_inbox, anna.user.id)
    assert "Bread" not in await local_tasks(hass, anna.user.id, inbox)
    assert (await anna.ok("doable/ms/sync")) == {"status": "paused"}

    # Resuming syncs at once.
    assert (await anna.ok("doable/ms/pause", paused=False)) == {"paused": False}
    await hass.async_block_till_done(wait_background_tasks=True)
    assert "Bread" in await local_tasks(hass, anna.user.id, inbox)


async def test_choose_which_lists_sync(hass, graph, make_client):  # noqa: F811
    anna = await make_client("Anna")
    ben = await make_client("Ben")
    eve = await make_client("Eve")
    user = anna.user.id
    graph.add_list("Tasks", wellknown="defaultList")
    aldi = graph.add_list("🛒Aldi")
    graph.add_task(aldi, "Milk")
    walmart = graph.add_list("Walmart")
    graph.add_task(walmart, "Soap")
    family = graph.add_list("Family")
    await anna.ok("doable/bootstrap")
    notes = new_id()
    await write(hass, user, op("create", "list", notes, {"name": "Notes"}))
    await link(hass, user)
    await round_(hass, user)

    # The switches list only To Do lists; Do-able-only lists are linked from their own menu.
    lists = {e["name"]: e for e in (await anna.ok("doable/ms/lists"))["lists"]}
    assert set(lists) == {"Tasks", "Aldi", "Walmart", "Family"}
    assert lists["Tasks"]["inbox"] and lists["Tasks"]["synced"]
    assert lists["Aldi"]["synced"] and lists["Aldi"]["icon"] == "🛒" and lists["Aldi"]["remote_id"] == aldi
    assert "Notes" not in {lst["displayName"] for lst in graph.lists.values()}
    assert await anna.ok("doable/ms/list_status", list_id=notes) == {"list_id": notes, "remote_id": None, "synced": False}
    aldi_id = lists["Aldi"]["list_id"]
    assert (await anna.ok("doable/ms/list_status", list_id=aldi_id))["synced"] is True

    # Someone else can't see, read or switch Anna's lists.
    assert (await eve.ok("doable/ms/lists"))["lists"] == []
    assert (await eve.call("doable/ms/list_status", list_id=aldi_id))["error"]["code"] == "not_found"
    for args in ({"list_id": aldi_id}, {"remote_id": aldi}):
        msg = await eve.call("doable/ms/list_sync", enabled=False, **args)
        assert msg["error"]["code"] == "not_found"

    # Stop syncing Aldi from its menu converts it: both sides keep it; changes no longer flow.
    assert await anna.ok("doable/ms/list_sync", list_id=aldi_id, enabled=False) == {"enabled": False, "removed": False}
    milk = (await local_tasks(hass, user, aldi_id))["Milk"]
    await write(hass, user, {**op("update", "task", milk["id"], {"important": True}), "base": {"important": False}})
    graph.add_task(aldi, "Bread")
    await round_(hass, user)
    assert sorted(await local_tasks(hass, user, aldi_id)) == ["Milk"]
    assert graph.find("Milk")[1]["importance"] == "normal"
    assert graph.titles(aldi) == ["Bread", "Milk"]
    assert not (await hass.data[DOMAIN].async_run(Database.ms_list_state, user, aldi_id))["maps"]
    lists = {e["name"]: e for e in (await anna.ok("doable/ms/lists"))["lists"]}
    assert lists["Aldi"]["synced"] is False and lists["Aldi"]["list_id"] is None
    assert (await anna.ok("doable/ms/list_status", list_id=aldi_id))["synced"] is False

    # Switching Walmart off in settings removes it from Do-able only, with no duplicate row.
    walmart_id = (await lists_by_name(hass, user))["Walmart"]
    result = await anna.ok("doable/ms/list_sync", remote_id=walmart, enabled=False)
    assert result == {"enabled": False, "removed": True}
    await round_(hass, user)
    assert "Walmart" not in await lists_by_name(hass, user)
    assert graph.titles(walmart) == ["Soap"]
    names = [e["name"] for e in (await anna.ok("doable/ms/lists"))["lists"]]
    assert names.count("Walmart") == 1

    # Switched back on, it comes in again with its tasks.
    await anna.ok("doable/ms/list_sync", remote_id=walmart, enabled=True)
    await hass.async_block_till_done(wait_background_tasks=True)
    walmart_id = (await lists_by_name(hass, user))["Walmart"]
    assert list(await local_tasks(hass, user, walmart_id)) == ["Soap"]

    # Remove deletes a shared list for everyone; Convert keeps it, with its sharing.
    family_id = (await lists_by_name(hass, user))["Family"]
    await anna.ok("doable/share", list_id=family_id, user_ids=[ben.user.id])
    result = await anna.ok("doable/ms/list_sync", list_id=family_id, enabled=False)
    assert result["removed"] is False and "Family" in await lists_by_name(hass, user)
    await anna.ok("doable/ms/list_sync", list_id=family_id, enabled=True)
    await hass.async_block_till_done(wait_background_tasks=True)
    result = await anna.ok("doable/ms/list_sync", remote_id=family, enabled=False)
    assert result["removed"] is True and "Family" not in await lists_by_name(hass, user)
    assert "Family" in {lst["displayName"] for lst in graph.lists.values()}
    # The Tasks list can't be removed: switched off it only stops syncing.
    tasks_remote = lists["Tasks"]["remote_id"]
    result = await anna.ok("doable/ms/list_sync", remote_id=tasks_remote, enabled=False)
    assert result["removed"] is False and "Tasks" in await lists_by_name(hass, user)

    # Linking Notes from its menu creates it in To Do.
    await anna.ok("doable/ms/list_sync", list_id=notes, enabled=True)
    await hass.async_block_till_done(wait_background_tasks=True)
    assert "Notes" in {lst["displayName"] for lst in graph.lists.values()}

    # Switching Aldi back on pairs the two again by name, without copying lists or tasks.
    await anna.ok("doable/ms/list_sync", remote_id=aldi, enabled=True)
    await hass.async_block_till_done(wait_background_tasks=True)
    assert list(await lists_by_name(hass, user)).count("Aldi") == 1
    assert [lst["displayName"] for lst in graph.lists.values()].count("🛒Aldi") == 1
    assert sorted(await local_tasks(hass, user, aldi_id)) == ["Bread", "Milk"]
    assert graph.titles(aldi) == ["Bread", "Milk"]


async def test_to_do_list_switched_off_is_not_brought_in(hass, graph):
    user = (await hass.auth.async_create_user("Anna")).id
    graph.add_list("Tasks", wellknown="defaultList")
    costco = graph.add_list("Costco")
    graph.add_task(costco, "Tyres")
    await link(hass, user)
    await hass.data[DOMAIN].async_run(Database.ms_set_choices, user, [("remote", costco, False)])
    await round_(hass, user)
    assert "Costco" not in await lists_by_name(hass, user)
    entry = next(e for e in await hass.data[MS_SYNC].async_lists(user) if e["remote_id"] == costco)
    assert entry["synced"] is False and entry["list_id"] is None
    await hass.data[MS_SYNC].async_set_list_sync(user, None, costco, True)
    await hass.async_block_till_done(wait_background_tasks=True)
    costco_id = (await lists_by_name(hass, user))["Costco"]
    assert list(await local_tasks(hass, user, costco_id)) == ["Tyres"]


async def test_repeat_and_due_changes_replace_the_task_in_to_do(hass, graph):
    user = (await hass.auth.async_create_user("Anna")).id
    remote_inbox = graph.add_list("Tasks", wellknown="defaultList")
    bin_r = graph.add_task(remote_inbox, "Bin day", dueDateTime={"dateTime": "2026-12-08T00:00:00", "timeZone": "Europe/Berlin"},
                           recurrence={"pattern": {"type": "weekly", "interval": 1, "daysOfWeek": ["tuesday"]},
                                       "range": {"type": "noEnd", "startDate": "2026-12-08"}},
                           categories=["Home"], body={"content": "<p><b>Out by 7</b></p>", "contentType": "html"})
    graph.tasks[remote_inbox][bin_r]["checklistItems"].append({"id": "C900", "displayName": "Green bin", "isChecked": False})
    inbox = await hass.data[DOMAIN].async_write(Database.ensure_inbox, user)
    await link(hass, user)
    await round_(hass, user)
    bin_day = (await local_tasks(hass, user, inbox))["Bin day"]

    # A new repeat in Do-able: To Do gets a new copy with it, its step and category; the old one goes.
    await write(hass, user, {**op("update", "task", bin_day["id"], {"recurrence": "FREQ=DAILY"}),
                             "base": {"recurrence": "FREQ=WEEKLY;BYDAY=TU"}})
    await round_(hass, user)
    assert bin_r not in graph.tasks[remote_inbox]
    assert graph.titles(remote_inbox) == ["Bin day"]
    copy = graph.find("Bin day")[1]
    assert copy["recurrence"]["pattern"]["type"] == "daily"
    assert copy["dueDateTime"]["dateTime"].startswith("2026-12-08")
    assert copy["categories"] == ["Home"]
    # To Do's formatted notes, which Do-able can't read, are copied as they were.
    assert copy["body"] == {"content": "<p><b>Out by 7</b></p>", "contentType": "html"}
    assert [i["displayName"] for i in copy["checklistItems"]] == ["Green bin"]
    local = await local_tasks(hass, user, inbox)
    assert list(local) == ["Bin day"] and local["Bin day"]["id"] == bin_day["id"]
    steps = await hass.data[DOMAIN].async_run(Database._rows_in, "steps", "task_id", [bin_day["id"]], True)
    assert [s["title"] for s in steps] == ["Green bin"]

    # Settled: nothing more is written, and a step change still reaches the new copy.
    graph.writes.clear()
    await round_(hass, user)
    assert graph.writes == []
    await write(hass, user, {**op("update", "step", steps[0]["id"], {"done": True}), "base": {"done": False}})
    await round_(hass, user)
    assert graph.find("Bin day")[1]["checklistItems"][0]["isChecked"] is True

    # A new due date on a repeating task, even where To Do would shift it by the time zone.
    graph.shift_repeat_due = True
    await write(hass, user, {**op("update", "task", bin_day["id"], {"due": "2026-12-10"}), "base": {"due": "2026-12-08"}})
    await round_(hass, user)
    copy = graph.find("Bin day")[1]
    assert msgraph.task_from_remote(copy, ZoneInfo("Europe/Berlin"))["due"] == "2026-12-10"
    assert (await local_tasks(hass, user, inbox))["Bin day"]["due"] == "2026-12-10"
    assert graph.titles(remote_inbox) == ["Bin day"]

    # Turning the repeat off.
    await write(hass, user, {**op("update", "task", bin_day["id"], {"recurrence": None}), "base": {"recurrence": "FREQ=DAILY"}})
    await round_(hass, user)
    assert graph.titles(remote_inbox) == ["Bin day"]
    assert not graph.find("Bin day")[1].get("recurrence")
    graph.writes.clear()
    await round_(hass, user)
    assert graph.writes == []


async def test_one_rejected_task_does_not_stop_the_round(hass, graph):
    user = (await hass.auth.async_create_user("Anna")).id
    remote_inbox = graph.add_list("Tasks", wellknown="defaultList")
    graph.add_task(remote_inbox, "Stuck")
    graph.add_task(remote_inbox, "Fine")
    inbox = await hass.data[DOMAIN].async_write(Database.ensure_inbox, user)
    await link(hass, user)
    await round_(hass, user)
    local = await local_tasks(hass, user, inbox)
    graph.reject_titles.add("Stuck")
    for title in ("Stuck", "Fine"):
        await write(hass, user, {**op("update", "task", local[title]["id"], {"important": True}), "base": {"important": False}})
    new = new_id()
    await write(hass, user, op("create", "task", new, {"list_id": inbox, "title": "Later", "position": "z"}))
    result = await hass.data[MS_SYNC].async_sync_user(user)
    assert result["status"] == "error" and result["error"] == "1 task couldn't sync with To Do in list Tasks"
    assert graph.find("Fine")[1]["importance"] == "high"
    assert "Later" in graph.titles(remote_inbox)
    assert graph.find("Stuck")[1]["importance"] == "normal"

    # Once To Do takes it again, the change goes through.
    graph.reject_titles.clear()
    await round_(hass, user)
    assert graph.find("Stuck")[1]["importance"] == "high"


async def test_one_list_switch_at_a_time(hass, graph, make_client):  # noqa: F811
    anna = await make_client("Anna")
    user = anna.user.id
    graph.add_list("Tasks", wellknown="defaultList")
    costco = graph.add_list("Costco")
    graph.add_task(costco, "Tyres")
    await anna.ok("doable/bootstrap")
    await link(hass, user)
    await round_(hass, user)

    # Switching off and on: the second switch waits for the round that brings the list back in.
    result = await anna.ok("doable/ms/list_sync", remote_id=costco, enabled=False)
    assert result["removed"] is True
    graph.gate = asyncio.Event()  # hold the round that brings the list back in
    await anna.ok("doable/ms/list_sync", remote_id=costco, enabled=True)
    assert (await anna.ok("doable/ms/status")).get("syncing") is True
    msg = await anna.call("doable/ms/list_sync", remote_id=costco, enabled=False)
    assert msg["error"]["code"] == "busy"
    graph.gate.set()
    await hass.async_block_till_done(wait_background_tasks=True)
    assert "syncing" not in await anna.ok("doable/ms/status")
    costco_id = (await lists_by_name(hass, user))["Costco"]
    assert list(await local_tasks(hass, user, costco_id)) == ["Tyres"]
    assert (await anna.ok("doable/ms/status"))["last_error"] is None
    await anna.ok("doable/ms/list_sync", remote_id=costco, enabled=False)


async def test_shopping_quantity_travels_in_the_title(hass, graph):
    user = (await hass.auth.async_create_user("Anna")).id
    graph.add_list("Tasks", wellknown="defaultList")
    aldi = graph.add_list("Aldi")
    graph.add_task(aldi, "Eggs (12)")
    await hass.data[DOMAIN].async_write(Database.ensure_inbox, user)
    shop = new_id()
    await write(hass, user, op("create", "list", shop, {"name": "Aldi", "kind": "shopping"}))
    milk = new_id()
    await write(hass, user, op("create", "task", milk, {"list_id": shop, "title": "Milk", "quantity": "16 oz", "position": "a"}))
    await link(hass, user)
    await round_(hass, user)
    assert graph.titles(aldi) == ["Eggs (12)", "Milk (16 oz)"]
    local = await local_tasks(hass, user, shop)
    assert local["Eggs"]["quantity"] == "12" and local["Milk"]["quantity"] == "16 oz"

    # A new quantity in Do-able, and one changed in To Do.
    await write(hass, user, {**op("update", "task", milk, {"quantity": "2"}), "base": {"quantity": "16 oz"}})
    _, eggs = graph.find("Eggs (12)")
    eggs["title"] = "Eggs (6)"
    graph.touch(eggs["id"])
    await round_(hass, user)
    assert graph.titles(aldi) == ["Eggs (6)", "Milk (2)"]
    local = await local_tasks(hass, user, shop)
    assert sorted(local) == ["Eggs", "Milk"] and local["Eggs"]["quantity"] == "6"
    graph.writes.clear()
    await round_(hass, user)
    assert graph.writes == []


async def test_typed_quantity_from_to_do(hass, graph):
    """"Eggs 3" typed in To Do gets a quantity, pairs with the same item here, and settles."""
    user = (await hass.auth.async_create_user("Anna")).id
    graph.add_list("Tasks", wellknown="defaultList")
    aldi = graph.add_list("Aldi")
    graph.add_task(aldi, "Eggs 3")
    graph.add_task(aldi, "Butter 2")
    await hass.data[DOMAIN].async_write(Database.ensure_inbox, user)
    shop = new_id()
    await write(hass, user, op("create", "list", shop, {"name": "Aldi", "kind": "shopping"}))
    await write(hass, user, op("create", "task", new_id(), {"list_id": shop, "title": "Eggs", "quantity": "3", "position": "a"}))
    await link(hass, user)
    await round_(hass, user)
    await round_(hass, user)
    local = await local_tasks(hass, user, shop)
    assert {title: t["quantity"] for title, t in local.items()} == {"Eggs": "3", "Butter": "2"}
    assert sorted(graph.titles(aldi)) == ["Butter 2", "Eggs 3"]  # To Do keeps what was typed

    _, butter = graph.find("Butter 2")
    butter["title"] = "Butter 4"
    graph.touch(butter["id"])
    await round_(hass, user)
    await round_(hass, user)
    butter_here = (await local_tasks(hass, user, shop))["Butter"]
    assert butter_here["quantity"] == "4"

    # A count changed here still reaches To Do.
    await write(hass, user, {**op("update", "task", butter_here["id"], {"quantity": "5"}), "base": {"quantity": "4"}})
    await round_(hass, user)
    assert sorted(graph.titles(aldi)) == ["Butter (5)", "Eggs 3"]

    # A name with a number, put right here, is not read as a quantity again when To Do sends it back.
    await write(hass, user, op("update", "task", butter_here["id"], {"title": "Area 5", "quantity": None}))
    await round_(hass, user)
    _, area = graph.find("Area 5")
    area["status"] = "completed"
    graph.touch(area["id"])
    await round_(hass, user)
    await round_(hass, user)
    local = await local_tasks(hass, user, shop)
    assert local["Area 5"]["quantity"] is None and local["Area 5"]["completed_at"]
    graph.writes.clear()
    await round_(hass, user)
    assert graph.writes == []


async def test_edit_during_a_round_goes_out_right_after(hass, graph, monkeypatch):
    from pytest_homeassistant_custom_component.common import async_fire_time_changed

    from homeassistant.util import dt as dt_util

    user = (await hass.auth.async_create_user("Anna")).id
    graph.add_list("Tasks", wellknown="defaultList")
    await link(hass, user)
    await round_(hass, user)
    inbox = await hass.data[DOMAIN].async_write(Database.ensure_inbox, user)
    await write(hass, user, op("create", "task", new_id(), {"list_id": inbox, "title": "First"}))
    sync = hass.data[MS_SYNC]
    if sync._debounce:  # start this round by hand instead
        sync._debounce()
        sync._debounce = None

    # While the round sends "First" to To Do, the person adds "Second": the round has already
    # read its tasks, so "Second" must go out in a round straight after, not wait for the timer.
    real = graph.request
    added = False

    async def request(method, url, body=None):
        nonlocal added
        if method == "POST" and not added:
            added = True
            await write(hass, user, op("create", "task", new_id(), {"list_id": inbox, "title": "Second"}))
        return await real(method, url, body)

    monkeypatch.setattr(graph, "request", request)
    await round_(hass, user)
    remote_inbox = next(iter(graph.lists))
    assert graph.titles(remote_inbox) == ["First"]
    assert sync._debounce is not None
    async_fire_time_changed(hass, dt_util.utcnow() + timedelta(seconds=mssync.DEBOUNCE_SECONDS + 1))
    await hass.async_block_till_done(wait_background_tasks=True)
    assert graph.titles(remote_inbox) == ["First", "Second"]


async def test_access_token_is_reused_until_refused(hass, graph, monkeypatch):
    calls = []

    async def refresh(session, tenant, client_id, token):
        calls.append(token)
        return {"access_token": f"at{len(calls)}", "refresh_token": f"rt{len(calls)}", "expires_in": 3600}

    monkeypatch.setattr(msgraph, "refresh", refresh)
    user = (await hass.auth.async_create_user("Anna")).id
    graph.add_list("Tasks", wellknown="defaultList")
    await link(hass, user)
    await round_(hass, user)
    await round_(hass, user)
    assert calls == ["rt"]  # one sign-in for both rounds
    assert (await hass.data[DOMAIN].async_run(Database.ms_account, user))["refresh_token"] == "rt1"

    # Microsoft refuses the saved token early: the round gets a new one and still succeeds.
    real = graph.get_all
    refused = False

    async def get_all(url):
        nonlocal refused
        if not refused:
            refused = True
            raise msgraph.AuthError(401, "InvalidAuthenticationToken", "expired")
        return await real(url)

    monkeypatch.setattr(graph, "get_all", get_all)
    await round_(hass, user)
    assert calls == ["rt", "rt1"]

    # Unlinking forgets the token.
    await hass.data[MS_SYNC].async_unlink(user)
    assert user not in hass.data[MS_SYNC]._tokens


async def test_lists_sync_at_the_same_time(hass, graph, monkeypatch):
    user = (await hass.auth.async_create_user("Anna")).id
    graph.add_list("Tasks", wellknown="defaultList")
    for name in ("Costco", "Garden", "Work"):
        graph.add_task(graph.add_list(name), f"{name} task")
    await link(hass, user)
    real = graph.get_all
    running = peak = 0

    async def get_all(url):
        nonlocal running, peak
        if "delta" not in url:
            return await real(url)
        running += 1
        peak = max(peak, running)
        await asyncio.sleep(0.01)
        running -= 1
        return await real(url)

    monkeypatch.setattr(graph, "get_all", get_all)
    await round_(hass, user)
    assert peak == 4
    names = await lists_by_name(hass, user)
    for name in ("Costco", "Garden", "Work"):
        assert list(await local_tasks(hass, user, names[name])) == [f"{name} task"]


async def test_pull_to_refresh_syncs_one_list(hass, graph, make_client):  # noqa: F811
    anna = await make_client("Anna")
    eve = await make_client("Eve")
    user = anna.user.id
    graph.add_list("Tasks", wellknown="defaultList")
    costco = graph.add_list("Costco")
    garden = graph.add_list("Garden")
    await link(hass, user)
    await link(hass, eve.user.id)
    await round_(hass, user)
    names = await lists_by_name(hass, user)
    graph.add_task(costco, "Tyres")
    graph.add_task(garden, "Rake")

    assert await anna.ok("doable/ms/sync", list_id=names["Costco"]) == {"status": "ok"}
    assert list(await local_tasks(hass, user, names["Costco"])) == ["Tyres"]
    assert list(await local_tasks(hass, user, names["Garden"])) == []  # only the pulled list

    # Someone else's list is refused; a list of one's own that doesn't sync says so.
    msg = await eve.call("doable/ms/sync", list_id=names["Costco"])
    assert msg["error"]["code"] == "not_found"
    local = new_id()
    await write(hass, user, op("create", "list", local, {"name": "Only here"}))
    await hass.data[DOMAIN].async_run(Database.ms_set_choices, user, [("local", local, False)])
    assert await anna.ok("doable/ms/sync", list_id=local) == {"status": "not_synced"}


async def test_dropped_connection_fails_the_round_cleanly(hass, graph, monkeypatch):
    """aiohttp's own errors (not OSErrors) end the round with a status, never an exception."""
    user = (await hass.auth.async_create_user("Anna")).id
    graph.add_list("Tasks", wellknown="defaultList")
    await link(hass, user)
    await round_(hass, user)

    async def get_all(url):
        raise aiohttp.ServerDisconnectedError()

    monkeypatch.setattr(graph, "get_all", get_all)
    result = await hass.data[MS_SYNC].async_sync_user(user)
    assert result["status"] == "error"
    assert (await hass.data[DOMAIN].async_run(Database.ms_account, user))["last_error"]


def test_retry_after_header():
    assert msgraph._retry_after("7") == 7
    assert msgraph._retry_after(None) == 5
    assert msgraph._retry_after("Wed, 21 Oct 2015 07:28:00 GMT") == 1  # in the past: the shortest wait
    assert msgraph._retry_after("soon") == 5
    assert msgraph._retry_after("600") == 60


async def test_graph_token_only_sent_to_graph():
    """A nextLink or deltaLink pointing elsewhere is refused before any request is made."""

    class NoSession:
        def request(self, *args, **kwargs):
            raise AssertionError("no request may be made")

    client = msgraph.GraphClient(NoSession(), "secret-token", "UTC")
    for url in ("https://evil.example/v1.0/me", "https://graph.microsoft.com.evil.example/x"):
        with pytest.raises(msgraph.GraphError):
            await client.request("GET", url)


async def test_completing_a_repeating_task_makes_one_next_occurrence(hass, graph):
    """Both sides make the next occurrence of a completed repeating task; they become one task."""
    graph.repeat_on_complete = True
    user = (await hass.auth.async_create_user("Anna")).id
    remote_inbox = graph.add_list("Tasks", wellknown="defaultList")
    weekly = {"pattern": {"type": "weekly", "interval": 1, "daysOfWeek": ["tuesday"]},
              "range": {"type": "noEnd", "startDate": "2026-12-08"}}
    graph.add_task(remote_inbox, "Bin day", recurrence=weekly,
                   dueDateTime={"dateTime": "2026-12-08T00:00:00", "timeZone": "Europe/Berlin"},
                   checklistItems=[{"id": "C900", "displayName": "Green bin", "isChecked": False}])
    inbox = await hass.data[DOMAIN].async_write(Database.ensure_inbox, user)
    await link(hass, user)
    await round_(hass, user)

    def open_remote():
        return sorted(t["dueDateTime"]["dateTime"][:10] for t in graph.tasks[remote_inbox].values()
                      if t["title"] == "Bin day" and t["status"] != "completed")

    async def open_local():
        tasks = await hass.data[DOMAIN].async_run(Database.list_tasks, inbox)
        return sorted(t["due"] for t in tasks if t["title"] == "Bin day" and not t["completed_at"])

    async def steps_of_open():
        tasks = await hass.data[DOMAIN].async_run(Database.list_tasks, inbox)
        ids = [t["id"] for t in tasks if t["title"] == "Bin day" and not t["completed_at"]]
        steps = await hass.data[DOMAIN].async_run(Database._rows_in, "steps", "task_id", ids, True)
        return [s["title"] for s in steps]

    # Completed in Do-able.
    bin_day = (await local_tasks(hass, user, inbox))["Bin day"]
    await write(hass, user, {**op("update", "task", bin_day["id"], {"completed_at": "2026-12-08T09:00:00+00:00"}),
                             "base": {"completed_at": None}})
    for _ in range(3):
        await round_(hass, user)
    assert open_remote() == ["2026-12-15"]
    assert await open_local() == ["2026-12-15"]
    assert await steps_of_open() == ["Green bin"]

    # Completed in To Do.
    lid, current = next((remote_inbox, t) for t in graph.tasks[remote_inbox].values()
                        if t["title"] == "Bin day" and t["status"] != "completed")
    current["status"] = "completed"
    current["completedDateTime"] = {"dateTime": "2026-12-15T09:00:00", "timeZone": "UTC"}
    graph.touch(current["id"])
    graph.next_occurrence(lid, current["id"])
    for _ in range(3):
        await round_(hass, user)
    assert open_remote() == ["2026-12-22"]
    assert await open_local() == ["2026-12-22"]
    assert await steps_of_open() == ["Green bin"]
    graph.writes.clear()
    await round_(hass, user)
    assert graph.writes == []


async def test_next_occurrence_still_reaches_to_do_if_to_do_makes_none(hass, graph):
    user = (await hass.auth.async_create_user("Anna")).id
    remote_inbox = graph.add_list("Tasks", wellknown="defaultList")
    graph.add_task(remote_inbox, "Bin day", dueDateTime={"dateTime": "2026-12-08T00:00:00", "timeZone": "Europe/Berlin"},
                   recurrence={"pattern": {"type": "weekly", "interval": 1, "daysOfWeek": ["tuesday"]},
                               "range": {"type": "noEnd", "startDate": "2026-12-08"}})
    inbox = await hass.data[DOMAIN].async_write(Database.ensure_inbox, user)
    await link(hass, user)
    await round_(hass, user)
    bin_day = (await local_tasks(hass, user, inbox))["Bin day"]
    await write(hass, user, {**op("update", "task", bin_day["id"], {"completed_at": "2026-12-08T09:00:00+00:00"}),
                             "base": {"completed_at": None}})
    await round_(hass, user)
    await round_(hass, user)
    open_remote = [t for t in graph.tasks[remote_inbox].values() if t["status"] != "completed"]
    assert [t["dueDateTime"]["dateTime"][:10] for t in open_remote] == ["2026-12-15"]


async def test_task_sent_to_to_do_before_a_failed_round_stays_paired(hass, graph):
    """Graph fails (5xx) after a new task reached To Do: deleting it in Do-able must not bring it back."""
    user = (await hass.auth.async_create_user("Anna")).id
    remote_inbox = graph.add_list("Tasks", wellknown="defaultList")
    inbox = await hass.data[DOMAIN].async_write(Database.ensure_inbox, user)
    await link(hass, user)
    await round_(hass, user)
    eggs, milk = new_id(), new_id()
    await write(hass, user, op("create", "task", eggs, {"list_id": inbox, "title": "Eggs"}),
                op("create", "task", milk, {"list_id": inbox, "title": "Milk"}))
    graph.fail_titles = {"Milk"}
    result = await hass.data[MS_SYNC].async_sync_user(user)
    assert result["status"] == "error"
    assert graph.titles(remote_inbox) == ["Eggs"]  # Eggs reached To Do before the failure

    graph.fail_titles = set()
    await write(hass, user, op("delete", "task", eggs))
    for _ in range(2):
        await round_(hass, user)
    assert list(await local_tasks(hass, user, inbox)) == ["Milk"]
    assert graph.titles(remote_inbox) == ["Milk"]


async def test_edit_made_during_a_round_still_reaches_to_do(hass, graph, monkeypatch):
    """A change made in Do-able while a round applies a change from To Do to the same task is not skipped."""
    user = (await hass.auth.async_create_user("Anna")).id
    remote_inbox = graph.add_list("Tasks", wellknown="defaultList")
    remote_id = graph.add_task(remote_inbox, "Milk")
    inbox = await hass.data[DOMAIN].async_write(Database.ensure_inbox, user)
    await link(hass, user)
    await round_(hass, user)
    milk = (await local_tasks(hass, user, inbox))["Milk"]

    # Completed in To Do; while the round is under way, marked important in Do-able.
    graph.tasks[remote_inbox][remote_id].update(
        status="completed", completedDateTime={"dateTime": "2026-12-07T09:00:00", "timeZone": "UTC"})
    graph.touch(remote_id)
    original = mssync.MsSync._mutate

    async def edit_first(self, user_id, rnd):
        if rnd.ops and rnd.ops[0]["entity"] == "task":
            await write(hass, user, {**op("update", "task", milk["id"], {"important": True}), "base": {"important": False}})
        await original(self, user_id, rnd)

    monkeypatch.setattr(mssync.MsSync, "_mutate", edit_first)
    await round_(hass, user)
    monkeypatch.setattr(mssync.MsSync, "_mutate", original)
    await round_(hass, user)
    remote = graph.tasks[remote_inbox][remote_id]
    assert remote["status"] == "completed"
    assert remote["importance"] == "high"
    milk = (await local_tasks(hass, user, inbox))["Milk"]
    assert milk["important"] and milk["completed_at"] is not None


def test_positions_before_stay_short():
    from custom_components.doable.positions import position_before

    first = None
    for _ in range(2000):
        nxt = position_before(first)
        assert first is None or nxt < first
        assert not nxt.endswith("0")
        first = nxt
    assert len(first) <= 40  # 2000 tasks put on top
    assert position_before("VkrvxyzV") == "U"
    assert position_before("1") == "0z"
    assert position_before("01") == "00z"


# -- removed and completed items must not come back from To Do -------------------


async def linked(hass, graph, *lists: str) -> tuple[str, str, str]:
    """A person whose first round is done: (user id, Tasks list here, Tasks list in To Do)."""
    user = (await hass.auth.async_create_user("Anna")).id
    remote_inbox = graph.add_list("Tasks", wellknown="defaultList")
    for name in lists:
        graph.add_list(name)
    inbox = await hass.data[DOMAIN].async_write(Database.ensure_inbox, user)
    await link(hass, user)
    await round_(hass, user)
    return user, inbox, remote_inbox


def finish(kind: str, task_id: str) -> dict[str, Any]:
    """The op that deletes a task, or completes it now."""
    if kind == "delete":
        return op("delete", "task", task_id)
    done = {"completed_at": datetime.now(UTC).isoformat()}
    return {**op("update", "task", task_id, done), "base": {"completed_at": None}}


def open_titles(graph, lid: str) -> list[str]:
    return sorted(t["title"] for t in graph.tasks[lid].values() if t["status"] != "completed")


async def open_here(hass, list_id: str) -> list[str]:
    tasks = await hass.data[DOMAIN].async_run(Database.list_tasks, list_id)
    return sorted(t["title"] for t in tasks if not t["completed_at"])


async def test_list_deleted_here_does_not_come_back(hass, graph):
    user, _, _ = await linked(hass, graph, "Films")
    films = next(lid for lid, lst in graph.lists.items() if lst["displayName"] == "Films")
    graph.add_task(films, "Alien")
    await round_(hass, user)
    await write(hass, user, op("delete", "list", (await lists_by_name(hass, user))["Films"]))
    for _ in range(3):
        await round_(hass, user)
    assert "Films" not in await lists_by_name(hass, user)
    assert graph.titles(films) == ["Alien"]  # To Do keeps its copy

    # The list switch still brings it back when the person asks for it.
    await hass.data[MS_SYNC].async_set_list_sync(user, None, films, True)
    await hass.async_block_till_done(wait_background_tasks=True)
    assert "Films" in await lists_by_name(hass, user)


@pytest.mark.parametrize("kind", ["delete", "complete"])
@pytest.mark.parametrize("failure", ["lost answer", "steps"])
async def test_task_half_sent_to_to_do_does_not_come_back(hass, graph, kind, failure):
    """The task reached To Do but the round failed before knowing it; then it is finished here."""
    user, inbox, remote_inbox = await linked(hass, graph)
    eggs = new_id()
    await write(hass, user, op("create", "task", eggs, {"list_id": inbox, "title": "Eggs"}),
                op("create", "step", new_id(), {"task_id": eggs, "title": "Brown"}))
    graph.lost_titles = {"Eggs"} if failure == "lost answer" else set()
    graph.fail_steps = failure == "steps"
    assert (await hass.data[MS_SYNC].async_sync_user(user))["status"] == "error"
    assert graph.titles(remote_inbox) == ["Eggs"]

    graph.lost_titles, graph.fail_steps = set(), False
    await write(hass, user, finish(kind, eggs))
    for _ in range(3):
        await round_(hass, user)
    assert await open_here(hass, inbox) == []
    assert open_titles(graph, remote_inbox) == []
    assert len(await local_tasks(hass, user, inbox)) == (0 if kind == "delete" else 1)
    assert len(graph.tasks[remote_inbox]) == (0 if kind == "delete" else 1)


async def test_half_sent_task_gets_its_steps_next_round(hass, graph):
    user, inbox, _ = await linked(hass, graph)
    eggs = new_id()
    await write(hass, user, op("create", "task", eggs, {"list_id": inbox, "title": "Eggs"}),
                op("create", "step", new_id(), {"task_id": eggs, "title": "Brown"}))
    graph.fail_steps = True
    await hass.data[MS_SYNC].async_sync_user(user)
    graph.fail_steps = False
    await round_(hass, user)
    await round_(hass, user)
    assert [i["displayName"] for i in graph.find("Eggs")[1]["checklistItems"]] == ["Brown"]
    steps = await hass.data[DOMAIN].async_run(Database._rows_in, "steps", "task_id", [eggs], True)
    assert [s["title"] for s in steps] == ["Brown"]


@pytest.mark.parametrize("kind", ["delete", "complete"])
async def test_same_title_added_in_to_do_later_still_comes_in(hass, graph, kind):
    """Only the copy from before the task was finished is taken for it, never a later one."""
    user, inbox, remote_inbox = await linked(hass, graph)
    await hass.data[DOMAIN].async_run(Database.ms_set_paused, user, True)
    eggs = new_id()
    await write(hass, user, op("create", "task", eggs, {"list_id": inbox, "title": "Eggs"}))
    await write(hass, user, finish(kind, eggs))
    await hass.data[DOMAIN].async_run(Database.ms_set_paused, user, False)
    later = (datetime.now(UTC) + timedelta(hours=1)).isoformat()
    earlier = (datetime.now(UTC) - timedelta(days=9)).isoformat()
    # Added after, or (To Do reuses completed items) an old item opened again after.
    graph.add_task(remote_inbox, "Eggs", createdDateTime=earlier, lastModifiedDateTime=later)
    await round_(hass, user)
    await round_(hass, user)
    assert await open_here(hass, inbox) == ["Eggs"]
    assert open_titles(graph, remote_inbox) == ["Eggs"]


async def test_replaced_task_survives_a_failed_round(hass, graph):
    """A new repeat replaces the task in To Do; a failure later in that round must not swap it for a copy."""
    user, inbox, remote_inbox = await linked(hass, graph)
    bins = new_id()
    await write(hass, user, op("create", "task", bins, {"list_id": inbox, "title": "Bins", "due": "2026-12-08"}),
                op("create", "step", new_id(), {"task_id": bins, "title": "Green"}))
    await round_(hass, user)
    await write(hass, user, op("update", "task", bins, {"recurrence": "FREQ=WEEKLY;BYDAY=TU"}),
                op("create", "task", new_id(), {"list_id": inbox, "title": "Milk"}))
    graph.fail_titles = {"Milk"}
    assert (await hass.data[MS_SYNC].async_sync_user(user))["status"] == "error"
    graph.fail_titles = set()
    await write(hass, user, op("delete", "task", bins))
    for _ in range(2):
        await round_(hass, user)
    assert await open_here(hass, inbox) == ["Milk"]
    assert graph.titles(remote_inbox) == ["Milk"]


async def test_replaced_task_keeps_id_and_steps_after_a_failed_round(hass, graph):
    user, inbox, remote_inbox = await linked(hass, graph)
    bins = new_id()
    await write(hass, user, op("create", "task", bins, {"list_id": inbox, "title": "Bins", "due": "2026-12-08"}),
                op("create", "step", new_id(), {"task_id": bins, "title": "Green"}))
    await round_(hass, user)
    await write(hass, user, op("update", "task", bins, {"recurrence": "FREQ=WEEKLY;BYDAY=TU"}),
                op("create", "task", new_id(), {"list_id": inbox, "title": "Milk"}))
    graph.fail_titles = {"Milk"}
    await hass.data[MS_SYNC].async_sync_user(user)
    graph.fail_titles = set()
    for _ in range(2):
        await round_(hass, user)
    assert (await local_tasks(hass, user, inbox))["Bins"]["id"] == bins
    assert graph.titles(remote_inbox) == ["Bins", "Milk"]
    steps = await hass.data[DOMAIN].async_run(Database._rows_in, "steps", "task_id", [bins], True)
    assert [s["title"] for s in steps] == ["Green"]
    assert [i["displayName"] for i in graph.find("Bins")[1]["checklistItems"]] == ["Green"]


@pytest.mark.parametrize("target_first", [True, False])
async def test_moved_task_leaves_no_copy_behind(hass, graph, monkeypatch, target_first):
    """Whichever list syncs first, a moved task ends up once in To Do, and finishing it sticks."""
    user, inbox, remote_inbox = await linked(hass, graph, "Films")
    films = (await lists_by_name(hass, user))["Films"]
    remote_films = next(lid for lid, lst in graph.lists.items() if lst["displayName"] == "Films")
    ids = [new_id() for _ in range(mssync.MAX_REMOTE_DELETES + 5)]
    await write(hass, user, *[op("create", "task", i, {"list_id": inbox, "title": f"Film {n}"}) for n, i in enumerate(ids)])
    await round_(hass, user)
    monkeypatch.setattr(mssync, "PARALLEL_LISTS", 1)
    original = Database.ms_list_maps
    monkeypatch.setattr(Database, "ms_list_maps", lambda self, uid: sorted(
        original(self, uid), key=lambda p: (p["list_id"] == films) != target_first))
    await write(hass, user, *[op("update", "task", i, {"list_id": films}) for i in ids])
    for _ in range(2):
        await round_(hass, user)
    assert graph.titles(remote_inbox) == []
    assert len(graph.tasks[remote_films]) == len(ids)

    await write(hass, user, finish("delete", ids[0]), finish("complete", ids[1]))
    # To Do's delta link expires: both lists are read again in full.
    for pair in await hass.data[DOMAIN].async_run(Database.ms_list_maps, user):
        await hass.data[DOMAIN].async_run(
            Database.ms_save_list_map, user, pair["list_id"], pair["remote_id"], pair["name"], None)
    for _ in range(2):
        await round_(hass, user)
    assert await open_here(hass, inbox) == []
    assert len(await open_here(hass, films)) == len(ids) - 2
    assert len(open_titles(graph, remote_films)) == len(ids) - 2


@pytest.mark.parametrize("kind", ["delete", "complete"])
async def test_next_occurrence_finished_before_it_pairs(hass, graph, kind):
    """Complete a repeating task, then finish its next occurrence before To Do's own one arrives."""
    graph.repeat_on_complete = True
    user, inbox, remote_inbox = await linked(hass, graph)
    bins = new_id()
    await write(hass, user, op("create", "task", bins, {
        "list_id": inbox, "title": "Bins", "due": "2099-12-08", "recurrence": "FREQ=WEEKLY;BYDAY=TU"}))
    await round_(hass, user)
    await write(hass, user, finish("complete", bins))
    next_id = mssync.next_occurrence_id(bins)
    await write(hass, user, finish(kind, next_id))
    for _ in range(4):
        await round_(hass, user)
    tasks = await hass.data[DOMAIN].async_run(Database.list_tasks, inbox)
    want = [] if kind == "delete" else ["2099-12-22"]
    assert [t["due"] for t in tasks if not t["completed_at"]] == want
    assert [t["dueDateTime"]["dateTime"][:10] for t in graph.tasks[remote_inbox].values()
            if t["status"] != "completed"] == want


async def test_create_is_not_repeated_after_a_gateway_timeout(monkeypatch):
    """A 504 can come after To Do made the task: sending it again would make two."""
    calls: list[str] = []

    class Response:
        status = 504
        headers: dict[str, str] = {"Retry-After": "1"}

        async def __aenter__(self):
            return self

        async def __aexit__(self, *exc):
            return None

        async def json(self, content_type=None):
            return {}

    class Session:
        def request(self, method, url, **kwargs):
            calls.append(method)
            return Response()

    async def no_wait(_seconds):
        return None

    monkeypatch.setattr(msgraph.asyncio, "sleep", no_wait)
    client = msgraph.GraphClient(Session(), "at", "UTC")
    for method, tries in (("POST", 1), ("GET", 4), ("PATCH", 4)):
        calls.clear()
        with pytest.raises(GraphError):
            await client.request(method, "/me/todo/lists/L1/tasks")
        assert calls == [method] * tries
