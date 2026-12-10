package com.michaelp.doable.sync

import androidx.room.withTransaction
import com.michaelp.doable.data.AppDatabase
import com.michaelp.doable.data.Repository
import com.michaelp.doable.data.ServerRows
import com.michaelp.doable.net.HaSocket
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive

/**
 * One-off server calls the screens make: people, sharing, settings, leaving a list, the
 * recycle bin and Microsoft To Do. All need a connection; none is queued offline.
 *
 * Locking rule: a call that writes Room from the server's answer runs under the sync
 * engine's lock ([SyncEngine.locked]), so it can't interleave with a sync round. Calls that
 * only read from or write to the server don't take it.
 */
class HaApi(
    private val db: AppDatabase,
    private val socket: HaSocket,
    private val engine: SyncEngine,
) {
    private val dao = db.dao()

    /** People who can be added to lists. */
    suspend fun users(): List<Person> = engine.locked {
        engine.ensureConnected()
        engine.refreshUsers()
        Person.parse(dao.meta(Repository.META_USERS))
    }

    /**
     * Sets who besides the owner has a list (owner only). Sharing changes are not queued
     * offline: they take effect for other people at once, so they need the server.
     */
    suspend fun share(listId: String, userIds: List<String>, exposeEntity: Boolean? = null) = engine.locked {
        engine.ensureConnected()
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

    /** Leaves a list someone else shared with me; it disappears from this phone at once. */
    suspend fun leave(listId: String) = engine.locked {
        engine.ensureConnected()
        socket.call("doable/leave", mapOf("list_id" to JsonPrimitive(listId)))
        db.withTransaction { engine.removeList(listId) }
    }

    /** Saves my default sharing for new lists (the server applies it when a new list arrives). */
    suspend fun setDefaultSharing(sharing: DefaultSharing) = setSettings(sharing.toValues())

    /** All my settings kept in HA (doable/settings). */
    suspend fun settings(): JsonObject {
        engine.ensureConnected()
        return socket.call("doable/settings").jsonObject["settings"] as? JsonObject ?: JsonObject(emptyMap())
    }

    /** Changes some of my settings kept in HA. */
    suspend fun setSettings(values: Map<String, JsonElement>) {
        engine.ensureConnected()
        socket.call("doable/settings", mapOf("values" to JsonObject(values)))
    }

    /** A list's recycle bin, newest first. */
    suspend fun deletedTasks(listId: String): List<DeletedTask> {
        engine.ensureConnected()
        return DeletedTask.parse(socket.call("doable/deleted_tasks", mapOf("list_id" to JsonPrimitive(listId))).jsonObject)
    }

    /** Microsoft To Do commands (doable/ms/status, link, unlink, sync, ...). */
    suspend fun microsoft(command: String, args: Map<String, JsonElement> = emptyMap()): JsonObject {
        engine.ensureConnected()
        return socket.call("doable/ms/$command", args).jsonObject
    }

    /** My To Do lists and whether each is synced into Do-able. */
    suspend fun msLists(): List<MsList> = MsList.parse(microsoft("lists"))

    /** Whether one of my Do-able lists syncs with To Do. */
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
        if (removed && listId == null) engine.syncOnce()
        return removed
    }
}
