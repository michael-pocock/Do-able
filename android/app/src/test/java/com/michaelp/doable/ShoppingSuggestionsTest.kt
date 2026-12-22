package com.michaelp.doable

import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.michaelp.doable.data.AppDatabase
import com.michaelp.doable.data.ListEntity
import com.michaelp.doable.data.ListKinds
import com.michaelp.doable.data.Repository
import com.michaelp.doable.data.TaskEntity
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class ShoppingSuggestionsTest {
    private lateinit var db: AppDatabase
    private lateinit var repo: Repository
    private var nextId = 0

    @Before
    fun setUp() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        db = Room.inMemoryDatabaseBuilder(context, AppDatabase::class.java).allowMainThreadQueries().build()
        repo = Repository(db) {}
    }

    @After
    fun tearDown() = db.close()

    private suspend fun list(id: String, kind: String = ListKinds.SHOPPING, deleted: Boolean = false) =
        db.dao().upsertLists(listOf(ListEntity(id = id, name = id, ownerId = "me", createdAt = "2026-12-01T09:00:00+00:00", kind = kind, deleted = deleted)))

    private suspend fun item(list: String, title: String, day: Int, quantity: String? = null, deleted: Boolean = false) =
        db.dao().upsertTasks(
            listOf(
                TaskEntity(
                    id = "T${nextId++}", listId = list, title = title, quantity = quantity, deleted = deleted,
                    createdAt = "2026-12-%02dT09:00:00+00:00".format(day),
                ),
            ),
        )

    @Test
    fun thisListComesFirstThenTheOthersByDate() = runTest {
        list("here"); list("there")
        item("here", "Milk", 1)
        item("here", "Mint", 2)
        item("there", "Mince", 8)
        item("there", "Mirin", 9)
        item("there", "Miso", 7)
        assertEquals(listOf("Mint", "Milk", "Mirin", "Mince"), repo.shoppingSuggestions("here", "mi").map { it.first })
        assertEquals(listOf("Mirin", "Mince", "Miso", "Mint"), repo.shoppingSuggestions("there", "mi").map { it.first })
    }

    @Test
    fun anItemInBothListsShowsOnceWithThisListsQuantity() = runTest {
        list("here"); list("there")
        item("here", "Milk", 1, "1")
        item("here", "Milk", 2, "2")
        item("there", "milk", 9, "6")
        assertEquals(listOf("Milk" to "2"), repo.shoppingSuggestions("here", "mi"))
        assertEquals(listOf("milk" to "6"), repo.shoppingSuggestions("there", "mi"))
    }

    @Test
    fun deletedItemsDeletedListsAndTaskListsAreLeftOut() = runTest {
        list("here"); list("gone", deleted = true); list("tasks", kind = ListKinds.TASKS)
        item("here", "Milkk", 9, deleted = true)
        item("gone", "Mint", 8)
        item("tasks", "Mix paint", 7)
        item("here", "Milk", 1)
        assertEquals(listOf("Milk"), repo.shoppingSuggestions("here", "mi").map { it.first })
    }
}
