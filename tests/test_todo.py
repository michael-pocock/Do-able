"""Exposed lists as HA todo entities."""

from __future__ import annotations

from homeassistant.core import HomeAssistant
from homeassistant.helpers import entity_registry as er

from .test_websocket import make_client, make_list, make_task, new_id, setup  # noqa: F401


def _entity_id(hass: HomeAssistant, list_id: str) -> str | None:
    return er.async_get(hass).async_get_entity_id("todo", "doable", f"doable_{list_id}")


async def _expose(anna, ben, list_id):
    await anna.ok("doable/share", list_id=list_id, user_ids=[ben.user.id])


async def test_entity_appears_when_shared_and_tracks_tasks(hass, setup, make_client):  # noqa: F811
    anna = await make_client("Anna")
    ben = await make_client("Ben")
    list_id = await make_list(anna)
    await make_task(anna, list_id)
    await hass.async_block_till_done()
    assert _entity_id(hass, list_id) is None  # single-owner lists stay private

    await _expose(anna, ben, list_id)
    await hass.async_block_till_done()
    entity_id = _entity_id(hass, list_id)
    assert entity_id
    assert hass.states.get(entity_id).state == "1"

    await make_task(anna, list_id, "Bread")
    await hass.async_block_till_done()
    assert hass.states.get(entity_id).state == "2"


async def test_todo_actions(hass, setup, make_client):  # noqa: F811
    anna = await make_client("Anna")
    ben = await make_client("Ben")
    list_id = await make_list(anna)
    await _expose(anna, ben, list_id)
    await hass.async_block_till_done()
    entity_id = _entity_id(hass, list_id)

    await hass.services.async_call(
        "todo", "add_item", {"item": "Eggs", "due_date": "2026-12-08", "description": "free range"},
        target={"entity_id": entity_id}, blocking=True,
    )
    await hass.async_block_till_done()
    items = await hass.services.async_call(
        "todo", "get_items", {}, target={"entity_id": entity_id}, blocking=True, return_response=True
    )
    (item,) = items[entity_id]["items"]
    assert item["summary"] == "Eggs"
    assert item["due"] == "2026-12-08"
    assert item["description"] == "free range"

    await hass.services.async_call(
        "todo", "update_item", {"item": "Eggs", "status": "completed"},
        target={"entity_id": entity_id}, blocking=True,
    )
    await hass.async_block_till_done()
    assert hass.states.get(entity_id).state == "0"

    # The change reaches the app through doable/changes too.
    boot = await anna.ok("doable/bootstrap")
    eggs = next(t for t in boot["tasks"] if t["title"] == "Eggs")
    assert eggs["completed_at"] is not None

    await hass.services.async_call(
        "todo", "remove_item", {"item": "Eggs"}, target={"entity_id": entity_id}, blocking=True
    )
    await hass.async_block_till_done()
    items = await hass.services.async_call(
        "todo", "get_items", {}, target={"entity_id": entity_id}, blocking=True, return_response=True
    )
    assert items[entity_id]["items"] == []


async def test_entity_removed_when_list_deleted(hass, setup, make_client):  # noqa: F811
    anna = await make_client("Anna")
    ben = await make_client("Ben")
    list_id = await make_list(anna)
    await _expose(anna, ben, list_id)
    await hass.async_block_till_done()
    entity_id = _entity_id(hass, list_id)
    assert hass.states.get(entity_id) is not None
    await anna.mutate({"op": "delete", "entity": "list", "id": list_id})
    await hass.async_block_till_done()
    assert hass.states.get(entity_id) is None


async def test_entity_follows_rename(hass, setup, make_client):  # noqa: F811
    anna = await make_client("Anna")
    ben = await make_client("Ben")
    list_id = await make_list(anna)
    await _expose(anna, ben, list_id)
    await hass.async_block_till_done()
    entity_id = _entity_id(hass, list_id)
    await anna.mutate({"op": "update", "entity": "list", "id": list_id, "values": {"name": "Food"}})
    await hass.async_block_till_done()
    assert hass.states.get(entity_id).attributes["friendly_name"] == "Food"


async def test_new_items_on_top_and_starred_first(hass, setup, make_client):  # noqa: F811
    anna = await make_client("Anna")
    ben = await make_client("Ben")
    list_id = await make_list(anna)
    for title, position, important in (("Bread", "V", True), ("Milk", "W", False)):
        (res,) = await anna.mutate({
            "op": "create", "entity": "task", "id": new_id(),
            "values": {"list_id": list_id, "title": title, "position": position, "important": important},
        })
        assert res["status"] == "applied", res
    await _expose(anna, ben, list_id)
    await hass.async_block_till_done()
    entity_id = _entity_id(hass, list_id)

    await hass.services.async_call("todo", "add_item", {"item": "Eggs"}, target={"entity_id": entity_id}, blocking=True)
    await hass.async_block_till_done()
    boot = await anna.ok("doable/bootstrap")
    position = {t["title"]: t["position"] for t in boot["tasks"]}
    assert position["Eggs"] < position["Bread"]  # added on top
    items = await hass.services.async_call(
        "todo", "get_items", {}, target={"entity_id": entity_id}, blocking=True, return_response=True
    )
    # Starred first, then the rest with the newest on top.
    assert [i["summary"] for i in items[entity_id]["items"]] == ["Bread", "Eggs", "Milk"]
