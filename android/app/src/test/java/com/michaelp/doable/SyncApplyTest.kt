package com.michaelp.doable

import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.michaelp.doable.auth.AuthRepository
import com.michaelp.doable.data.AppDatabase
import com.michaelp.doable.data.MetaEntity
import com.michaelp.doable.data.Repository
import com.michaelp.doable.net.HaSocket
import com.michaelp.doable.sync.SyncEngine
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import okhttp3.OkHttpClient
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assert.assertNull
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class SyncApplyTest {
    private lateinit var db: AppDatabase
    private lateinit var sync: SyncEngine
    private lateinit var repo: Repository

    @Before
    fun setUp() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        db = Room.inMemoryDatabaseBuilder(context, AppDatabase::class.java).allowMainThreadQueries().build()
        val http = OkHttpClient()
        val auth = AuthRepository(context, http)
        sync = SyncEngine(db, auth, HaSocket(http, auth))
        repo = Repository(db) {}
    }

    @After
    fun tearDown() = db.close()

    private fun json(text: String) = Json.parseToJsonElement(text).jsonObject

    private val snapshot = """
        {"lists":[{"id":"L1","name":"Groceries","owner_id":"anna","created_at":"2026-12-07T09:00:00+00:00","rev":1,"deleted":false,"expose_entity":true}],
         "members":[{"list_id":"L1","user_id":"anna","role":"owner","rev":1,"removed":false},
                    {"list_id":"L1","user_id":"ben","role":"member","rev":2,"removed":false}],
         "tasks":[{"id":"T1","list_id":"L1","title":"Milk","notes":"","important":false,"position":"a0",
                   "created_at":"2026-12-07T09:00:00+00:00","rev":3,"deleted":false}],
         "steps":[{"id":"S1","task_id":"T1","title":"Oat","done":false,"position":"a0","rev":4,"deleted":false}],
         "reminders":[{"user_id":"ben","task_id":"T1","remind_at":"2026-12-07T18:00:00+01:00","rev":5,"deleted":false},
                      {"user_id":"anna","task_id":"T1","remind_at":"2026-12-07T08:00:00+01:00","rev":6,"deleted":false}],
         "my_day":[],"list_prefs":[],"gone":{"tasks":[]},"revoked":[],"rev":6}
    """

    @Test
    fun storesRowsAndKeepsOnlyOwnReminders() = runTest {
        db.dao().setMeta(MetaEntity(Repository.META_USER_ID, "ben"))
        sync.applyChanges(json(snapshot))
        assertEquals("Milk", db.dao().task("T1")?.title)
        assertEquals("2026-12-07T18:00:00+01:00", db.dao().reminder("T1")?.remindAt)
        assertEquals("6", db.dao().meta(Repository.META_REV))
    }

    @Test
    fun revokedListIsRemoved() = runTest {
        db.dao().setMeta(MetaEntity(Repository.META_USER_ID, "ben"))
        sync.applyChanges(json(snapshot))
        sync.applyChanges(json("""{"lists":[],"members":[],"tasks":[],"steps":[],"reminders":[],"my_day":[],"list_prefs":[],"gone":{"tasks":[]},"revoked":["L1"],"rev":9}"""))
        assertNull(db.dao().list("L1"))
        assertNull(db.dao().task("T1"))
        assertNull(db.dao().step("S1"))
        assertNull(db.dao().reminder("T1"))
    }

    @Test
    fun goneTaskIsRemoved() = runTest {
        db.dao().setMeta(MetaEntity(Repository.META_USER_ID, "ben"))
        sync.applyChanges(json(snapshot))
        sync.applyChanges(json("""{"lists":[],"members":[],"tasks":[],"steps":[],"reminders":[],"my_day":[],"list_prefs":[],"gone":{"tasks":["T1"]},"revoked":[],"rev":9}"""))
        assertNull(db.dao().task("T1"))
        assertEquals("Groceries", db.dao().list("L1")?.name)
    }

    @Test
    fun pendingEditSurvivesServerUpdate() = runTest {
        db.dao().setMeta(MetaEntity(Repository.META_USER_ID, "ben"))
        sync.applyChanges(json(snapshot))
        repo.setTitle("T1", "Oat milk")
        // Someone else stars the task; our rename is still in the outbox.
        sync.applyChanges(json(snapshot.replace("\"important\":false", "\"important\":true").replace("\"rev\":6}", "\"rev\":7}")))
        val task = db.dao().task("T1")!!
        assertEquals("Oat milk", task.title)
        assertEquals(true, task.important)
        val queued = db.dao().outbox().single()
        assertEquals("""{"title":"Milk"}""", queued.base)
    }

    @Test
    fun groupsAndReorder() = runTest {
        db.dao().setMeta(MetaEntity(Repository.META_USER_ID, "ben"))
        sync.applyChanges(json(snapshot))
        val group = repo.createGroup("Shopping")
        repo.setListGroup("L1", group)
        assertEquals(group, db.dao().listPref("L1")?.groupId)
        // The server's echo of the group arrives before our list_pref change is sent: our edit stays.
        sync.applyChanges(json("""{"lists":[],"members":[],"tasks":[],"steps":[],"reminders":[],"my_day":[],
            "list_prefs":[{"user_id":"ben","list_id":"L1","group_id":null,"position":"V","rev":8,"deleted":false}],
            "groups":[{"user_id":"ben","id":"$group","name":"Shopping","position":"V","rev":8,"deleted":false}],
            "gone":{"tasks":[]},"revoked":[],"rev":8}"""))
        assertEquals(group, db.dao().listPref("L1")?.groupId)
        repo.deleteGroup(group)
        assertEquals(null, db.dao().listPref("L1")?.groupId)
        repo.reorder(listOf(Repository.OrderItem("L1", false, "z"), Repository.OrderItem(group, true, "a")))
        val l1 = db.dao().listPref("L1")?.position!!
        val g = db.dao().group(group)?.position!!
        assertEquals(true, l1 < g)
    }

    @Test
    fun resetIsNotAppliedAsRows() = runTest {
        // A reset needs the server (bootstrap); applying one offline must not wipe data silently.
        db.dao().setMeta(MetaEntity(Repository.META_USER_ID, "ben"))
        sync.applyChanges(json(snapshot))
        val before = repo.lists().first().size
        runCatching { sync.applyChanges(json("""{"reset":true,"rev":20}""")) }
        assertEquals(before, repo.lists().first().size)
    }

    @Test
    fun moveTaskDuplicateAndListStyle() = runTest {
        db.dao().setMeta(MetaEntity(Repository.META_USER_ID, "ben"))
        sync.applyChanges(json(snapshot))
        val t2 = repo.addTask("L1", "Bread")
        val t3 = repo.addTask("L1", "Eggs")
        suspend fun positions() = db.dao().tasksOfList("L1").map { it.id }
        assertEquals(listOf(t3, t2, "T1"), positions()) // new tasks go on top
        // Milk dragged to the top.
        val order = listOf("T1", t3, t2).map { id -> id to db.dao().task(id)!!.position }
        repo.moveTaskTo(order, "T1")
        assertEquals(listOf("T1", t3, t2), positions())

        repo.updateList("L1", "Food", "🛒", "green")
        val list = db.dao().list("L1")!!
        assertEquals(Triple("Food", "🛒", "green"), Triple(list.name, list.icon, list.color))

        val copy = repo.duplicateList("L1")!!
        assertEquals("Food copy", db.dao().list(copy)!!.name)
        assertEquals(listOf("Milk", "Eggs", "Bread"), db.dao().tasksOfList(copy).map { it.title })
        assertEquals(listOf("Oat"), db.dao().stepsOfTask(db.dao().tasksOfList(copy)[0].id).map { it.title })

        repo.setSort("L1", "alpha")
        assertEquals("alpha", db.dao().listPref("L1")?.sort)
    }

    @Test
    fun selectionActions() = runTest {
        db.dao().setMeta(MetaEntity(Repository.META_USER_ID, "ben"))
        sync.applyChanges(json(snapshot))
        val target = repo.createList("Other", null, null)
        val a = repo.addTask("L1", "Bread")
        val b = repo.addTask("L1", "Eggs")

        repo.setImportant(listOf(a, b), true)
        assertTrue(db.dao().task(a)!!.important && db.dao().task(b)!!.important)

        repo.copyTasks(listOf(a, b), target)
        assertEquals(listOf("Bread", "Eggs"), db.dao().tasksOfList(target).map { it.title })
        assertEquals(3, db.dao().tasksOfList("L1").size)

        repo.moveTasks(listOf(a, b), target)
        assertEquals(listOf("Bread", "Eggs", "Bread", "Eggs"), db.dao().tasksOfList(target).map { it.title })
        assertEquals(listOf("T1"), db.dao().tasksOfList("L1").map { it.id })

        repo.deleteTasks(listOf(a, b))
        assertTrue(db.dao().task(a)!!.deleted && db.dao().task(b)!!.deleted)
        repo.restoreTasks(listOf(a))
        assertFalse(db.dao().task(a)!!.deleted)
    }
}
