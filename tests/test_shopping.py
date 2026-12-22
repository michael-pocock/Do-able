"""Shopping lists: the list type, item quantities, and how they travel as text."""

from __future__ import annotations

import json
from pathlib import Path

import pytest
from homeassistant.helpers import entity_registry as er

from custom_components.doable import quantity

from .conftest import new_id
from .test_websocket import make_client, setup  # noqa: F401


def test_quantity_text():
    assert quantity.join("Milk", "16 oz") == "Milk (16 oz)"
    assert quantity.join("Milk", None) == "Milk"
    assert quantity.split("Milk (16 oz)") == ("Milk", "16 oz")
    assert quantity.split("Milk(2)") == ("Milk", "2")
    assert quantity.split("Call (Mum) back") == ("Call (Mum) back", None)
    assert quantity.split("Milk") == ("Milk", None)
    assert quantity.split("(2)") == ("(2)", None)


@pytest.mark.parametrize(
    ("text", "name", "amount"), json.loads(Path(__file__).with_name("shopping_entry_cases.json").read_text(encoding="utf-8"))
)
def test_reads_typed_quantities(text, name, amount):
    """The app's parser is tested with the same examples (ShoppingEntryTest.kt)."""
    assert quantity.parse(text) == (name, amount)


async def test_shopping_list_and_quantities(hass, setup, make_client):  # noqa: F811
    anna = await make_client("Anna")
    eve = await make_client("Eve")
    boot = await anna.ok("doable/bootstrap")
    inbox = boot["lists"][0]
    assert inbox["kind"] == "tasks"
    shop = new_id()
    milk = new_id()
    res = await anna.mutate(
        {"op": "create", "entity": "list", "id": shop, "values": {"name": "Aldi", "kind": "shopping"}},
        {"op": "create", "entity": "task", "id": milk, "values": {"list_id": shop, "title": "Milk", "quantity": " 16 oz "}},
    )
    assert [r["status"] for r in res] == ["applied", "applied"]
    boot = await anna.ok("doable/bootstrap")
    assert next(lst for lst in boot["lists"] if lst["id"] == shop)["kind"] == "shopping"
    assert next(t for t in boot["tasks"] if t["id"] == milk)["quantity"] == "16 oz"

    (res,) = await anna.mutate({"op": "update", "entity": "task", "id": milk, "values": {"quantity": "2"}, "base": {"quantity": "16 oz"}})
    assert res["status"] == "applied"
    (res,) = await anna.mutate({"op": "update", "entity": "task", "id": milk, "values": {"quantity": "x" * 33}})
    assert res["error"] == "invalid_value"
    (res,) = await anna.mutate({"op": "update", "entity": "list", "id": shop, "values": {"kind": "groceries"}})
    assert res["error"] == "invalid_value"
    (res,) = await anna.mutate({"op": "update", "entity": "list", "id": inbox["id"], "values": {"kind": "shopping"}})
    assert res["error"] == "inbox"
    (res,) = await anna.mutate({"op": "update", "entity": "list", "id": shop, "values": {"kind": "tasks"}, "base": {"kind": "shopping"}})
    assert res["status"] == "applied"

    # Someone else can't change the type or quantities of Anna's list.
    (res,) = await eve.mutate({"op": "update", "entity": "list", "id": shop, "values": {"kind": "shopping"}})
    assert res["error"] == "not_found"
    (res,) = await eve.mutate({"op": "update", "entity": "task", "id": milk, "values": {"quantity": "9"}})
    assert res["error"] == "not_found"


async def test_shopping_entity_shows_quantity(hass, setup, make_client):  # noqa: F811
    anna = await make_client("Anna")
    ben = await make_client("Ben")
    shop = new_id()
    await anna.mutate(
        {"op": "create", "entity": "list", "id": shop, "values": {"name": "Aldi", "kind": "shopping"}},
        {"op": "create", "entity": "task", "id": new_id(), "values": {"list_id": shop, "title": "Milk", "quantity": "2"}},
    )
    await anna.ok("doable/share", list_id=shop, user_ids=[ben.user.id])
    await hass.async_block_till_done()
    entity_id = er.async_get(hass).async_get_entity_id("todo", "doable", f"doable_{shop}")
    await hass.services.async_call("todo", "add_item", {"item": "Eggs (12)"}, target={"entity_id": entity_id}, blocking=True)
    await hass.async_block_till_done()
    items = await hass.services.async_call(
        "todo", "get_items", {}, target={"entity_id": entity_id}, blocking=True, return_response=True
    )
    assert sorted(i["summary"] for i in items[entity_id]["items"]) == ["Eggs (12)", "Milk (2)"]
    boot = await anna.ok("doable/bootstrap")
    eggs = next(t for t in boot["tasks"] if t["title"] == "Eggs")
    assert eggs["quantity"] == "12"

    # Typed or spoken the ordinary way, and a new count by renaming.
    for text in ("bread 3", "two butter"):
        await hass.services.async_call("todo", "add_item", {"item": text}, target={"entity_id": entity_id}, blocking=True)
    await hass.services.async_call(
        "todo", "update_item", {"item": "Eggs (12)", "rename": "Eggs 6"}, target={"entity_id": entity_id}, blocking=True
    )
    await hass.async_block_till_done()
    boot = await anna.ok("doable/bootstrap")
    assert {t["title"]: t["quantity"] for t in boot["tasks"] if t["list_id"] == shop} == {
        "Milk": "2", "Eggs": "6", "bread": "3", "butter": "2",
    }


async def test_remove_duplicate_completed_items(hass, setup, make_client):  # noqa: F811
    anna = await make_client("Anna")
    eve = await make_client("Eve")
    shop = new_id()
    await anna.mutate({"op": "create", "entity": "list", "id": shop, "values": {"name": "Aldi", "kind": "shopping"}})

    def item(title, done_at=None, quantity=None):
        values = {"list_id": shop, "title": title}
        if done_at:
            values["completed_at"] = done_at
        if quantity:
            values["quantity"] = quantity
        task_id = new_id()
        return task_id, {"op": "create", "entity": "task", "id": task_id, "values": values}

    old, op1 = item("Milk", "2026-12-01T10:00:00+00:00", "2")
    newer, op2 = item(" milk ", "2026-12-05T10:00:00+00:00", "1")
    open_milk, op3 = item("Milk")
    bread, op4 = item("Bread", "2026-12-02T10:00:00+00:00")
    await anna.mutate(op1, op2, op3, op4)

    async def live():
        boot = await anna.ok("doable/bootstrap")
        return {t["id"] for t in boot["tasks"] if t["list_id"] == shop}

    assert await live() == {old, newer, open_milk, bread}  # off by default: nothing combined

    # Someone else can't switch it on for Anna's list.
    (res,) = await eve.mutate({"op": "update", "entity": "list", "id": shop, "values": {"dedup_done": True}})
    assert res["error"] == "not_found"

    # Switched on: the latest completed Milk stays, whatever its quantity; open items are untouched.
    (res,) = await anna.mutate({"op": "update", "entity": "list", "id": shop, "values": {"dedup_done": True}, "base": {"dedup_done": False}})
    assert res["status"] == "applied"
    assert await live() == {newer, open_milk, bread}

    # Ticking another Milk keeps that one and removes the older completed one (to the recycle bin).
    await anna.mutate({"op": "update", "entity": "task", "id": open_milk, "values": {"completed_at": "2026-12-06T10:00:00+00:00"}})
    assert await live() == {open_milk, bread}
    binned = await anna.ok("doable/deleted_tasks", list_id=shop)
    assert {t["id"] for t in binned["tasks"]} >= {old, newer}


async def test_entity_updates_keep_title_and_quantity(hass, setup, make_client):  # noqa: F811
    """Ticking items in HA never moves a quantity into the title, or a bracketed title into the quantity."""
    anna = await make_client("Anna")
    ben = await make_client("Ben")
    tasks_list, shop = new_id(), new_id()
    await anna.mutate(
        {"op": "create", "entity": "list", "id": tasks_list, "values": {"name": "Jobs"}},
        {"op": "create", "entity": "task", "id": new_id(), "values": {"list_id": tasks_list, "title": "Paint", "quantity": "2 l"}},
        {"op": "create", "entity": "list", "id": shop, "values": {"name": "Aldi", "kind": "shopping"}},
        {"op": "create", "entity": "task", "id": new_id(), "values": {"list_id": shop, "title": "Bread (wholemeal)"}},
    )
    for list_id in (tasks_list, shop):
        await anna.ok("doable/share", list_id=list_id, user_ids=[ben.user.id])
    await hass.async_block_till_done()
    registry = er.async_get(hass)
    for list_id, summary in ((tasks_list, "Paint (2 l)"), (shop, "Bread (wholemeal)")):
        entity_id = registry.async_get_entity_id("todo", "doable", f"doable_{list_id}")
        await hass.services.async_call(
            "todo", "update_item", {"item": summary, "status": "completed"}, target={"entity_id": entity_id}, blocking=True
        )
    await hass.async_block_till_done()
    boot = await anna.ok("doable/bootstrap")
    paint = next(t for t in boot["tasks"] if t["list_id"] == tasks_list)
    bread = next(t for t in boot["tasks"] if t["list_id"] == shop)
    assert (paint["title"], paint["quantity"]) == ("Paint", "2 l") and paint["completed_at"]
    assert (bread["title"], bread["quantity"]) == ("Bread (wholemeal)", None) and bread["completed_at"]

    # A rename in HA still reads the quantity back out.
    entity_id = registry.async_get_entity_id("todo", "doable", f"doable_{tasks_list}")
    await hass.services.async_call(
        "todo", "update_item", {"item": "Paint (2 l)", "rename": "Primer (1 l)"}, target={"entity_id": entity_id}, blocking=True
    )
    await hass.async_block_till_done()
    boot = await anna.ok("doable/bootstrap")
    paint = next(t for t in boot["tasks"] if t["list_id"] == tasks_list)
    assert (paint["title"], paint["quantity"]) == ("Primer", "1 l")
