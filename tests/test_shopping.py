"""Shopping lists: the list type, item quantities, and how they travel as text."""

from __future__ import annotations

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
