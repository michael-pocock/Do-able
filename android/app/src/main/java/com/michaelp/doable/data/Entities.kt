package com.michaelp.doable.data

import androidx.room.ColumnInfo
import androidx.room.Entity
import androidx.room.Index
import androidx.room.PrimaryKey
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable

/*
 * A mirror of what the server sends (see the integration's db.py), plus the outbox.
 * Rows with deleted = true are tombstones and are hidden from every screen.
 */

@Serializable
@Entity(tableName = "lists")
data class ListEntity(
    @PrimaryKey val id: String,
    val name: String,
    val icon: String? = null,
    val color: String? = null,
    @SerialName("owner_id") @ColumnInfo(name = "owner_id") val ownerId: String,
    @SerialName("inbox_of") @ColumnInfo(name = "inbox_of") val inboxOf: String? = null,
    @SerialName("expose_entity") @ColumnInfo(name = "expose_entity") val exposeEntity: Boolean = false,
    @SerialName("created_at") @ColumnInfo(name = "created_at") val createdAt: String,
    val rev: Long = 0,
    val deleted: Boolean = false,
    /** "tasks" or "shopping". */
    @ColumnInfo(defaultValue = ListKinds.TASKS) val kind: String = ListKinds.TASKS,
    /** Keep only the latest completed item of each name (the server removes the rest). */
    @SerialName("dedup_done") @ColumnInfo(name = "dedup_done", defaultValue = "0") val dedupDone: Boolean = false,
)

@Serializable
@Entity(tableName = "members", primaryKeys = ["list_id", "user_id"])
data class MemberEntity(
    @SerialName("list_id") @ColumnInfo(name = "list_id") val listId: String,
    @SerialName("user_id") @ColumnInfo(name = "user_id") val userId: String,
    val role: String,
    val rev: Long = 0,
    val removed: Boolean = false,
)

@Serializable
@Entity(tableName = "tasks", indices = [Index("list_id")])
data class TaskEntity(
    @PrimaryKey val id: String,
    @SerialName("list_id") @ColumnInfo(name = "list_id") val listId: String,
    val title: String,
    val notes: String = "",
    val important: Boolean = false,
    val due: String? = null,
    val recurrence: String? = null,
    val assignee: String? = null,
    val position: String = "",
    @SerialName("created_at") @ColumnInfo(name = "created_at") val createdAt: String,
    @SerialName("created_by") @ColumnInfo(name = "created_by") val createdBy: String? = null,
    @SerialName("completed_at") @ColumnInfo(name = "completed_at") val completedAt: String? = null,
    @SerialName("completed_by") @ColumnInfo(name = "completed_by") val completedBy: String? = null,
    val rev: Long = 0,
    val deleted: Boolean = false,
    /** A shopping item's amount, free text such as "16 oz" or "2". */
    val quantity: String? = null,
) {
    val done: Boolean get() = completedAt != null
}

@Serializable
@Entity(tableName = "steps", indices = [Index("task_id")])
data class StepEntity(
    @PrimaryKey val id: String,
    @SerialName("task_id") @ColumnInfo(name = "task_id") val taskId: String,
    val title: String,
    val done: Boolean = false,
    val position: String = "",
    val rev: Long = 0,
    val deleted: Boolean = false,
)

/** The signed-in user's own reminder for a task. */
@Serializable
@Entity(tableName = "reminders")
data class ReminderEntity(
    @PrimaryKey @SerialName("task_id") @ColumnInfo(name = "task_id") val taskId: String,
    @SerialName("remind_at") @ColumnInfo(name = "remind_at") val remindAt: String,
    val rev: Long = 0,
    val deleted: Boolean = false,
)

/** The signed-in user's My Day. */
@Serializable
@Entity(tableName = "my_day")
data class MyDayEntity(
    @PrimaryKey @SerialName("task_id") @ColumnInfo(name = "task_id") val taskId: String,
    val date: String,
    val rev: Long = 0,
    val deleted: Boolean = false,
)

/** The signed-in user's view settings for a list. */
@Serializable
@Entity(tableName = "list_prefs")
data class ListPrefEntity(
    @PrimaryKey @SerialName("list_id") @ColumnInfo(name = "list_id") val listId: String,
    @SerialName("group_id") @ColumnInfo(name = "group_id") val groupId: String? = null,
    val position: String? = null,
    val sort: String? = null,
    @SerialName("show_completed") @ColumnInfo(name = "show_completed") val showCompleted: Boolean = true,
    val rev: Long = 0,
    val deleted: Boolean = false,
)

/** A personal folder of lists. */
@Serializable
@Entity(tableName = "groups")
data class GroupEntity(
    @PrimaryKey val id: String,
    val name: String,
    val position: String? = null,
    val rev: Long = 0,
    val deleted: Boolean = false,
)

/** A change waiting to be sent. batchId is fixed once sent, so a retry reuses its client_id. */
@Entity(tableName = "outbox")
data class OutboxEntity(
    @PrimaryKey(autoGenerate = true) val seq: Long = 0,
    val entity: String,
    val op: String,
    @ColumnInfo(name = "entity_id") val entityId: String,
    /** JSON object of new values. */
    @ColumnInfo(name = "new_values") val values: String,
    /** JSON object of the values seen before the edit. */
    @ColumnInfo(name = "base_values") val base: String,
    @ColumnInfo(name = "batch_id") val batchId: String? = null,
)

/** Something the server kept instead of this phone's edit, shown once to the person. */
@Entity(tableName = "notices")
data class NoticeEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val text: String,
    @ColumnInfo(name = "task_id") val taskId: String? = null,
)

@Entity(tableName = "meta")
data class MetaEntity(
    @PrimaryKey val key: String,
    val value: String,
)
