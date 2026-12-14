package com.michaelp.doable.ui.settings

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.michaelp.doable.DoableApp
import com.michaelp.doable.data.MetaEntity
import com.michaelp.doable.data.Repository
import com.michaelp.doable.net.HaSocket
import com.michaelp.doable.sync.DefaultSharing
import com.michaelp.doable.sync.Person
import com.michaelp.doable.ui.tasks.SwipeComplete
import com.michaelp.doable.update.AppRelease
import com.michaelp.doable.update.AppUpdater
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.filter
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.jsonPrimitive

/** My settings on the server; null values are not loaded yet. */
data class SettingsState(
    val sharing: DefaultSharing? = null,
    // Shared-activity notifications through the HA Companion app; both on unless switched off.
    val notifyAssigned: Boolean? = null,
    val notifyCompleted: Boolean? = null,
    val error: String? = null,
)

/** The app-update row: whether a check is running and what the last one found. */
data class UpdateCheck(val checking: Boolean = false, val outcome: String? = null)

class SettingsViewModel(private val app: DoableApp) : ViewModel() {
    private val dao = app.container.repo.dao
    private val api = app.container.api
    private val socket = app.container.socket
    val updater: AppUpdater = app.container.updater

    private fun <T> Flow<T>.state(initial: T): StateFlow<T> =
        stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), initial)

    val online: StateFlow<Boolean> =
        socket.status.map { it == HaSocket.Status.Connected }.state(socket.status.value == HaSocket.Status.Connected)

    /** The other HA users, for the default-sharing choice. */
    val people: StateFlow<List<Person>> = combine(
        dao.observeMeta(Repository.META_USERS),
        dao.observeMeta(Repository.META_USER_ID),
    ) { cached, me -> Person.parse(cached).filter { it.id != me } }.state(emptyList())

    /** Which way a swipe completes a task; kept on this phone, so it works offline. */
    val swipe: StateFlow<SwipeComplete> =
        dao.observeMeta(Repository.META_SWIPE_COMPLETE).map(SwipeComplete::parse).state(SwipeComplete.DEFAULT)

    fun setSwipe(value: SwipeComplete) =
        app.launchIo { dao.setMeta(MetaEntity(Repository.META_SWIPE_COMPLETE, value.wire)) }

    private val _state = MutableStateFlow(SettingsState())
    val state: StateFlow<SettingsState> = _state.asStateFlow()

    private val _update = MutableStateFlow(UpdateCheck())
    val update: StateFlow<UpdateCheck> = _update.asStateFlow()

    init {
        // Load (again) whenever we come online.
        viewModelScope.launch {
            socket.status.map { it == HaSocket.Status.Connected }
                .distinctUntilChanged()
                .filter { it }
                .collect { load() }
        }
    }

    private suspend fun load() {
        runCatching { api.users() }
        runCatching { api.settings() }
            .onSuccess { s ->
                _state.value = SettingsState(
                    sharing = DefaultSharing.parse(s),
                    notifyAssigned = s.flag(NOTIFY_ASSIGNED),
                    notifyCompleted = s.flag(NOTIFY_COMPLETED),
                )
            }
            .onFailure { _state.update { it.copy(error = "Couldn't load your settings.") } }
    }

    fun setNotifyAssigned(on: Boolean) =
        saveFlag(NOTIFY_ASSIGNED, on) { s, v -> s.copy(notifyAssigned = v) }

    fun setNotifyCompleted(on: Boolean) =
        saveFlag(NOTIFY_COMPLETED, on) { s, v -> s.copy(notifyCompleted = v) }

    /** Shows [value] at once and puts the old value back if the server can't be reached. */
    private fun saveFlag(key: String, value: Boolean, set: (SettingsState, Boolean?) -> SettingsState) {
        val before = _state.value
        val old = if (key == NOTIFY_ASSIGNED) before.notifyAssigned else before.notifyCompleted
        _state.update { set(it, value) }
        viewModelScope.launch {
            runCatching { api.setSettings(mapOf(key to JsonPrimitive(value))) }
                .onSuccess { _state.update { it.copy(error = null) } }
                .onFailure { _state.update { set(it, old).copy(error = SAVE_FAILED) } }
        }
    }

    fun saveSharing(next: DefaultSharing) {
        val before = _state.value.sharing
        _state.update { it.copy(sharing = next) }
        viewModelScope.launch {
            runCatching { api.setDefaultSharing(next) }
                .onSuccess { _state.update { it.copy(error = null) } }
                .onFailure { _state.update { it.copy(sharing = before, error = SAVE_FAILED) } }
        }
    }

    fun checkForUpdate() {
        _update.value = _update.value.copy(checking = true)
        viewModelScope.launch {
            val outcome = when (updater.check(force = true)) {
                AppUpdater.Outcome.UP_TO_DATE -> "You have the latest version"
                AppUpdater.Outcome.AVAILABLE -> null
                AppUpdater.Outcome.FAILED -> "Couldn't check. Try again when you're online"
                AppUpdater.Outcome.NOT_UPDATABLE -> "Test builds don't update themselves"
            }
            _update.value = UpdateCheck(checking = false, outcome = outcome)
        }
    }

    fun install(release: AppRelease) = app.launchIo { updater.install(release) }

    private companion object {
        const val NOTIFY_ASSIGNED = "notify_assigned"
        const val NOTIFY_COMPLETED = "notify_completed"
        const val SAVE_FAILED = "Couldn't save. Connect to Home Assistant and try again."

        /** A yes/no setting that is on unless it was switched off. */
        fun JsonObject.flag(key: String): Boolean =
            runCatching { this[key]?.jsonPrimitive?.booleanOrNull }.getOrNull() ?: true
    }
}
