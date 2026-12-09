"""Storage, sync, permissions and conflict rules, without Home Assistant."""

from __future__ import annotations

from datetime import UTC, datetime, timedelta
import sqlite3

from custom_components.doable.db import Database, next_occurrence_id

from .conftest import new_id

ANNA = "user-anna"
BEN = "user-ben"
EVE = "user-eve"


def op(entity, kind, obj_id, values=None, base=None):
    out = {"op": kind, "entity": entity, "id": obj_id}
    if values is not None:
        out["values"] = values
    if base is not None:
        out["base"] = base
    return out


def run(db: Database, user, *ops):
    result = db.mutate(user, new_id(), list(ops))
    return result["results"] if len(ops) > 1 else result["results"][0]


def make_list(db, user=ANNA, name="Groceries"):
    list_id = new_id()
    assert run(db, user, op("list", "create", list_id, {"name": name}))["status"] == "applied"
    return list_id


def make_task(db, list_id, user=ANNA, **values):
    task_id = new_id()
    res = run(db, user, op("task", "create", task_id, {"list_id": list_id, "title": "Milk", **values}))
    assert res["status"] == "applied", res
    return task_id


# -- schema -----------------------------------------------------------------


def test_schema_and_reopen(tmp_path):
    path = str(tmp_path / "x.db")
    first = Database(path)
    list_id = make_list(first)
    first.close()
    second = Database(path)
    assert second.get_list(list_id)["name"] == "Groceries"
    assert second.conn.execute("PRAGMA journal_mode").fetchone()[0] == "wal"
    second.close()


def test_inbox_created_once(db):
    first = db.bootstrap(ANNA)
    second = db.bootstrap(ANNA)
    inbox = [lst for lst in first["lists"] if lst["inbox_of"] == ANNA]
    assert len(inbox) == 1
    assert inbox[0]["name"] == "Tasks"
    assert [lst["id"] for lst in second["lists"]] == [inbox[0]["id"]]


def test_inbox_cannot_be_deleted_or_shared(db):
    inbox = db.bootstrap(ANNA)["lists"][0]["id"]
    assert run(db, ANNA, op("list", "delete", inbox))["error"] == "inbox"
    try:
        db.share(ANNA, inbox, [BEN])
        raise AssertionError("share should fail")
    except Exception as err:  # noqa: BLE001
        assert getattr(err, "code", None) == "inbox"


# -- idempotency ------------------------------------------------------------


def test_same_client_id_applied_once(db):
    list_id = make_list(db)
    client_id = new_id()
    ops = [op("task", "create", new_id(), {"list_id": list_id, "title": "Eggs"})]
    first = db.mutate(ANNA, client_id, ops)
    rev = db.rev
    again = db.mutate(ANNA, client_id, ops)
    assert again["duplicate"] is True
    assert again["results"] == first["results"]
    assert db.rev == rev


def test_client_id_is_per_user(db):
    """Another user reusing a client id does not get the first user's result."""
    a_list = make_list(db)
    b_list = make_list(db, BEN)
    client_id = new_id()
    db.mutate(ANNA, client_id, [op("task", "create", new_id(), {"list_id": a_list, "title": "x"})])
    res = db.mutate(BEN, client_id, [op("task", "create", new_id(), {"list_id": b_list, "title": "y"})])
    assert "duplicate" not in res
    assert res["results"][0]["status"] == "applied"


def test_failed_op_does_not_block_others(db):
    list_id = make_list(db)
    good, bad = new_id(), new_id()
    results = run(
        db,
        ANNA,
        op("task", "create", bad, {"list_id": list_id, "title": "x", "due": "not a date"}),
        op("task", "create", good, {"list_id": list_id, "title": "ok"}),
    )
    assert results[0]["error"] == "invalid_value"
    assert results[1]["status"] == "applied"
    assert db.get_task(bad) is None


def test_unknown_field_refused(db):
    list_id = make_list(db)
    task_id = make_task(db, list_id)
    res = run(db, ANNA, op("task", "update", task_id, {"owner": "me"}))
    assert res["error"] == "unknown_field"


# -- conflict rules (PLAN.md table) -----------------------------------------


def test_different_fields_both_kept(db):
    list_id = make_list(db)
    task_id = make_task(db, list_id)
    db.share(ANNA, list_id, [BEN])
    run(db, ANNA, op("task", "update", task_id, {"title": "Oat milk"}, {"title": "Milk"}))
    res = run(db, BEN, op("task", "update", task_id, {"important": True}, {"important": False}))
    assert res["status"] == "applied"
    task = db.get_task(task_id)
    assert task["title"] == "Oat milk"
    assert task["important"] is True


def test_same_field_server_value_stays(db):
    list_id = make_list(db)
    task_id = make_task(db, list_id)
    db.share(ANNA, list_id, [BEN])
    run(db, ANNA, op("task", "update", task_id, {"title": "Oat milk"}, {"title": "Milk"}))
    res = run(
        db, BEN, op("task", "update", task_id, {"title": "Soy milk", "notes": "2 litres"}, {"title": "Milk", "notes": ""})
    )
    assert res["status"] == "conflict"
    assert res["fields"] == ["title"]
    assert res["current"]["title"] == "Oat milk"
    task = db.get_task(task_id)
    assert task["title"] == "Oat milk"
    assert task["notes"] == "2 litres"  # the other field still applied


def test_keep_mine_after_conflict(db):
    """The app's Keep mine button resends with the server value as base."""
    list_id = make_list(db)
    task_id = make_task(db, list_id)
    run(db, ANNA, op("task", "update", task_id, {"title": "Oat milk"}, {"title": "Milk"}))
    res = run(db, ANNA, op("task", "update", task_id, {"title": "Soy milk"}, {"title": "Oat milk"}))
    assert res["status"] == "applied"


def test_steps_added_by_two_people_both_kept(db):
    list_id = make_list(db)
    task_id = make_task(db, list_id)
    db.share(ANNA, list_id, [BEN])
    s1, s2 = new_id(), new_id()
    run(db, ANNA, op("step", "create", s1, {"task_id": task_id, "title": "Shop A", "position": "a0"}))
    run(db, BEN, op("step", "create", s2, {"task_id": task_id, "title": "Shop B", "position": "a0"}))
    steps = db.bootstrap(ANNA)["steps"]
    assert {s["id"] for s in steps} == {s1, s2}


def test_done_wins(db):
    list_id = make_list(db)
    task_id = make_task(db, list_id, completed_at="2026-12-01T10:00:00+00:00")
    db.share(ANNA, list_id, [BEN])
    done_at = "2026-12-01T10:00:00+00:00"
    # Ben un-completes, while Anna (offline, saw it not done) also edits completion.
    run(db, BEN, op("task", "update", task_id, {"completed_at": None}, {"completed_at": done_at}))
    assert db.get_task(task_id)["completed_at"] is None
    res = run(
        db,
        ANNA,
        op("task", "update", task_id, {"completed_at": "2026-12-02T09:00:00+00:00"}, {"completed_at": None}),
    )
    assert res["status"] == "applied"
    # Now Ben, who still thinks it is not done but saw a different value, tries to un-complete.
    res = run(db, BEN, op("task", "update", task_id, {"completed_at": None}, {"completed_at": done_at}))
    assert res["status"] == "conflict"
    assert db.get_task(task_id)["completed_at"] is not None
    assert db.get_task(task_id)["completed_by"] == ANNA


def test_done_wins_when_both_change(db):
    list_id = make_list(db)
    task_id = make_task(db, list_id)
    db.share(ANNA, list_id, [BEN])
    run(db, ANNA, op("task", "update", task_id, {"title": "Oat milk"}, {"title": "Milk"}))
    # Ben's base for completed_at matches (None), so it simply applies.
    res = run(
        db, BEN, op("task", "update", task_id, {"completed_at": "2026-12-03T08:00:00+00:00"}, {"completed_at": None})
    )
    assert res["status"] == "applied"
    assert db.get_task(task_id)["completed_by"] == BEN


def test_edit_on_deleted_task(db):
    list_id = make_list(db)
    task_id = make_task(db, list_id)
    db.share(ANNA, list_id, [BEN])
    run(db, ANNA, op("task", "delete", task_id))
    res = run(db, BEN, op("task", "update", task_id, {"title": "x"}, {"title": "Milk"}))
    assert res["status"] == "conflict"
    assert res["reason"] == "deleted"
    assert run(db, BEN, op("task", "restore", task_id))["status"] == "applied"
    assert db.get_task(task_id)["deleted"] is False


def test_two_drags_to_same_spot(db):
    list_id = make_list(db)
    a, b, c = (make_task(db, list_id, position=p) for p in ("a0", "a1", "a2"))
    run(db, ANNA, op("task", "update", c, {"position": "a0V"}, {"position": "a2"}))
    run(db, BEN if False else ANNA, op("task", "update", b, {"position": "a0V"}, {"position": "a1"}))
    order = [t["id"] for t in db.list_tasks(list_id)]
    assert order[0] == a
    assert order[1:] == sorted([b, c])


def test_my_day_is_per_user(db):
    list_id = make_list(db)
    task_id = make_task(db, list_id)
    db.share(ANNA, list_id, [BEN])
    run(db, ANNA, op("my_day", "create", task_id, {"date": "2026-12-07"}))
    assert [r["task_id"] for r in db.bootstrap(ANNA)["my_day"]] == [task_id]
    assert db.bootstrap(BEN)["my_day"] == []
    # Ben's My Day never conflicts with Anna's.
    run(db, BEN, op("my_day", "create", task_id, {"date": "2026-12-08"}))
    assert db.bootstrap(ANNA)["my_day"][0]["date"] == "2026-12-07"


def test_reminders_are_per_user(db):
    list_id = make_list(db)
    task_id = make_task(db, list_id)
    db.share(ANNA, list_id, [BEN])
    db.bootstrap(BEN)  # creates Ben's inbox before we start counting
    since = db.rev
    run(db, ANNA, op("reminder", "create", task_id, {"remind_at": "2026-12-07T08:00:00+01:00"}))
    assert len(db.bootstrap(ANNA)["reminders"]) == 1
    assert db.bootstrap(BEN)["reminders"] == []
    assert Database.is_empty(db.changes_for(BEN, since))
    assert len(db.changes_for(ANNA, since)["reminders"]) == 1


def test_reminder_needs_offset(db):
    list_id = make_list(db)
    task_id = make_task(db, list_id)
    res = run(db, ANNA, op("reminder", "create", task_id, {"remind_at": "2026-12-07T08:00:00"}))
    assert res["error"] == "invalid_value"


# -- cross-user access ------------------------------------------------------


def test_stranger_cannot_touch_list(db):
    list_id = make_list(db)
    task_id = make_task(db, list_id)
    step_id = new_id()
    run(db, ANNA, op("step", "create", step_id, {"task_id": task_id, "title": "s"}))
    attempts = [
        op("list", "update", list_id, {"name": "mine"}),
        op("list", "delete", list_id),
        op("task", "create", new_id(), {"list_id": list_id, "title": "x"}),
        op("task", "update", task_id, {"title": "x"}),
        op("task", "delete", task_id),
        op("task", "restore", task_id),
        op("step", "create", new_id(), {"task_id": task_id, "title": "x"}),
        op("step", "update", step_id, {"title": "x"}),
        op("step", "delete", step_id),
        op("my_day", "create", task_id, {"date": "2026-12-07"}),
        op("reminder", "create", task_id, {"remind_at": "2026-12-07T08:00:00+00:00"}),
        op("list_pref", "update", list_id, {"sort": "title"}),
    ]
    for attempt in attempts:
        res = run(db, EVE, attempt)
        assert res["status"] == "error", attempt
        assert res["error"] in ("not_found", "exists"), (attempt, res)
    assert db.get_task(task_id)["title"] == "Milk"
    assert db.get_list(list_id)["name"] == "Groceries"


def test_stranger_cannot_create_with_taken_id(db):
    list_id = make_list(db)
    task_id = make_task(db, list_id)
    eve_list = make_list(db, EVE)
    res = run(db, EVE, op("task", "create", task_id, {"list_id": eve_list, "title": "x"}))
    assert res["error"] == "exists"
    res = run(db, EVE, op("list", "create", list_id, {"name": "x"}))
    assert res["error"] == "exists"


def test_stranger_cannot_move_task_into_foreign_list(db):
    a_list = make_list(db)
    eve_list = make_list(db, EVE)
    task_id = make_task(db, eve_list, user=EVE)
    res = run(db, EVE, op("task", "update", task_id, {"list_id": a_list}))
    assert res["error"] == "not_found"
    assert db.get_task(task_id)["list_id"] == eve_list


def test_stranger_sees_nothing(db):
    since = db.rev
    list_id = make_list(db)
    make_task(db, list_id)
    boot = db.bootstrap(EVE)
    assert all(lst["inbox_of"] == EVE for lst in boot["lists"])
    assert boot["tasks"] == []
    changes = db.changes_for(EVE, since)
    assert changes["lists"] == [] or all(lst["inbox_of"] == EVE for lst in changes["lists"])
    assert changes["tasks"] == []


def test_member_cannot_share_or_delete(db):
    list_id = make_list(db)
    db.share(ANNA, list_id, [BEN])
    for call in (lambda: db.share(BEN, list_id, [BEN, EVE]),):
        try:
            call()
            raise AssertionError("should be refused")
        except Exception as err:  # noqa: BLE001
            assert getattr(err, "code", None) == "not_owner"
    assert run(db, BEN, op("list", "delete", list_id))["error"] == "not_owner"


def test_member_cannot_change_ha_entity(db):
    """Only the owner turns the HA to-do entity on or off (cross-user check for list updates)."""
    list_id = make_list(db)
    db.share(ANNA, list_id, [BEN], expose_entity=False)
    res = run(db, BEN, op("list", "update", list_id, {"expose_entity": True}))
    assert res["status"] == "error" and res["error"] == "not_owner"
    assert db.get_list(list_id)["expose_entity"] is False
    # Sending the current value along with other fields is still fine.
    res = run(db, BEN, op("list", "update", list_id, {"name": "Shop", "expose_entity": False}))
    assert res["status"] == "applied"
    assert run(db, ANNA, op("list", "update", list_id, {"expose_entity": True}))["status"] == "applied"
    assert db.get_list(list_id)["expose_entity"] is True


def test_former_member_gets_nothing_of_next_occurrence(db):
    list_id = make_list(db)
    db.share(ANNA, list_id, [BEN])
    task_id = make_task(db, list_id, due="2026-12-07", recurrence="FREQ=DAILY")
    run(db, BEN, op("reminder", "create", task_id, {"remind_at": "2026-12-07T08:00:00+00:00"}))
    db.leave(BEN, list_id)
    since = db.rev
    done = run(db, ANNA, op("task", "update", task_id, {"completed_at": "2026-12-07T09:00:00+00:00"}))
    next_id = done["next_task_id"]
    assert db.conn.execute("SELECT 1 FROM reminders WHERE task_id = ?", (next_id,)).fetchone() is None
    # Ben clears his old reminder: the change must not send him rows of tasks he can't see.
    run(db, BEN, op("reminder", "delete", task_id))
    out = db.changes_for(BEN, since)
    assert out["reminders"] == [] and out["tasks"] == []


def test_stranger_cannot_share(db):
    list_id = make_list(db)
    try:
        db.share(EVE, list_id, [EVE])
        raise AssertionError("should be refused")
    except Exception as err:  # noqa: BLE001
        assert getattr(err, "code", None) == "not_found"


# -- sharing and losing access ----------------------------------------------


def test_new_member_gets_whole_list(db):
    list_id = make_list(db)
    task_id = make_task(db, list_id)
    step_id = new_id()
    run(db, ANNA, op("step", "create", step_id, {"task_id": task_id, "title": "s"}))
    since = db.bootstrap(BEN)["rev"]
    db.share(ANNA, list_id, [BEN])
    changes = db.changes_for(BEN, since)
    assert list_id in {lst["id"] for lst in changes["lists"]}
    assert [t["id"] for t in changes["tasks"]] == [task_id]
    assert [s["id"] for s in changes["steps"]] == [step_id]
    assert {m["user_id"] for m in changes["members"]} == {ANNA, BEN}


def test_shared_list_exposed_by_default(db):
    list_id = make_list(db)
    assert db.get_list(list_id)["expose_entity"] is False
    db.share(ANNA, list_id, [BEN])
    assert db.get_list(list_id)["expose_entity"] is True
    other = make_list(db)
    db.share(ANNA, other, [BEN], expose_entity=False)
    assert db.get_list(other)["expose_entity"] is False


def test_removed_member_gets_revoked(db):
    list_id = make_list(db)
    make_task(db, list_id)
    db.share(ANNA, list_id, [BEN])
    since = db.rev
    db.share(ANNA, list_id, [])
    changes = db.changes_for(BEN, since)
    assert changes["revoked"] == [list_id]
    assert changes["tasks"] == []
    # And later edits are not sent to Ben.
    since = db.rev
    make_task(db, list_id)
    assert Database.is_empty(db.changes_for(BEN, since))
    # Anna sees Ben's membership marked removed.
    assert any(m["user_id"] == BEN and m["removed"] for m in db.changes_for(ANNA, since - 1)["members"])


def test_task_moved_out_of_view_is_gone(db):
    shared = make_list(db)
    private = make_list(db, name="Private")
    db.share(ANNA, shared, [BEN])
    task_id = make_task(db, shared)
    since = db.rev
    run(db, ANNA, op("task", "update", task_id, {"list_id": private}, {"list_id": shared}))
    ben = db.changes_for(BEN, since)
    assert ben["gone"]["tasks"] == [task_id]
    assert ben["tasks"] == []
    anna = db.changes_for(ANNA, since)
    assert anna["tasks"][0]["list_id"] == private
    assert anna["gone"]["tasks"] == []


def test_task_moved_into_view_brings_steps(db):
    shared = make_list(db)
    private = make_list(db, name="Private")
    db.share(ANNA, shared, [BEN])
    task_id = make_task(db, private)
    step_id = new_id()
    run(db, ANNA, op("step", "create", step_id, {"task_id": task_id, "title": "s"}))
    since = db.rev
    run(db, ANNA, op("task", "update", task_id, {"list_id": shared}))
    ben = db.changes_for(BEN, since)
    assert [t["id"] for t in ben["tasks"]] == [task_id]
    assert [s["id"] for s in ben["steps"]] == [step_id]


def test_deleted_list_reaches_members(db):
    list_id = make_list(db)
    db.share(ANNA, list_id, [BEN])
    since = db.rev
    run(db, ANNA, op("list", "delete", list_id))
    lists = db.changes_for(BEN, since)["lists"]
    assert lists[0]["id"] == list_id and lists[0]["deleted"] is True


def test_deleted_step_reaches_members(db):
    list_id = make_list(db)
    task_id = make_task(db, list_id)
    step_id = new_id()
    run(db, ANNA, op("step", "create", step_id, {"task_id": task_id, "title": "s"}))
    db.share(ANNA, list_id, [BEN])
    since = db.rev
    run(db, ANNA, op("step", "delete", step_id))
    steps = db.changes_for(BEN, since)["steps"]
    assert steps[0]["deleted"] is True


# -- repeating tasks --------------------------------------------------------


def test_repeat_creates_next_occurrence(db):
    list_id = make_list(db)
    task_id = make_task(db, list_id, due="2026-12-07", recurrence="FREQ=WEEKLY;BYDAY=MO,WE")
    step_id = new_id()
    run(db, ANNA, op("step", "create", step_id, {"task_id": task_id, "title": "s", "done": True}))
    run(db, ANNA, op("reminder", "create", task_id, {"remind_at": "2026-12-07T08:00:00+01:00"}))
    res = run(db, ANNA, op("task", "update", task_id, {"completed_at": "2026-12-07T09:00:00+00:00"}))
    next_id = res["next_task_id"]
    assert next_id == next_occurrence_id(task_id)
    nxt = db.get_task(next_id)
    assert nxt["due"] == "2026-12-09"  # Monday 7 Dec -> Wednesday 9 Dec
    assert nxt["completed_at"] is None
    steps = db.bootstrap(ANNA)["steps"]
    copied = [s for s in steps if s["task_id"] == next_id]
    assert len(copied) == 1 and copied[0]["done"] is False
    reminders = {r["task_id"]: r["remind_at"] for r in db.bootstrap(ANNA)["reminders"]}
    assert reminders[next_id] == "2026-12-09T08:00:00+01:00"


def test_repeat_only_once(db):
    list_id = make_list(db)
    task_id = make_task(db, list_id, due="2026-12-07", recurrence="FREQ=DAILY")
    run(db, ANNA, op("task", "update", task_id, {"completed_at": "2026-12-07T09:00:00+00:00"}))
    run(db, ANNA, op("task", "update", task_id, {"completed_at": None}))
    run(db, ANNA, op("task", "update", task_id, {"completed_at": "2026-12-07T10:00:00+00:00"}))
    assert len(db.list_tasks(list_id)) == 2


def test_repeat_skips_past_dates(db):
    list_id = make_list(db)
    task_id = make_task(db, list_id, due="2026-11-01", recurrence="FREQ=DAILY")
    res = run(db, ANNA, op("task", "update", task_id, {"completed_at": "2026-12-07T09:00:00+00:00"}))
    assert db.get_task(res["next_task_id"])["due"] == "2026-12-07"


def test_repeat_rule_validated(db):
    list_id = make_list(db)
    res = run(
        db, ANNA, op("task", "create", new_id(), {"list_id": list_id, "title": "x", "recurrence": "FREQ=SECONDLY"})
    )
    assert res["error"] == "invalid_value"
    res = run(
        db, ANNA, op("task", "create", new_id(), {"list_id": list_id, "title": "x", "recurrence": "nonsense"})
    )
    assert res["error"] == "invalid_value"


def test_repeat_ended_rule(db):
    list_id = make_list(db)
    task_id = make_task(db, list_id, due="2026-12-07", recurrence="FREQ=DAILY;UNTIL=20261207")
    res = run(db, ANNA, op("task", "update", task_id, {"completed_at": "2026-12-07T09:00:00+00:00"}))
    assert "next_task_id" not in res
    assert len(db.list_tasks(list_id)) == 1
    task_id = make_task(db, list_id, due="2026-12-31", recurrence="FREQ=MONTHLY;UNTIL=20270115")
    res = run(db, ANNA, op("task", "update", task_id, {"completed_at": "2026-12-31T09:00:00+00:00"}))
    assert "next_task_id" not in res


def test_repeat_count_refused(db):
    """A count would never run out, since each next date comes from the last one alone."""
    list_id = make_list(db)
    res = run(
        db, ANNA, op("task", "create", new_id(), {"list_id": list_id, "title": "x", "recurrence": "FREQ=DAILY;COUNT=3"})
    )
    assert res["error"] == "invalid_value"


def test_monthly_repeat_keeps_short_months(db):
    """31 Jan repeats on 28 Feb, not 31 Mar; yearly 29 Feb on 28 Feb."""
    list_id = make_list(db)
    for due, rule, want in (
        ("2027-01-31", "FREQ=MONTHLY", "2027-02-28"),
        ("2027-03-31", "FREQ=MONTHLY", "2027-04-30"),
        ("2026-12-15", "FREQ=MONTHLY;INTERVAL=2", "2027-02-15"),
        ("2028-02-29", "FREQ=YEARLY", "2029-02-28"),
    ):
        task_id = make_task(db, list_id, due=due, recurrence=rule)
        res = run(db, ANNA, op("task", "update", task_id, {"completed_at": f"{due}T09:00:00+00:00"}))
        assert db.get_task(res["next_task_id"])["due"] == want, (due, rule)


# -- settings and housekeeping ----------------------------------------------


def test_settings_per_user(db):
    since = db.rev
    db.set_settings(ANNA, {"add_on_top": True, "smart_lists": {"planned": False}})
    assert db.settings(ANNA) == {"add_on_top": True, "smart_lists": {"planned": False}}
    assert db.settings(BEN) == {}
    assert db.changes_for(ANNA, since)["settings"]["add_on_top"] is True
    assert Database.is_empty(db.changes_for(BEN, since))


def test_settings_key_validated(db):
    for bad in ({"Bad Key": 1}, {"x": "y" * 5000}):
        try:
            db.set_settings(ANNA, bad)
            raise AssertionError("should be refused")
        except Exception as err:  # noqa: BLE001
            assert getattr(err, "code", None) in ("invalid_key", "invalid_value")


def test_prune_forces_reset(db):
    list_id = make_list(db)
    make_task(db, list_id)
    old = db.rev
    db.prune(now=datetime.now(UTC) + timedelta(days=91))
    assert db.changes_for(ANNA, 0) == {"reset": True, "rev": old}
    assert "reset" not in db.changes_for(ANNA, old)


def test_future_rev_forces_reset(db):
    assert db.changes_for(ANNA, 999)["reset"] is True


# -- list groups --------------------------------------------------------------


def test_groups_are_per_user(db):
    group = new_id()
    since = db.rev
    assert run(db, ANNA, op("group", "create", group, {"name": "Shopping", "position": "a0"}))["status"] == "applied"
    assert [g["name"] for g in db.bootstrap(ANNA)["groups"]] == ["Shopping"]
    assert db.bootstrap(BEN)["groups"] == []
    assert [g["id"] for g in db.changes_for(ANNA, since)["groups"]] == [group]
    assert db.changes_for(BEN, since)["groups"] == []


def test_list_moves_into_group_and_out_when_group_deleted(db):
    group = new_id()
    list_id = make_list(db)
    run(db, ANNA, op("group", "create", group, {"name": "Shopping"}))
    res = run(db, ANNA, op("list_pref", "update", list_id, {"group_id": group}))
    assert res["status"] == "applied"
    assert db.bootstrap(ANNA)["list_prefs"][0]["group_id"] == group
    since = db.rev
    run(db, ANNA, op("group", "delete", group))
    changes = db.changes_for(ANNA, since)
    assert changes["groups"][0]["deleted"] is True
    assert changes["list_prefs"][0]["group_id"] is None


def test_group_rename(db):
    group = new_id()
    run(db, ANNA, op("group", "create", group, {"name": "Shops"}))
    run(db, ANNA, op("group", "update", group, {"name": "Shopping"}))
    assert db.bootstrap(ANNA)["groups"][0]["name"] == "Shopping"


def test_stranger_cannot_use_or_change_a_group(db):
    group = new_id()
    run(db, ANNA, op("group", "create", group, {"name": "Shopping"}))
    eve_list = make_list(db, EVE)
    assert run(db, EVE, op("group", "update", group, {"name": "mine"}))["error"] == "not_found"
    assert run(db, EVE, op("group", "delete", group))["error"] == "not_found"
    assert run(db, EVE, op("list_pref", "update", eve_list, {"group_id": group}))["error"] == "invalid_value"
    assert db.bootstrap(ANNA)["groups"][0]["name"] == "Shopping"
    # Eve's own group with the same id is separate from Anna's.
    assert run(db, EVE, op("group", "create", group, {"name": "Eve's"}))["status"] == "applied"
    assert db.bootstrap(ANNA)["groups"][0]["name"] == "Shopping"


def test_group_needs_a_name(db):
    assert run(db, ANNA, op("group", "create", new_id(), {}))["error"] == "missing_field"
    assert run(db, ANNA, op("group", "create", new_id(), {"name": "  "}))["error"] == "invalid_value"


def test_migrates_schema_1_to_latest(tmp_path):
    path = str(tmp_path / "old.db")
    first = Database(path)
    list_id = make_list(first)
    for table in ("groups", "ms_accounts", "ms_lists", "ms_tasks", "ms_steps", "ms_choices", "ms_remote_lists"):
        first.conn.execute(f"DROP TABLE {table}")
    first.conn.execute("ALTER TABLE lists DROP COLUMN kind")
    first.conn.execute("ALTER TABLE lists DROP COLUMN dedup_done")
    first.conn.execute("ALTER TABLE tasks DROP COLUMN quantity")
    first.conn.execute("UPDATE meta SET value = '1' WHERE key = 'schema_version'")
    first.close()
    second = Database(path)
    assert second.get_list(list_id)["name"] == "Groceries"
    assert second._meta("schema_version", "0") == "7"  # noqa: SLF001
    assert second.get_list(list_id)["kind"] == "tasks"
    assert second.ms_linked_users() == []
    assert run(second, ANNA, op("group", "create", new_id(), {"name": "x"}))["status"] == "applied"
    second.close()


def test_group_moves_with_position_only(db):
    """Reordering Home sends a group just its new position; that must not fail the batch."""
    group = new_id()
    list_id = make_list(db)
    run(db, ANNA, op("group", "create", group, {"name": "Shopping", "position": "a"}))
    result = db.mutate(ANNA, new_id(), [
        op("group", "update", group, {"position": "b"}),
        op("list_pref", "update", list_id, {"group_id": group, "position": "c"}),
    ])
    assert [r["status"] for r in result["results"]] == ["applied", "applied"]
    groups = db.bootstrap(ANNA)["groups"]
    assert (groups[0]["name"], groups[0]["position"]) == ("Shopping", "b")
    assert db.bootstrap(ANNA)["list_prefs"][0]["group_id"] == group


def test_restoring_a_group_keeps_its_name(db):
    group = new_id()
    run(db, ANNA, op("group", "create", group, {"name": "Shopping"}))
    run(db, ANNA, op("group", "delete", group))
    assert run(db, ANNA, op("group", "restore", group))["status"] == "applied"
    assert db.bootstrap(ANNA)["groups"][0]["name"] == "Shopping"


def test_a_failing_op_does_not_sink_the_batch(db, monkeypatch):
    list_id = make_list(db)

    def broken(*args):
        raise sqlite3.IntegrityError("NOT NULL constraint failed")

    monkeypatch.setattr(db, "_op_group", broken)
    result = db.mutate(ANNA, new_id(), [
        op("group", "update", new_id(), {"position": "b"}),
        op("list_pref", "update", list_id, {"position": "c"}),
    ])
    assert [r["status"] for r in result["results"]] == ["error", "applied"]
    assert db.bootstrap(ANNA)["list_prefs"][0]["position"] == "c"


def test_completion_news_only_for_tasks_that_were_open(db):
    """Copies and history from To Do that arrive already done send no "completed" notification."""
    list_id = make_list(db)
    db.share(ANNA, list_id, [BEN])
    db.activity = []
    make_task(db, list_id, completed_at="2026-12-07T09:00:00+00:00")
    assert db.activity == []
    task_id = make_task(db, list_id)
    run(db, ANNA, op("task", "update", task_id, {"completed_at": "2026-12-07T10:00:00+00:00"}))
    assert [(a["kind"], a["recipients"]) for a in db.activity] == [("completed", [BEN])]
