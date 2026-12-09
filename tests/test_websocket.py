"""Websocket commands, run inside a test Home Assistant."""

from __future__ import annotations

from datetime import timedelta
from typing import Any

import pytest
from pytest_homeassistant_custom_component.common import MockConfigEntry

from homeassistant.core import HomeAssistant

from custom_components.doable.const import DOMAIN
from custom_components.doable.db import Database

from .conftest import new_id

CLIENT = "https://example.invalid/"


@pytest.fixture
async def setup(hass: HomeAssistant):
    entry = MockConfigEntry(domain=DOMAIN, title="Do-able")
    entry.add_to_hass(hass)
    assert await hass.config_entries.async_setup(entry.entry_id)
    await hass.async_block_till_done()
    return entry


class Client:
    """A websocket client for one HA user."""

    def __init__(self, ws, user) -> None:
        self.ws = ws
        self.user = user

    async def call(self, type_: str, **data: Any) -> dict[str, Any]:
        await self.ws.send_json_auto_id({"type": type_, **data})
        return await self.ws.receive_json()

    async def ok(self, type_: str, **data: Any) -> Any:
        msg = await self.call(type_, **data)
        assert msg["success"], msg
        return msg["result"]

    async def mutate(self, *ops: dict[str, Any]) -> list[dict[str, Any]]:
        result = await self.ok("doable/mutate", client_id=new_id(), ops=list(ops))
        return result["results"]


@pytest.fixture
async def make_client(hass, hass_ws_client):
    async def make(name: str) -> Client:
        user = await hass.auth.async_create_user(name)
        refresh = await hass.auth.async_create_refresh_token(user, CLIENT)
        token = hass.auth.async_create_access_token(refresh)
        return Client(await hass_ws_client(hass, access_token=token), user)

    return make


async def make_list(client: Client, name="Groceries") -> str:
    list_id = new_id()
    (res,) = await client.mutate({"op": "create", "entity": "list", "id": list_id, "values": {"name": name}})
    assert res["status"] == "applied"
    return list_id


async def make_task(client: Client, list_id: str, title="Milk") -> str:
    task_id = new_id()
    (res,) = await client.mutate(
        {"op": "create", "entity": "task", "id": task_id, "values": {"list_id": list_id, "title": title}}
    )
    assert res["status"] == "applied", res
    return task_id


async def test_bootstrap(hass, setup, make_client):
    anna = await make_client("Anna")
    boot = await anna.ok("doable/bootstrap")
    assert [lst["name"] for lst in boot["lists"]] == ["Tasks"]
    assert boot["rev"] >= 1


async def test_changes_and_mutate(hass, setup, make_client):
    anna = await make_client("Anna")
    rev = (await anna.ok("doable/bootstrap"))["rev"]
    list_id = await make_list(anna)
    task_id = await make_task(anna, list_id)
    changes = await anna.ok("doable/changes", since_rev=rev)
    assert {t["id"] for t in changes["tasks"]} == {task_id}
    assert list_id in {lst["id"] for lst in changes["lists"]}


async def test_mutate_conflict_reply(hass, setup, make_client):
    anna = await make_client("Anna")
    list_id = await make_list(anna)
    task_id = await make_task(anna, list_id)
    await anna.mutate({"op": "update", "entity": "task", "id": task_id, "values": {"title": "A"}, "base": {"title": "Milk"}})
    (res,) = await anna.mutate(
        {"op": "update", "entity": "task", "id": task_id, "values": {"title": "B"}, "base": {"title": "Milk"}}
    )
    assert res["status"] == "conflict"
    assert res["current"]["title"] == "A"


async def test_mutate_rejects_bad_shape(hass, setup, make_client):
    anna = await make_client("Anna")
    msg = await anna.call("doable/mutate", client_id=new_id(), ops=[{"op": "drop", "entity": "task", "id": new_id()}])
    assert not msg["success"]
    assert msg["error"]["code"] == "invalid_format"


async def test_users_lists_people_only(hass, setup, make_client):
    anna = await make_client("Anna")
    await make_client("Ben")
    await hass.auth.async_create_system_user("Robot")
    users = (await anna.ok("doable/users"))["users"]
    names = [u["name"] for u in users]
    assert "Anna" in names and "Ben" in names
    assert "Robot" not in names


async def test_share_and_cross_user(hass, setup, make_client):
    anna = await make_client("Anna")
    ben = await make_client("Ben")
    eve = await make_client("Eve")
    for c in (anna, ben, eve):
        await c.ok("doable/bootstrap")
    list_id = await make_list(anna)
    task_id = await make_task(anna, list_id)
    ben_rev = (await ben.ok("doable/bootstrap"))["rev"]

    # Eve, not a member, can do nothing with the list.
    msg = await eve.call("doable/share", list_id=list_id, user_ids=[eve.user.id])
    assert msg["error"]["code"] == "not_found"
    (res,) = await eve.mutate({"op": "update", "entity": "task", "id": task_id, "values": {"title": "x"}})
    assert res["error"] == "not_found"
    eve_boot = await eve.ok("doable/bootstrap")
    assert list_id not in {lst["id"] for lst in eve_boot["lists"]}
    assert eve_boot["tasks"] == []
    eve_changes = await eve.ok("doable/changes", since_rev=0)
    assert task_id not in {t["id"] for t in eve_changes["tasks"]}

    # Unknown user ids are refused.
    msg = await anna.call("doable/share", list_id=list_id, user_ids=["not-a-user"])
    assert msg["error"]["code"] == "unknown_user"

    result = await anna.ok("doable/share", list_id=list_id, user_ids=[ben.user.id])
    assert {m["user_id"] for m in result["members"]} == {anna.user.id, ben.user.id}
    changes = await ben.ok("doable/changes", since_rev=ben_rev)
    assert [t["id"] for t in changes["tasks"]] == [task_id]

    # Ben, a member, cannot change membership.
    msg = await ben.call("doable/share", list_id=list_id, user_ids=[eve.user.id])
    assert msg["error"]["code"] == "not_owner"


async def test_settings(hass, setup, make_client):
    anna = await make_client("Anna")
    ben = await make_client("Ben")
    result = await anna.ok("doable/settings", values={"add_on_top": True})
    assert result["settings"] == {"add_on_top": True}
    assert (await anna.ok("doable/settings"))["settings"] == {"add_on_top": True}
    assert (await ben.ok("doable/settings"))["settings"] == {}
    msg = await anna.call("doable/settings", values={"Bad Key": 1})
    assert msg["error"]["code"] == "invalid_key"


async def test_subscribe_filters_by_membership(hass, setup, make_client):
    anna = await make_client("Anna")
    ben = await make_client("Ben")
    eve = await make_client("Eve")
    for c in (anna, ben, eve):
        await c.ok("doable/bootstrap")
    list_id = await make_list(anna)

    ben_sub = await ben.ok("doable/subscribe")
    eve_sub = await eve.ok("doable/subscribe")
    assert "rev" in ben_sub and "rev" in eve_sub

    await anna.ok("doable/share", list_id=list_id, user_ids=[ben.user.id])
    event = await ben.ws.receive_json()
    assert event["type"] == "event"
    assert list_id in {lst["id"] for lst in event["event"]["lists"]}

    task_id = await make_task(anna, list_id, "Bread")
    event = await ben.ws.receive_json()
    assert [t["id"] for t in event["event"]["tasks"]] == [task_id]

    # Remove Ben: he gets one revoked event.
    await anna.ok("doable/share", list_id=list_id, user_ids=[])
    event = await ben.ws.receive_json()
    assert event["event"]["revoked"] == [list_id]

    # Eve got nothing at all: her next message is the reply to her own call.
    reply = await eve.call("doable/settings")
    assert reply["type"] == "result"


async def test_subscribe_catch_up(hass, setup, make_client):
    anna = await make_client("Anna")
    rev = (await anna.ok("doable/bootstrap"))["rev"]
    list_id = await make_list(anna)
    await anna.ok("doable/subscribe", since_rev=rev)
    event = await anna.ws.receive_json()
    assert list_id in {lst["id"] for lst in event["event"]["lists"]}


async def test_unload(hass, setup):
    assert await hass.config_entries.async_unload(setup.entry_id)
    assert DOMAIN not in hass.data


async def test_groups_over_websocket(hass, setup, make_client):
    anna = await make_client("Anna")
    ben = await make_client("Ben")
    group = new_id()
    (res,) = await anna.mutate({"op": "create", "entity": "group", "id": group, "values": {"name": "Shopping"}})
    assert res["status"] == "applied"
    assert [g["name"] for g in (await anna.ok("doable/bootstrap"))["groups"]] == ["Shopping"]
    assert (await ben.ok("doable/bootstrap"))["groups"] == []
    (res,) = await ben.mutate({"op": "update", "entity": "group", "id": group, "values": {"name": "x"}})
    assert res["error"] == "not_found"


async def test_leave_list(hass, setup, make_client):
    anna = await make_client("Anna")
    ben = await make_client("Ben")
    eve = await make_client("Eve")
    for c in (anna, ben, eve):
        await c.ok("doable/bootstrap")
    list_id = await make_list(anna)
    await anna.ok("doable/share", list_id=list_id, user_ids=[ben.user.id])

    # A stranger cannot leave (or learn about) the list; the owner cannot leave it.
    msg = await eve.call("doable/leave", list_id=list_id)
    assert msg["error"]["code"] == "not_found"
    msg = await anna.call("doable/leave", list_id=list_id)
    assert msg["error"]["code"] == "owner"

    rev = (await ben.ok("doable/bootstrap"))["rev"]
    await ben.ok("doable/leave", list_id=list_id)
    changes = await ben.ok("doable/changes", since_rev=rev)
    assert changes["revoked"] == [list_id]
    boot = await ben.ok("doable/bootstrap")
    assert list_id not in {lst["id"] for lst in boot["lists"]}
    members = (await anna.ok("doable/bootstrap"))["members"]
    assert ben.user.id not in {m["user_id"] for m in members if m["list_id"] == list_id}


async def test_recycle_bin(hass, setup, make_client):
    anna = await make_client("Anna")
    ben = await make_client("Ben")
    eve = await make_client("Eve")
    for c in (anna, ben, eve):
        await c.ok("doable/bootstrap")
    list_id = await make_list(anna)
    await anna.ok("doable/share", list_id=list_id, user_ids=[ben.user.id])
    milk, eggs = await make_task(anna, list_id, "Milk"), await make_task(anna, list_id, "Eggs")
    step_id = new_id()
    await anna.mutate({"op": "create", "entity": "step", "id": step_id, "values": {"task_id": milk, "title": "Oat"}})
    await anna.mutate({"op": "delete", "entity": "task", "id": eggs, "values": {}})
    await ben.mutate({"op": "delete", "entity": "task", "id": milk, "values": {}})

    # Members see the bin, newest first, with who deleted what; a stranger learns nothing.
    for client in (anna, ben):
        bin_ = (await client.ok("doable/deleted_tasks", list_id=list_id))["tasks"]
        assert [(t["title"], t["deleted_by"]) for t in bin_] == [("Milk", ben.user.id), ("Eggs", anna.user.id)]
        assert bin_[0]["steps_total"] == 1 and bin_[0]["deleted_at"]
    msg = await eve.call("doable/deleted_tasks", list_id=list_id)
    assert msg["error"]["code"] == "not_found"
    (res,) = await eve.mutate({"op": "restore", "entity": "task", "id": milk, "values": {}})
    assert res["status"] == "error"

    # Restoring brings the task back with its steps, even to a phone set up after the delete.
    rev = (await ben.ok("doable/bootstrap"))["rev"]
    (res,) = await anna.mutate({"op": "restore", "entity": "task", "id": milk, "values": {}})
    assert res["status"] == "applied"
    changes = await ben.ok("doable/changes", since_rev=rev)
    assert [(t["id"], t["deleted"]) for t in changes["tasks"]] == [(milk, False)]
    assert [s["id"] for s in changes["steps"]] == [step_id]
    bin_ = (await anna.ok("doable/deleted_tasks", list_id=list_id))["tasks"]
    assert [t["title"] for t in bin_] == ["Eggs"]


async def test_default_sharing_for_new_lists(hass, setup, make_client):
    anna = await make_client("Anna")
    ben = await make_client("Ben")
    eve = await make_client("Eve")
    await anna.ok("doable/settings", values={"default_share": True, "default_share_users": [ben.user.id, "not-a-person", anna.user.id]})

    # A new list of Anna's goes to Ben at once; unknown ids and Anna herself are skipped.
    list_id = await make_list(anna)
    boot = await ben.ok("doable/bootstrap")
    assert list_id in {lst["id"] for lst in boot["lists"]}
    members = {m["user_id"] for m in boot["members"] if m["list_id"] == list_id}
    assert members == {anna.user.id, ben.user.id}
    assert list_id not in {lst["id"] for lst in (await eve.ok("doable/bootstrap"))["lists"]}

    # Anna's setting never shares lists other people make.
    eve_list = await make_list(eve, "Eve's")
    assert eve_list not in {lst["id"] for lst in (await ben.ok("doable/bootstrap"))["lists"]}

    # Switched off: new lists stay private, the people chosen are kept for next time.
    await anna.ok("doable/settings", values={"default_share": False})
    private = await make_list(anna, "Private")
    assert private not in {lst["id"] for lst in (await ben.ok("doable/bootstrap"))["lists"]}
    assert (await anna.ok("doable/settings"))["settings"]["default_share_users"][0] == ben.user.id


async def test_assign_only_to_members_and_cleared_on_leave(hass, setup, make_client):
    anna = await make_client("Anna")
    ben = await make_client("Ben")
    eve = await make_client("Eve")
    list_id = await make_list(anna)
    await anna.ok("doable/share", list_id=list_id, user_ids=[ben.user.id])
    task_id = await make_task(anna, list_id)

    # Eve isn't a member: she can't be assigned (and can't assign either).
    (res,) = await anna.mutate({"op": "update", "entity": "task", "id": task_id, "values": {"assignee": eve.user.id}})
    assert res["status"] == "error" and res["error"] == "invalid_value"
    (res,) = await eve.mutate({"op": "update", "entity": "task", "id": task_id, "values": {"assignee": eve.user.id}})
    assert res["status"] == "error" and res["error"] == "not_found"

    (res,) = await anna.mutate({"op": "update", "entity": "task", "id": task_id, "values": {"assignee": ben.user.id}})
    assert res["status"] == "applied"
    # Moving it to a list Ben can't see takes the assignment away.
    private = await make_list(anna, "Private")
    (res,) = await anna.mutate({"op": "update", "entity": "task", "id": task_id, "values": {"list_id": private}})
    assert res["status"] == "applied"
    task = (await hass.data[DOMAIN].async_run(Database.get_task, task_id))
    assert task["assignee"] is None

    # Leaving a list clears one's assignments in it.
    other = await make_task(anna, list_id, "Bread")
    await anna.mutate({"op": "update", "entity": "task", "id": other, "values": {"assignee": ben.user.id}})
    await ben.ok("doable/leave", list_id=list_id)
    assert (await hass.data[DOMAIN].async_run(Database.get_task, other))["assignee"] is None


async def test_shared_activity_notifications(hass, setup, make_client, monkeypatch):
    from custom_components.doable import notify

    anna = await make_client("Anna")
    ben = await make_client("Ben")
    eve = await make_client("Eve")
    sent: list[tuple[str, dict]] = []

    async def fake_notify(call):
        sent.append((call.service, dict(call.data)))

    hass.services.async_register("notify", "mobile_app_bens_phone", fake_notify)
    hass.services.async_register("notify", "mobile_app_eves_phone", fake_notify)
    monkeypatch.setattr(
        notify, "phones",
        lambda hass_, uid: {ben.user.id: ["mobile_app_bens_phone"], eve.user.id: ["mobile_app_eves_phone"]}.get(uid, []),
    )
    monkeypatch.setattr(notify, "GATHER_SECONDS", 0)

    list_id = await make_list(anna)
    await anna.ok("doable/share", list_id=list_id, user_ids=[ben.user.id])
    milk = await make_task(anna, list_id, "Milk")
    eggs = await make_task(anna, list_id, "Eggs")

    await anna.mutate({"op": "update", "entity": "task", "id": milk, "values": {"assignee": ben.user.id}})
    await hass.async_block_till_done(wait_background_tasks=True)
    assert [(s, d["title"], d["message"]) for s, d in sent] == [
        ("mobile_app_bens_phone", "Anna assigned you a task", "Milk (in Groceries)")
    ]
    assert sent[0][1]["data"]["clickAction"] == f"intent://task/{milk}#Intent;scheme=doable;package=com.michaelp.doable;end"

    # Anna ticks off two: Ben (a member) hears once; Eve (not a member) and Anna never do.
    sent.clear()
    await anna.mutate(
        {"op": "update", "entity": "task", "id": milk, "values": {"completed_at": "2026-12-08T10:00:00+00:00"}},
        {"op": "update", "entity": "task", "id": eggs, "values": {"completed_at": "2026-12-08T10:00:00+00:00"}},
    )
    await hass.async_block_till_done(wait_background_tasks=True)
    from pytest_homeassistant_custom_component.common import async_fire_time_changed
    from homeassistant.util import dt as dt_util

    async_fire_time_changed(hass, dt_util.utcnow() + timedelta(seconds=1))
    await hass.async_block_till_done(wait_background_tasks=True)
    assert [(s, d["title"]) for s, d in sent] == [("mobile_app_bens_phone", "Anna completed 2 tasks in Groceries")]

    # Ben switches completion notifications off.
    sent.clear()
    await ben.ok("doable/settings", values={"notify_completed": False})
    bread = await make_task(anna, list_id, "Bread")
    await anna.mutate({"op": "update", "entity": "task", "id": bread, "values": {"completed_at": "2026-12-08T11:00:00+00:00"}})
    async_fire_time_changed(hass, dt_util.utcnow() + timedelta(seconds=2))
    await hass.async_block_till_done(wait_background_tasks=True)
    assert sent == []


async def test_share_with_a_switched_off_member(hass, setup, make_client):
    """A member whose HA account is switched off doesn't block other sharing changes."""
    anna = await make_client("Anna")
    ben = await hass.auth.async_create_user("Ben")  # no connection: switching off would close it
    eve = await make_client("Eve")
    list_id = await make_list(anna)
    await anna.ok("doable/share", list_id=list_id, user_ids=[ben.id])
    await hass.auth.async_deactivate_user(ben)

    result = await anna.ok("doable/share", list_id=list_id, user_ids=[ben.id, eve.user.id])
    assert {m["user_id"] for m in result["members"]} == {anna.user.id, ben.id, eve.user.id}
    # Adding a switched-off person who isn't on the list is still refused...
    other = await hass.auth.async_create_user("Old")
    await hass.auth.async_deactivate_user(other)
    msg = await anna.call("doable/share", list_id=list_id, user_ids=[eve.user.id, other.id])
    assert msg["error"]["code"] == "unknown_user"
    # ...and someone else's list stays out of reach.
    eve_list = await make_list(eve)
    msg = await anna.call("doable/share", list_id=eve_list, user_ids=[anna.user.id])
    assert msg["error"]["code"] == "not_found"
    result = await anna.ok("doable/share", list_id=list_id, user_ids=[eve.user.id])
    assert {m["user_id"] for m in result["members"]} == {anna.user.id, eve.user.id}


async def test_each_write_announces_only_its_own_lists(hass, setup):
    """The store empties a write's touched lists first, so no write repeats an earlier one's."""
    from homeassistant.helpers.dispatcher import async_dispatcher_connect

    from custom_components.doable.const import SIGNAL_CHANGED

    store = hass.data[DOMAIN]
    seen: list[set[str]] = []
    async_dispatcher_connect(hass, SIGNAL_CHANGED, seen.append)
    anna = (await hass.auth.async_create_user("Anna")).id
    ben = (await hass.auth.async_create_user("Ben")).id
    list_id = new_id()
    await store.async_write(
        Database.mutate, anna, new_id(), [{"op": "create", "entity": "list", "id": list_id, "values": {"name": "Shop"}}]
    )
    inbox = await store.async_write(Database.ensure_inbox, ben)
    await hass.async_block_till_done()
    assert seen == [{list_id}, {inbox}]
