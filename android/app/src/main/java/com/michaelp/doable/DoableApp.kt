package com.michaelp.doable

import android.app.Application
import androidx.lifecycle.DefaultLifecycleObserver
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.ProcessLifecycleOwner
import androidx.room.Room
import com.michaelp.doable.auth.AuthRepository
import com.michaelp.doable.data.AppDatabase
import com.michaelp.doable.data.Repository
import com.michaelp.doable.net.HaSocket
import com.michaelp.doable.reminders.ReminderReceiver
import com.michaelp.doable.reminders.ReminderScheduler
import com.michaelp.doable.sync.HaApi
import com.michaelp.doable.sync.SyncEngine
import com.michaelp.doable.sync.SyncWorker
import com.michaelp.doable.update.AppUpdater
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import okhttp3.OkHttpClient
import java.util.concurrent.TimeUnit
import android.util.Log
import kotlinx.coroutines.CoroutineExceptionHandler
import kotlinx.coroutines.async

/** Everything the app shares, built once. */
class AppContainer(app: Application) {
    val http: OkHttpClient = OkHttpClient.Builder()
        .connectTimeout(15, TimeUnit.SECONDS)
        .readTimeout(30, TimeUnit.SECONDS)
        .pingInterval(30, TimeUnit.SECONDS) // nginx keeps the websocket open for 90 s
        .build()
    val auth = AuthRepository(app, http)
    val db: AppDatabase = Room.databaseBuilder(app, AppDatabase::class.java, "doable.db")
        .addMigrations(AppDatabase.MIGRATION_1_2, AppDatabase.MIGRATION_2_3, AppDatabase.MIGRATION_3_4)
        .build()
    val socket = HaSocket(http, auth)
    val sync = SyncEngine(db, auth, socket)
    val api = HaApi(db, socket, sync)
    val updater = AppUpdater(app, http)
    val reminders = ReminderScheduler(app)
    val repo = Repository(db) {
        sync.outboxChanged()
        SyncWorker.syncSoon(app)
    }

    /** Signs out and forgets this phone's copy of everything. */
    suspend fun signOut(app: Application) {
        sync.stopLive()
        auth.signOut()
        SyncWorker.cancelAll(app)
        reminders.cancelAll()
        db.clearAllTables()
    }
}

class DoableApp : Application() {
    lateinit var container: AppContainer
        private set

    private var foreground: CoroutineScope? = null

    override fun onCreate() {
        super.onCreate()
        container = AppContainer(this)
        ReminderReceiver.createChannel(this)
        watchReminders()
        ProcessLifecycleOwner.get().lifecycle.addObserver(object : DefaultLifecycleObserver {
            override fun onStart(owner: LifecycleOwner) {
                startLive()
                launchIo { container.updater.check() }
            }
            override fun onStop(owner: LifecycleOwner) {
                foreground?.cancel()
                foreground = null
                container.sync.stopLive()
            }
        })
    }

    /** Live sync while the app is on screen and signed in. */
    fun startLive() {
        if (container.auth.baseUrl == null) return
        SyncWorker.schedulePeriodic(this)
        val scope = foreground ?: CoroutineScope(SupervisorJob() + Dispatchers.IO).also { foreground = it }
        scope.launch {
            container.repo.resendHomeLayoutOnce()
            container.sync.startLive(scope)
        }
    }

    /** Keeps the phone's alarms in step with my reminders while the app's process runs. */
    private fun watchReminders() {
        ioScope.launch {
            container.db.dao().observeReminderAlarms().collect { container.reminders.sync(it) }
        }
    }

    /**
     * Work that must finish even when the screen that started it closes, such as saving an edit.
     * One scope for the whole app (not a new one per call), and a failure is logged, not lost.
     */
    val ioScope = CoroutineScope(
        SupervisorJob() + Dispatchers.IO + CoroutineExceptionHandler { _, e -> Log.e(TAG, "Background work failed", e) },
    )

    fun launchIo(block: suspend CoroutineScope.() -> Unit) {
        ioScope.launch(block = block)
    }

    /**
     * Runs [block] in [ioScope] and returns its result. The work finishes even if the caller (a
     * screen's scope) is cancelled; only the caller's use of the result is skipped then, such as
     * opening a new list after the person has already left the screen.
     */
    suspend fun <T> io(block: suspend CoroutineScope.() -> T): T = ioScope.async(block = block).await()

    private companion object {
        const val TAG = "Doable"
    }
}
