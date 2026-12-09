package com.michaelp.doable.data

/** What a queued change is about. [wire] is the entity name doable/mutate uses (integration db.py). */
enum class SyncEntity(val wire: String) {
    TASK("task"), STEP("step"), LIST("list"), LIST_PREF("list_pref"), GROUP("group"), MY_DAY("my_day"), REMINDER("reminder");

    companion object {
        fun of(wire: String): SyncEntity? = entries.firstOrNull { it.wire == wire }
    }
}

/** What a queued change does. [wire] is the op name doable/mutate uses. */
enum class SyncOp(val wire: String) {
    CREATE("create"), UPDATE("update"), DELETE("delete"), RESTORE("restore");

    companion object {
        fun of(wire: String): SyncOp? = entries.firstOrNull { it.wire == wire }
    }
}

/** A list's kind (ListEntity.kind), as the server stores it. */
object ListKinds {
    const val TASKS = "tasks"
    const val SHOPPING = "shopping"
}

/** A member's role (MemberEntity.role), as the server stores it. */
object Roles {
    const val OWNER = "owner"
}
