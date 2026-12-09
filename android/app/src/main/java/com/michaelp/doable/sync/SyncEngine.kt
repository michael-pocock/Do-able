package com.michaelp.doable.sync

import android.util.Log
import androidx.room.withTransaction
import com.michaelp.doable.auth.AuthRepository
import com.michaelp.doable.data.AppDatabase
import com.michaelp.doable.data.MetaEntity
import com.michaelp.doable.data.Repository
import com.michaelp.doable.data.ServerRows
import com.michaelp.doable.data.SyncEntity
import com.michaelp.doable.data.SyncOp
import com.michaelp.doable.net.CommandException
import com.michaelp.doable.net.HaSocket
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.longOrNull
import kotlinx.serialization.json.put
import java.util.UUID
import java.io.IOException
import com.michaelp.doable.data.TaskEntity
import com.michaelp.doable.data.StepEntity
import com.michaelp.doable.data.ListEntity
import com.michaelp.doable.data.ListPrefEntity
import com.michaelp.doable.data.GroupEntity
import kotlinx.serialization.json.Json
import kotlinx.coroutines.CancellationException

/**
 * Keeps Room in step with the server (docs/PLAN.md, "Sync, offline and conflicts").
 *
 * 1. Catch up: bootstrap on first run, otherwise doable/changes since the last rev.
 * 2. Send the outbox in order, one batch per client_id; a retry reuses the batch id.
 * 3. While the app is open, doable/subscribe streams changes as they happen.
 */
class SyncEngine(
    private val db: AppDatabase,
    private val auth: AuthRepository,
    private val socket: HaSocket,
) {
    private val dao = db.dao()
    private val runLock = Mutex()
    private val outboxSignal = Channel<Unit>(Channel.CONFLATED)

    enum class State { Offline, Syncing, Synced, SignInNeeded }

    private val _state = MutableStateFlow(State.Offline)
    val state: StateFlow<State> = _state

    private var liveJob: Job? = null

    /** Call after anything is added to the outbox. */
    fun outboxChanged() {
        outboxSignal.trySend(Unit)
    }

    /** Stay connected and live until the scope is cancelled (the app goes to the background). */
    fun startLive(scope: CoroutineScope) {
        if (liveJob?.isActive == true) return
        liveJob = scope.launch {
            var backoff = 2_000L
            while (true) {
                try {
                    runLock.withLock { connectAndCatchUp() }
                    backoff = 2_000L
                    coroutineScope {
                        val (_, events) = socket.subscribe(
                            "doable/subscribe",
                            mapOf("since_rev" to JsonPrimitive(currentRev())),
                        )
                        launch {
                            for (signal in outboxSignal) runLock.withLock { flushOutbox() }
                        }
                        launch { socket.awaitClosed(); throw IOException("Connection lost") }
                        events.collect { event -> runLock.withLock { applyChanges(event) } }
                    }
                } catch (e: AuthRepository.AuthException) {
                    if (e.revoked) {
                        _state.value = State.SignInNeeded
                        return@launch
                    }
                    offline(e)
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    offline(e)
                }
                socket.close()
                delay(backoff)
                backoff = (backoff * 2).coerceAtMost(60_000L)
            }
        }
    }

    fun stopLive() {
        liveJob?.cancel()
        liveJob = null
        socket.close()
    }

    /** One catch-up and outbox flush, then disconnect. Used by the background worker. */
    suspend fun syncOnce(): Boolean = runLock.withLock {
        try {
            connectAndCatchUp()
            true
        } catch (e: AuthRepository.AuthException) {
            if (e.revoked) _state.value = State.SignInNeeded
            false
        } catch (e: Exception) {
            offline(e)
            false
        } finally {
            if (liveJob?.isActive != true) socket.close()
        }
    }

    /**
     * Pull to refresh: catch up with Home Assistant and send the outbox, then, for a list that
     * syncs with Microsoft To Do ([listId]), sync that list with To Do now and catch up again.
     * Returns a short message to show, or null when all went well.
     */
    suspend fun refreshList(listId: String?): String? = runLock.withLock {
        try {
            connectAndCatchUp()
            if (listId == null) return@withLock null
            // Errors here (To Do not set up or not linked, an old server) only mean there is no To Do step.
            val result = runCatching {
                socket.call("doable/ms/sync", mapOf("list_id" to JsonPrimitive(listId))).jsonObject
            }.getOrNull() ?: return@withLock null
            when (result["status"]?.jsonPrimitive?.contentOrNull) {
                "ok" -> { connectAndCatchUp(); null }
                "busy" -> "To Do is already syncing. Changes will show up when it finishes."
                "error" -> "To Do sync failed: " + (result["error"]?.jsonPrimitive?.contentOrNull ?: "unknown error")
                else -> null
            }
        } catch (e: AuthRepository.AuthException) {
            if (e.revoked) _state.value = State.SignInNeeded
            "Sign in to Home Assistant again."
        } catch (e: Exception) {
            offline(e)
            "Couldn't reach Home Assistant."
        } finally {
            if (liveJob?.isActive != true) socket.close()
        }
    }

    private fun offline(e: Exception) {
        Log.i(TAG, "Sync stopped: ${e.message}")
        _state.value = State.Offline
    }

    private suspend fun connectAndCatchUp() {
        _state.value = State.Syncing
        socket.connect()
        if (dao.meta(Repository.META_USER_ID) == null) {
            val user = socket.call("auth/current_user").jsonObject
            dao.setMeta(MetaEntity(Repository.META_USER_ID, user["id"]!!.jsonPrimitive.content))
            dao.setMeta(MetaEntity(Repository.META_USER_NAME, user["name"]?.jsonPrimitive?.contentOrNull ?: ""))
        }
        refreshUsers()
        val rev = dao.meta(Repository.META_REV)
        if (rev == null) bootstrap() else applyChanges(
            socket.call("doable/changes", mapOf("since_rev" to JsonPrimitive(rev.toLong()))).jsonObject,
        )
        flushOutbox()
        _state.value = State.Synced
    }

    /** Caches HA people (id and name) so member names show offline. */
    private suspend fun refreshUsers() {
        val users = socket.call("doable/users").jsonObject["users"] ?: return
        dao.setMeta(MetaEntity(Repository.META_USERS, users.toString()))
    }

    /** People who can be added to lists. Needs a connection. */
    suspend fun users(): List<Person> = runLock.withLock {
        ensureConnected()
        refreshUsers()
        Person.parse(dao.meta(Repository.META_USERS))
    }

    /**
     * Sets who besides the owner has a list (owner only). Sharing changes are not queued
     * offline: they take effect for other people at once, so they need the server.
     */
    suspend fun share(listId: String, userIds: List<String>, exposeEntity: Boolean? = null) = runLock.withLock {
        ensureConnected()
        val fields = buildMap<String, JsonElement> {
            put("list_id", JsonPrimitive(listId))
            put("user_ids", JsonArray(userIds.map(::JsonPrimitive)))
            if (exposeEntity != null) put("expose_entity", JsonPrimitive(exposeEntity))
        }
        val result = socket.call("doable/share", fields).jsonObject
        db.withTransaction {
            dao.deleteMembersOfList(listId)
            dao.upsertMembers(result["members"]!!.jsonArray.map { ServerRows.member(it.jsonObject) })
            if (exposeEntity != null) dao.list(listId)?.let { dao.upsertLists(listOf(it.copy(exposeEntity = exposeEntity))) }
        }
    }

    /** My default sharing for new lists, from my HA settings. Needs a connection. */
    suspend fun defaultSharing(): DefaultSharing {
        ensureConnected()
        return DefaultSharing.parse(socket.call("doable/settings").jsonObject["settings"] as? JsonObject)
    }

    /** Saves my default sharing for new lists (the server applies it when a new list arrives). */
    suspend fun setDefaultSharing(sharing: DefaultSharing) {
        ensureConnected()
        socket.call("doable/settings", mapOf("values" to JsonObject(sharing.toValues())))
    }

    /** All my settings kept in HA (doable/settings). Needs a connection. */
    suspend fun settings(): JsonObject {
        ensureConnected()
        return socket.call("doable/settings").jsonObject["settings"] as? JsonObject ?: JsonObject(emptyMap())
    }

    /** Changes some of my settings kept in HA. */
    suspend fun setSettings(values: Map<String, JsonElement>) {
        ensureConnected()
        socket.call("doable/settings", mapOf("values" to JsonObject(values)))
    }

    /** Leaves a list someone else shared with me; it disappears from this phone at once. */
    suspend fun leave(listId: String) = runLock.withLock {
        ensureConnected()
        socket.call("doable/leave", mapOf("list_id" to JsonPrimitive(listId)))
        db.withTransaction { removeList(listId) }
    }

    /** My To Do lists and whether each is synced into Do-able. Needs a connection. */
    suspend fun msLists(): List<MsList> = MsList.parse(microsoft("lists"))

    /** Whether one of my Do-able lists syncs with To Do. Needs a connection. */
    suspend fun msListStatus(listId: String): MsList =
        MsList.one(microsoft("list_status", mapOf("list_id" to JsonPrimitive(listId))))

    /**
     * Switches syncing of one list on or off. By [remoteId] (the settings switches), off removes the
     * Do-able copy and leaves To Do alone; by [listId] (the list's menu), off keeps the list in both apps.
     * Returns true when the Do-able list was removed.
     */
    suspend fun setMsListSync(listId: String?, remoteId: String?, enabled: Boolean): Boolean {
        val args = buildMap<String, JsonElement> {
            if (listId != null) put("list_id", JsonPrimitive(listId)) else put("remote_id", JsonPrimitive(remoteId))
            put("enabled", JsonPrimitive(enabled))
        }
        val removed = microsoft("list_sync", args)["removed"]?.jsonPrimitive?.booleanOrNull == true
        if (removed && listId == null) syncOnce()
        return removed
    }

    /** A list's recycle bin, newest first. Needs a connection. */
    suspend fun deletedTasks(listId: String): List<DeletedTask> {
        ensureConnected()
        return DeletedTask.parse(socket.call("doable/deleted_tasks", mapOf("list_id" to JsonPrimitive(listId))).jsonObject)
    }

    /** Microsoft To Do commands (doable/ms/status, link, unlink, sync); they need a connection. */
    suspend fun microsoft(command: String, args: Map<String, JsonElement> = emptyMap()): JsonObject {
        ensureConnected()
        return socket.call("doable/ms/$command", args).jsonObject
    }

    private suspend fun ensureConnected() {
        if (socket.status.value != HaSocket.Status.Connected) {
            throw IOException("Not connected to Home Assistant")
        }
    }

    private suspend fun currentRev(): Long = dao.meta(Repository.META_REV)?.toLong() ?: 0

    private suspend fun bootstrap() {
        val snap = socket.call("doable/bootstrap").jsonObject
        db.withTransaction {
            dao.clearLists(); dao.clearMembers(); dao.clearTasks(); dao.clearSteps()
            dao.clearReminders(); dao.clearMyDay(); dao.clearListPrefs(); dao.clearGroups()
            upsertRows(snap)
            dao.setMeta(MetaEntity(Repository.META_REV, snap["rev"]!!.jsonPrimitive.content))
        }
    }

    /** Applies a doable/changes result or a doable/subscribe event. */
    suspend fun applyChanges(result: JsonObject) {
        if (result["reset"]?.jsonPrimitive?.booleanOrNull == true) {
            bootstrap()
            return
        }
        db.withTransaction {
            result["revoked"]?.jsonArray?.forEach { removeList(it.jsonPrimitive.content) }
            (result["gone"] as? JsonObject)?.get("tasks")?.jsonArray?.forEach { removeTask(it.jsonPrimitive.content) }
            upsertRows(result)
            val rev = result["rev"]?.jsonPrimitive?.longOrNull
            if (rev != null && rev > currentRev()) dao.setMeta(MetaEntity(Repository.META_REV, rev.toString()))
        }
    }

    private suspend fun removeList(listId: String) {
        dao.deleteStepsOfList(listId); dao.deleteMyDayOfList(listId); dao.deleteRemindersOfList(listId)
        dao.deleteTasksOfList(listId); dao.deleteMembersOfList(listId); dao.deleteListPref(listId)
        dao.deleteList(listId)
    }

    private suspend fun removeTask(taskId: String) {
        dao.deleteStepsOfTask(taskId); dao.deleteMyDayOfTask(taskId); dao.deleteReminderOfTask(taskId)
        dao.deleteTask(taskId)
    }

    /** Stores server rows, then puts back edits still waiting in the outbox. */
    private suspend fun upsertRows(o: JsonObject) {
        fun rows(key: String) = o[key]?.jsonArray?.map { it.jsonObject } ?: emptyList()
        val lists = rows("lists").map(ServerRows::list).map { overlayList(it) }
        dao.upsertLists(lists)
        dao.upsertMembers(rows("members").map(ServerRows::member))
        dao.upsertTasks(rows("tasks").map(ServerRows::task).map { overlayTask(it) })
        dao.upsertSteps(rows("steps").map(ServerRows::step).map { overlayStep(it) })
        val me = dao.meta(Repository.META_USER_ID)
        dao.upsertReminders(rows("reminders").filter { it.str("user_id") == me }.map(ServerRows::reminder))
        dao.upsertMyDay(rows("my_day").filter { it.str("user_id") == me }.map(ServerRows::myDay))
        dao.upsertListPrefs(rows("list_prefs").filter { it.str("user_id") == me }.map(ServerRows::listPref).map { overlayPref(it) })
        dao.upsertGroups(rows("groups").map(ServerRows::group).map { overlayGroup(it) })
    }

    private fun JsonObject.str(key: String) = (this[key] as? JsonPrimitive)?.contentOrNull

    private suspend fun pending(id: String, entity: SyncEntity): List<Pair<SyncOp?, Map<String, JsonElement>>> =
        dao.outboxFor(id).filter { it.entity == entity.wire }.map { SyncOp.of(it.op) to parse(it.values) }

    private suspend fun overlayTask(row: TaskEntity) =
        pending(row.id, SyncEntity.TASK).fold(row) { acc, (op, v) ->
            when (op) {
                SyncOp.UPDATE -> ServerRows.applyToTask(acc, v)
                SyncOp.DELETE -> acc.copy(deleted = true)
                SyncOp.RESTORE -> acc.copy(deleted = false)
                else -> acc
            }
        }

    private suspend fun overlayStep(row: StepEntity) =
        pending(row.id, SyncEntity.STEP).fold(row) { acc, (op, v) ->
            when (op) {
                SyncOp.UPDATE -> ServerRows.applyToStep(acc, v)
                SyncOp.DELETE -> acc.copy(deleted = true)
                else -> acc
            }
        }

    private suspend fun overlayList(row: ListEntity) =
        pending(row.id, SyncEntity.LIST).fold(row) { acc, (op, v) ->
            when (op) {
                SyncOp.UPDATE -> ServerRows.applyToList(acc, v)
                SyncOp.DELETE -> acc.copy(deleted = true)
                else -> acc
            }
        }

    private suspend fun overlayPref(row: ListPrefEntity) =
        pending(row.listId, SyncEntity.LIST_PREF).fold(row) { acc, (op, v) ->
            if (op == SyncOp.UPDATE || op == SyncOp.CREATE) ServerRows.applyToPref(acc, v) else acc
        }

    private suspend fun overlayGroup(row: GroupEntity) =
        pending(row.id, SyncEntity.GROUP).fold(row) { acc, (op, v) ->
            when (op) {
                SyncOp.UPDATE, SyncOp.CREATE -> ServerRows.applyToGroup(acc, v)
                SyncOp.DELETE -> acc.copy(deleted = true)
                else -> acc
            }
        }

    private fun parse(text: String): Map<String, JsonElement> =
        Json.parseToJsonElement(text).jsonObject

    /**
     * Sends queued changes in order until the outbox is empty.
     *
     * A batch Home Assistant could not take at all (Do-able reloading, a server error) stays
     * queued and is sent again on the next connection, with the same client_id, so it is applied
     * once. Only a batch the server calls malformed is dropped. When the server refuses a batch
     * or single changes, this phone loads everything again afterwards, so it shows what the
     * server kept instead of edits nobody else will ever see.
     */
    private suspend fun flushOutbox() {
        var resync = false
        while (true) {
            val all = dao.outbox()
            if (all.isEmpty()) break
            val batch = all.first().batchId?.let { id -> all.filter { it.batchId == id } }
                ?: all.takeWhile { it.batchId == null }.take(MAX_BATCH).also {
                    dao.assignBatch(it.map { op -> op.seq }, UUID.randomUUID().toString())
                }
            val batchId = dao.outbox().first().batchId!!
            val ops = buildJsonArray {
                for (op in batch) add(
                    buildJsonObject {
                        put("op", op.op)
                        put("entity", op.entity)
                        put("id", op.entityId)
                        put("values", parse(op.values).let(::JsonObject))
                        put("base", parse(op.base).let(::JsonObject))
                    },
                )
            }
            val result = try {
                socket.call("doable/mutate", mapOf("client_id" to JsonPrimitive(batchId), "ops" to ops)).jsonObject
            } catch (e: CommandException) {
                if (e.code != MALFORMED) throw e // try again later; the outbox keeps it
                // The server can never take this batch. Drop it rather than retry forever.
                Log.w(TAG, "Batch refused: ${e.message}")
                dao.deleteOutbox(batch.map { it.seq })
                resync = true
                continue
            }
            db.withTransaction {
                dao.deleteOutbox(batch.map { it.seq })
                val results = result["results"]?.jsonArray ?: JsonArray(emptyList())
                results.forEachIndexed { i, r ->
                    if (handleResult(batch[i].entity, batch[i].entityId, r.jsonObject)) resync = true
                }
            }
        }
        if (resync) bootstrap()
    }

    /** Applies one op's result; true when the server refused the op. */
    private suspend fun handleResult(entity: String, id: String, r: JsonObject): Boolean {
        when (r["status"]?.jsonPrimitive?.content) {
            "conflict" -> {
                val current = r["current"] as? JsonObject ?: return false
                when (SyncEntity.of(entity)) {
                    SyncEntity.TASK -> {
                        val task = overlayTask(ServerRows.task(current))
                        dao.upsertTasks(listOf(task))
                        val text = if (r["reason"]?.jsonPrimitive?.contentOrNull == "deleted") {
                            "“${task.title}” was deleted by someone else."
                        } else {
                            "Someone else changed “${task.title}” first. Their version was kept."
                        }
                        dao.addNotice(text, task.id)
                    }
                    SyncEntity.STEP -> dao.upsertSteps(listOf(overlayStep(ServerRows.step(current))))
                    SyncEntity.LIST -> dao.upsertLists(listOf(overlayList(ServerRows.list(current))))
                    else -> Unit
                }
            }
            "error" -> {
                Log.w(TAG, "Change to $entity $id refused: ${r["error"]}")
                return true
            }
        }
        return false
    }

    companion object {
        private const val TAG = "DoableSync"
        private const val MAX_BATCH = 200
        /** HA's error code for a command whose message does not fit its schema. */
        private const val MALFORMED = "invalid_format"
    }
}
