package com.michaelp.doable.data

import androidx.room.ColumnInfo
import androidx.room.Dao
import androidx.room.Database
import androidx.room.Query
import androidx.room.RoomDatabase
import androidx.room.Upsert
import androidx.room.migration.Migration
import androidx.sqlite.db.SupportSQLiteDatabase
import kotlinx.coroutines.flow.Flow

/** A task as the list screens show it. */
data class TaskRow(
    val id: String,
    @ColumnInfo(name = "list_id") val listId: String,
    val title: String,
    val notes: String,
    val important: Boolean,
    val due: String?,
    val recurrence: String?,
    val position: String,
    @ColumnInfo(name = "created_at") val createdAt: String,
    @ColumnInfo(name = "completed_at") val completedAt: String?,
    @ColumnInfo(name = "list_name") val listName: String,
    @ColumnInfo(name = "steps_total") val stepsTotal: Int,
    @ColumnInfo(name = "steps_done") val stepsDone: Int,
    @ColumnInfo(name = "in_my_day") val inMyDay: Boolean,
    @ColumnInfo(name = "remind_at") val remindAt: String?,
    val quantity: String? = null,
    val assignee: String? = null,
) {
    val done: Boolean get() = completedAt != null
}

data class ListRow(
    val id: String,
    val name: String,
    val icon: String?,
    val color: String?,
    @ColumnInfo(name = "inbox_of") val inboxOf: String?,
    @ColumnInfo(name = "owner_id") val ownerId: String,
    @ColumnInfo(name = "open_count") val openCount: Int,
    @ColumnInfo(name = "member_count") val memberCount: Int,
    val position: String?,
    @ColumnInfo(name = "group_id") val groupId: String?,
    val kind: String = ListKinds.TASKS,
)

/** [sortKey] is "1" for the current list or "0" for another, then when the item was added; highest first. */
data class Suggestion(val title: String, val quantity: String?, @ColumnInfo(name = "sort_key") val sortKey: String)

/** A reminder of mine that should ring: on an open task in a live list. */
data class ReminderAlarm(
    @ColumnInfo(name = "task_id") val taskId: String,
    @ColumnInfo(name = "remind_at") val remindAt: String,
    val title: String,
    @ColumnInfo(name = "list_name") val listName: String,
)

data class SmartCounts(
    @ColumnInfo(name = "my_day") val myDay: Int,
    val important: Int,
    val planned: Int,
)

private const val TASK_ROW = """
    SELECT t.id, t.list_id, t.title, t.notes, t.important, t.due, t.recurrence, t.position, t.quantity, t.assignee,
           t.created_at, t.completed_at, l.name AS list_name,
           (SELECT COUNT(*) FROM steps s WHERE s.task_id = t.id AND s.deleted = 0) AS steps_total,
           (SELECT COUNT(*) FROM steps s WHERE s.task_id = t.id AND s.deleted = 0 AND s.done = 1) AS steps_done,
           EXISTS (SELECT 1 FROM my_day m WHERE m.task_id = t.id AND m.deleted = 0 AND m.date = :today) AS in_my_day,
           (SELECT r.remind_at FROM reminders r WHERE r.task_id = t.id AND r.deleted = 0) AS remind_at
    FROM tasks t JOIN lists l ON l.id = t.list_id AND l.deleted = 0
    WHERE t.deleted = 0
"""

@Dao
interface DoableDao {
    // -- screens -------------------------------------------------------------

    @Query(
        """
        SELECT l.id, l.name, l.icon, l.color, l.inbox_of, l.owner_id, l.kind, p.position, p.group_id,
               (SELECT COUNT(*) FROM tasks t WHERE t.list_id = l.id AND t.deleted = 0 AND t.completed_at IS NULL) AS open_count,
               (SELECT COUNT(*) FROM members m WHERE m.list_id = l.id AND m.removed = 0) AS member_count
        FROM lists l LEFT JOIN list_prefs p ON p.list_id = l.id AND p.deleted = 0
        WHERE l.deleted = 0
        ORDER BY l.inbox_of IS NULL, p.position IS NULL, p.position, l.created_at, l.id
        """,
    )
    fun observeLists(): Flow<List<ListRow>>

    @Query(
        """
        SELECT
          (SELECT COUNT(*) FROM tasks t JOIN lists l ON l.id = t.list_id AND l.deleted = 0
             JOIN my_day m ON m.task_id = t.id AND m.deleted = 0 AND m.date = :today
             WHERE t.deleted = 0 AND t.completed_at IS NULL) AS my_day,
          (SELECT COUNT(*) FROM tasks t JOIN lists l ON l.id = t.list_id AND l.deleted = 0
             WHERE t.deleted = 0 AND t.completed_at IS NULL AND t.important = 1) AS important,
          (SELECT COUNT(*) FROM tasks t JOIN lists l ON l.id = t.list_id AND l.deleted = 0
             WHERE t.deleted = 0 AND t.completed_at IS NULL AND (t.due IS NOT NULL
               OR EXISTS (SELECT 1 FROM reminders r WHERE r.task_id = t.id AND r.deleted = 0))) AS planned
        """,
    )
    fun observeSmartCounts(today: String): Flow<SmartCounts>

    @Query("$TASK_ROW AND t.list_id = :listId ORDER BY t.position, t.id")
    fun observeListTasks(listId: String, today: String): Flow<List<TaskRow>>

    @Query("$TASK_ROW AND in_my_day ORDER BY t.completed_at IS NOT NULL, t.position, t.id")
    fun observeMyDay(today: String): Flow<List<TaskRow>>

    @Query("$TASK_ROW AND t.important = 1 AND t.completed_at IS NULL ORDER BY t.due IS NULL, t.due, t.position")
    fun observeImportant(today: String): Flow<List<TaskRow>>

    @Query("$TASK_ROW AND t.assignee = :me ORDER BY t.completed_at IS NOT NULL, t.due IS NULL, t.due, t.position")
    fun observeAssigned(me: String, today: String): Flow<List<TaskRow>>

    @Query(
        "SELECT COUNT(*) FROM tasks t JOIN lists l ON l.id = t.list_id AND l.deleted = 0 " +
            "WHERE t.deleted = 0 AND t.completed_at IS NULL AND t.assignee = :me",
    )
    fun observeAssignedCount(me: String): Flow<Int>

    @Query(
        "$TASK_ROW AND t.completed_at IS NULL AND (t.due IS NOT NULL OR remind_at IS NOT NULL) " +
            "ORDER BY COALESCE(t.due, substr(remind_at, 1, 10)), t.position",
    )
    fun observePlanned(today: String): Flow<List<TaskRow>>

    @Query("$TASK_ROW AND (t.title LIKE :pattern ESCAPE '\\' OR t.notes LIKE :pattern ESCAPE '\\' OR EXISTS (SELECT 1 FROM steps s WHERE s.task_id = t.id AND s.deleted = 0 AND s.title LIKE :pattern ESCAPE '\\')) ORDER BY t.completed_at IS NOT NULL, t.created_at DESC LIMIT 200")
    fun search(pattern: String, today: String): Flow<List<TaskRow>>

    @Query(
        // SQLite takes title and quantity from the row with the MAX, so this list's own quantity wins too.
        "SELECT t.title AS title, t.quantity AS quantity, " +
            "MAX((t.list_id = :listId) || COALESCE(t.created_at, '')) AS sort_key FROM tasks t " +
            "JOIN lists l ON l.id = t.list_id AND l.deleted = 0 " +
            "WHERE t.deleted = 0 AND l.kind = 'shopping' AND t.title LIKE :pattern ESCAPE '\\' " +
            "GROUP BY lower(t.title) ORDER BY sort_key DESC LIMIT 4",
    )
    suspend fun shoppingSuggestions(listId: String, pattern: String): List<Suggestion>

    @Query("SELECT * FROM tasks WHERE id = :id AND deleted = 0")
    fun observeTask(id: String): Flow<TaskEntity?>

    @Query("SELECT * FROM steps WHERE task_id = :taskId AND deleted = 0 ORDER BY position, id")
    fun observeSteps(taskId: String): Flow<List<StepEntity>>

    @Query("SELECT * FROM my_day WHERE task_id = :taskId AND deleted = 0")
    fun observeMyDayEntry(taskId: String): Flow<MyDayEntity?>

    @Query("SELECT * FROM reminders WHERE task_id = :taskId AND deleted = 0")
    fun observeReminder(taskId: String): Flow<ReminderEntity?>

    @Query("SELECT * FROM lists WHERE id = :id")
    fun observeList(id: String): Flow<ListEntity?>

    @Query("SELECT * FROM members WHERE list_id = :listId AND removed = 0 ORDER BY role DESC, user_id")
    fun observeMembers(listId: String): Flow<List<MemberEntity>>

    @Query("SELECT * FROM list_prefs WHERE list_id = :listId AND deleted = 0")
    fun observeListPref(listId: String): Flow<ListPrefEntity?>

    @Query("SELECT * FROM groups WHERE deleted = 0 ORDER BY position IS NULL, position, id")
    fun observeGroups(): Flow<List<GroupEntity>>

    @Query("SELECT * FROM groups WHERE id = :id")
    suspend fun group(id: String): GroupEntity?

    @Query("SELECT * FROM list_prefs WHERE deleted = 0")
    suspend fun livePrefs(): List<ListPrefEntity>

    @Query("SELECT * FROM groups WHERE deleted = 0")
    suspend fun liveGroups(): List<GroupEntity>

    @Query("SELECT * FROM list_prefs WHERE group_id = :groupId AND deleted = 0")
    suspend fun prefsInGroup(groupId: String): List<ListPrefEntity>

    @Query("SELECT * FROM notices ORDER BY id LIMIT 1")
    fun observeNotice(): Flow<NoticeEntity?>

    @Query("SELECT COUNT(*) FROM outbox")
    fun observeOutboxSize(): Flow<Int>

    @Query(
        """
        SELECT r.task_id, r.remind_at, t.title, l.name AS list_name FROM reminders r
        JOIN tasks t ON t.id = r.task_id AND t.deleted = 0 AND t.completed_at IS NULL
        JOIN lists l ON l.id = t.list_id AND l.deleted = 0
        WHERE r.deleted = 0
        """,
    )
    fun observeReminderAlarms(): Flow<List<ReminderAlarm>>

    @Query(
        """
        SELECT r.task_id, r.remind_at, t.title, l.name AS list_name FROM reminders r
        JOIN tasks t ON t.id = r.task_id AND t.deleted = 0 AND t.completed_at IS NULL
        JOIN lists l ON l.id = t.list_id AND l.deleted = 0
        WHERE r.deleted = 0
        """,
    )
    suspend fun reminderAlarms(): List<ReminderAlarm>

    // -- reads ---------------------------------------------------------------

    @Query("SELECT * FROM lists WHERE id = :id")
    suspend fun list(id: String): ListEntity?

    @Query("SELECT * FROM lists WHERE inbox_of IS NOT NULL AND deleted = 0 LIMIT 1")
    suspend fun inbox(): ListEntity?

    @Query("SELECT * FROM tasks WHERE id = :id")
    suspend fun task(id: String): TaskEntity?

    @Query("SELECT * FROM steps WHERE id = :id")
    suspend fun step(id: String): StepEntity?

    @Query("SELECT * FROM reminders WHERE task_id = :taskId")
    suspend fun reminder(taskId: String): ReminderEntity?

    @Query("SELECT * FROM list_prefs WHERE list_id = :listId")
    suspend fun listPref(listId: String): ListPrefEntity?

    @Query("SELECT MAX(position) FROM tasks WHERE list_id = :listId AND deleted = 0")
    suspend fun lastTaskPosition(listId: String): String?

    @Query("SELECT MIN(position) FROM tasks WHERE list_id = :listId AND deleted = 0 AND position != ''")
    suspend fun firstTaskPosition(listId: String): String?

    @Query("SELECT MAX(position) FROM steps WHERE task_id = :taskId AND deleted = 0")
    suspend fun lastStepPosition(taskId: String): String?

    @Query("SELECT MAX(p.position) FROM list_prefs p")
    suspend fun lastListPosition(): String?

    @Query("SELECT MAX(position) FROM groups")
    suspend fun lastGroupPosition(): String?

    @Query("SELECT MAX(position) FROM list_prefs WHERE group_id = :groupId AND deleted = 0")
    suspend fun lastPositionInGroup(groupId: String): String?

    @Query("SELECT * FROM tasks WHERE list_id = :listId AND deleted = 0 ORDER BY position, id")
    suspend fun tasksOfList(listId: String): List<TaskEntity>

    @Query("SELECT * FROM steps WHERE task_id = :taskId AND deleted = 0 ORDER BY position, id")
    suspend fun stepsOfTask(taskId: String): List<StepEntity>

    @Query("SELECT id FROM tasks WHERE list_id = :listId")
    suspend fun taskIds(listId: String): List<String>

    // -- outbox --------------------------------------------------------------

    @Query("INSERT INTO outbox (entity, op, entity_id, new_values, base_values, batch_id) VALUES (:entity, :op, :entityId, :values, :base, NULL)")
    suspend fun enqueue(entity: String, op: String, entityId: String, values: String, base: String)

    @Query("SELECT * FROM outbox ORDER BY seq")
    suspend fun outbox(): List<OutboxEntity>

    @Query("SELECT * FROM outbox WHERE entity_id = :entityId ORDER BY seq")
    suspend fun outboxFor(entityId: String): List<OutboxEntity>

    @Query("UPDATE outbox SET batch_id = :batchId WHERE seq IN (:seqs)")
    suspend fun assignBatch(seqs: List<Long>, batchId: String)

    @Query("DELETE FROM outbox WHERE seq IN (:seqs)")
    suspend fun deleteOutbox(seqs: List<Long>)

    // -- notices -------------------------------------------------------------

    @Query("INSERT INTO notices (text, task_id) VALUES (:text, :taskId)")
    suspend fun addNotice(text: String, taskId: String?)

    @Query("DELETE FROM notices WHERE id = :id")
    suspend fun dismissNotice(id: Long)

    // -- writes from the server and from the person -------------------------

    @Upsert suspend fun upsertLists(rows: List<ListEntity>)
    @Upsert suspend fun upsertMembers(rows: List<MemberEntity>)
    @Upsert suspend fun upsertTasks(rows: List<TaskEntity>)
    @Upsert suspend fun upsertSteps(rows: List<StepEntity>)
    @Upsert suspend fun upsertReminders(rows: List<ReminderEntity>)
    @Upsert suspend fun upsertMyDay(rows: List<MyDayEntity>)
    @Upsert suspend fun upsertListPrefs(rows: List<ListPrefEntity>)
    @Upsert suspend fun upsertGroups(rows: List<GroupEntity>)

    @Query("DELETE FROM steps WHERE task_id IN (SELECT id FROM tasks WHERE list_id = :listId)")
    suspend fun deleteStepsOfList(listId: String)

    @Query("DELETE FROM my_day WHERE task_id IN (SELECT id FROM tasks WHERE list_id = :listId)")
    suspend fun deleteMyDayOfList(listId: String)

    @Query("DELETE FROM reminders WHERE task_id IN (SELECT id FROM tasks WHERE list_id = :listId)")
    suspend fun deleteRemindersOfList(listId: String)

    @Query("DELETE FROM tasks WHERE list_id = :listId")
    suspend fun deleteTasksOfList(listId: String)

    @Query("DELETE FROM members WHERE list_id = :listId")
    suspend fun deleteMembersOfList(listId: String)

    @Query("DELETE FROM list_prefs WHERE list_id = :listId")
    suspend fun deleteListPref(listId: String)

    @Query("DELETE FROM lists WHERE id = :listId")
    suspend fun deleteList(listId: String)

    @Query("DELETE FROM steps WHERE task_id = :taskId")
    suspend fun deleteStepsOfTask(taskId: String)

    @Query("DELETE FROM my_day WHERE task_id = :taskId")
    suspend fun deleteMyDayOfTask(taskId: String)

    @Query("DELETE FROM reminders WHERE task_id = :taskId")
    suspend fun deleteReminderOfTask(taskId: String)

    @Query("DELETE FROM tasks WHERE id = :taskId")
    suspend fun deleteTask(taskId: String)

    // -- meta ----------------------------------------------------------------

    @Query("SELECT value FROM meta WHERE `key` = :key")
    suspend fun meta(key: String): String?

    @Query("SELECT value FROM meta WHERE `key` = :key")
    fun observeMeta(key: String): Flow<String?>

    @Upsert suspend fun setMeta(row: MetaEntity)

    @Query("DELETE FROM lists") suspend fun clearLists()
    @Query("DELETE FROM members") suspend fun clearMembers()
    @Query("DELETE FROM tasks") suspend fun clearTasks()
    @Query("DELETE FROM steps") suspend fun clearSteps()
    @Query("DELETE FROM reminders") suspend fun clearReminders()
    @Query("DELETE FROM my_day") suspend fun clearMyDay()
    @Query("DELETE FROM list_prefs") suspend fun clearListPrefs()
    @Query("DELETE FROM groups") suspend fun clearGroups()
    @Query("DELETE FROM outbox") suspend fun clearOutbox()
    @Query("DELETE FROM notices") suspend fun clearNotices()
    @Query("DELETE FROM meta") suspend fun clearMeta()
}

@Database(
    entities = [
        ListEntity::class, MemberEntity::class, TaskEntity::class, StepEntity::class,
        ReminderEntity::class, MyDayEntity::class, ListPrefEntity::class,
        OutboxEntity::class, NoticeEntity::class, MetaEntity::class, GroupEntity::class,
    ],
    version = 4,
    exportSchema = true,
)
abstract class AppDatabase : RoomDatabase() {
    abstract fun dao(): DoableDao

    companion object {
        /** Version 2 adds list groups. */
        val MIGRATION_1_2 = object : Migration(1, 2) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL(
                    "CREATE TABLE IF NOT EXISTS `groups` (`id` TEXT NOT NULL, `name` TEXT NOT NULL, `position` TEXT, " +
                        "`rev` INTEGER NOT NULL, `deleted` INTEGER NOT NULL, PRIMARY KEY(`id`))",
                )
            }
        }

        /** Version 3 adds shopping lists: a list type and item quantities. */
        val MIGRATION_2_3 = object : Migration(2, 3) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE `lists` ADD COLUMN `kind` TEXT NOT NULL DEFAULT 'tasks'")
                db.execSQL("ALTER TABLE `tasks` ADD COLUMN `quantity` TEXT")
            }
        }

        /** Version 4 adds the list setting that removes duplicate completed items. */
        val MIGRATION_3_4 = object : Migration(3, 4) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE `lists` ADD COLUMN `dedup_done` INTEGER NOT NULL DEFAULT 0")
            }
        }
    }
}
