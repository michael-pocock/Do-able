package com.michaelp.doable.ui.tasks

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.michaelp.doable.DoableApp
import com.michaelp.doable.data.Repository
import com.michaelp.doable.sync.DeletedTask
import com.michaelp.doable.sync.Person
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

/** What the recycle bin shows. [tasks] is null while loading. */
data class RecycleBinState(
    val listName: String = "",
    val tasks: List<DeletedTask>? = null,
    val people: Map<String, String> = emptyMap(),
    val me: String? = null,
    val error: String? = null,
)

/** Loads a list's deleted tasks from the server and restores them. */
class RecycleBinViewModel(private val app: DoableApp, private val listId: String) : ViewModel() {
    private val repo = app.container.repo
    private val sync = app.container.sync
    private val _state = MutableStateFlow(RecycleBinState())
    val state: StateFlow<RecycleBinState> = _state.asStateFlow()

    init {
        viewModelScope.launch(Dispatchers.IO) {
            val listName = repo.dao.list(listId)?.name ?: ""
            val me = repo.dao.meta(Repository.META_USER_ID)
            val people = Person.parse(repo.dao.meta(Repository.META_USERS)).associate { it.id to it.name }
            _state.update { it.copy(listName = listName, me = me, people = people) }
            runCatching { sync.deletedTasks(listId) }
                .onSuccess { tasks -> _state.update { it.copy(tasks = tasks, error = null) } }
                .onFailure { _state.update { it.copy(error = "Connect to Home Assistant to see deleted tasks.") } }
        }
    }

    /** Takes [d] off the screen now; the restore itself runs in the app scope so leaving the screen can't cancel it. */
    fun restore(d: DeletedTask) {
        _state.update { s -> s.copy(tasks = s.tasks?.minus(d)) }
        app.launchIo { repo.restoreFromBin(d.task) }
    }
}
