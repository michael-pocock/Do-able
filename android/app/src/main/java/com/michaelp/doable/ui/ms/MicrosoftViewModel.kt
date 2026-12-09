package com.michaelp.doable.ui.ms

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.michaelp.doable.DoableApp
import com.michaelp.doable.net.CommandException
import com.michaelp.doable.sync.MsList
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonPrimitive

/** What the Microsoft To Do screen shows. [status] is null until it first loads. */
data class MsScreenState(
    val status: MsStatus? = null,
    val lists: List<MsList> = emptyList(),
    val error: String? = null,
    val busy: Boolean = false,
    /** A list is being switched on or off; the switches wait. */
    val switching: Boolean = false,
)

/** Linking a Microsoft account, its sync status, and which To Do lists sync. */
class MicrosoftViewModel(app: DoableApp) : ViewModel() {
    private val sync = app.container.sync
    private val _state = MutableStateFlow(MsScreenState())
    val state: StateFlow<MsScreenState> = _state.asStateFlow()
    private var polling: Job? = null

    init { refresh() }

    private suspend fun load() {
        runCatching { MsStatus.parse(sync.microsoft("status")) }
            .onSuccess { s -> _state.update { it.copy(status = s, error = null) } }
            .onFailure { _state.update { it.copy(error = "Connect to Home Assistant to see Microsoft To Do sync.") } }
        if (_state.value.status?.linked == true) {
            runCatching { sync.msLists() }.onSuccess { l -> _state.update { it.copy(lists = l) } }
        }
    }

    /** Loads now, then polls while a sign-in code is waiting or a sync round is running. */
    fun refresh() {
        polling?.cancel()
        polling = viewModelScope.launch {
            load()
            while (true) {
                val s = _state.value.status
                if (s == null || !(s.code != null || s.syncing)) break
                delay(3_000)
                load()
            }
        }
    }

    /** [convert] keeps the Do-able list (and its sharing) and only stops syncing it. */
    fun switchList(list: MsList, enabled: Boolean, convert: Boolean = false) {
        if (_state.value.switching) return
        _state.update { s -> s.copy(switching = true, lists = s.lists.map { if (it == list) it.copy(synced = enabled) else it }) }
        viewModelScope.launch {
            try {
                if (convert && list.listId != null) sync.setMsListSync(list.listId, null, false)
                else sync.setMsListSync(null, list.remoteId, enabled)
            } catch (e: CommandException) {
                _state.update { it.copy(error = if (e.code == "busy") "Wait for the last list change to finish." else e.message) }
            } catch (e: Exception) {
                _state.update { it.copy(error = "Couldn't change “${list.name}”. Connect to Home Assistant and try again.") }
            }
            _state.update { it.copy(switching = false) }
            refresh() // reload, and keep the switches locked while the list is brought in
        }
    }

    fun link() = run("link", refreshAfter = true)
    fun syncNow() = run("sync", refreshAfter = true)
    fun setPaused(paused: Boolean) = run("pause", mapOf("paused" to JsonPrimitive(paused)), refreshAfter = true)
    fun unlink() = run("unlink")

    private fun run(command: String, args: Map<String, JsonElement> = emptyMap(), refreshAfter: Boolean = false) {
        viewModelScope.launch {
            _state.update { it.copy(busy = true) }
            var ok = false
            try {
                sync.microsoft(command, args)
                ok = true
            } catch (e: CommandException) {
                _state.update { it.copy(error = e.message) }
            } catch (e: Exception) {
                _state.update { it.copy(error = "Connect to Home Assistant and try again.") }
            }
            if (ok && refreshAfter) refresh()
            load()
            _state.update { it.copy(busy = false) }
        }
    }
}
