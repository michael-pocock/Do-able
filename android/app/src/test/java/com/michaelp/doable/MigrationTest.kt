package com.michaelp.doable

import androidx.room.testing.MigrationTestHelper
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.michaelp.doable.data.AppDatabase
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/**
 * Database upgrades keep the data and end at exactly the schema Room expects (app/schemas).
 * 3.json was rebuilt from 4.json and MIGRATION_3_4 (schemas weren't kept before version 4);
 * every later version's schema is exported by Room and checked into git by CI.
 */
@RunWith(AndroidJUnit4::class)
class MigrationTest {
    @get:Rule
    val helper = MigrationTestHelper(InstrumentationRegistry.getInstrumentation(), AppDatabase::class.java)

    @Test
    fun from3To4KeepsListsAndTurnsDedupOff() {
        helper.createDatabase(DB, 3).apply {
            execSQL(
                "INSERT INTO lists (id, name, owner_id, expose_entity, created_at, rev, deleted, kind) " +
                    "VALUES ('L1', 'Groceries', 'u1', 0, '2026-01-01', 5, 0, 'shopping')",
            )
            close()
        }
        val db = helper.runMigrationsAndValidate(DB, 4, true, AppDatabase.MIGRATION_3_4)
        db.query("SELECT name, kind, dedup_done FROM lists WHERE id = 'L1'").use { c ->
            c.moveToFirst()
            assertEquals("Groceries", c.getString(0))
            assertEquals("shopping", c.getString(1))
            assertEquals(0, c.getInt(2))
        }
        db.close()
    }

    private companion object {
        const val DB = "migration-test"
    }
}
