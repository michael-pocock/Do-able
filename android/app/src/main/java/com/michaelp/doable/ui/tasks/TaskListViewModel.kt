package com.michaelp.doable.ui.tasks

import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.michaelp.doable.DoableApp
import com.michaelp.doable.data.ListEntity
import com.michaelp.doable.data.ListPrefEntity
import com.michaelp.doable.data.ListRow
import com.michaelp.doable.data.NoticeEntity
import com.michaelp.doable.data.Repository
import com.michaelp.doable.data.ShoppingEntry
import com.michaelp.doable.data.TaskRow
import com.michaelp.doable.net.CommandException
import com.michaelp.doable.sync.MsList
import com.michaelp.doable.sync.Person
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * A list of tasks: one of my lists, a smart list (My Day, Important, Planned, Assigned) or search.
 * Holds what the screen shows and makes the changes; selection, drag and dialogs stay in the screen.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class TaskListViewModel(
    private val app: DoableApp,
    private val kind: ListKind,
    private val listId: String?,
    private val saved: SavedStateHandle,
) : ViewModel() {
    private val repo = app.container.repo
    private val dao = repo.dao
    private val sync = app.container.sync
    private val api = app.container.api

    private fun <T> Flow<T>.state(initial: T): StateFlow<T> =
        stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), initial)

    /** Moves on at midnight, so My Day empties and Planned regroups while the screen is open. */
    val today: StateFlow<String> = repo.todayFlow().state(repo.today())
    val list: StateFlow<ListEntity?> = (listId?.let(dao::observeList) ?: flowOf(null)).state(null)
    val pref: StateFlow<ListPrefEntity?> = (listId?.let(dao::observeListPref) ?: flowOf(null)).state(null)
    val lists: StateFlow<List<ListRow>> = repo.lists().state(emptyList())
    val myId: StateFlow<String?> = dao.observeMeta(Repository.META_USER_ID).state(null)

    /** Which way a swipe ticks a task off, from Settings. */
    val swipe: StateFlow<SwipeComplete> =
        dao.observeMeta(Repository.META_SWIPE_COMPLETE).map(SwipeComplete::parse).state(SwipeComplete.DEFAULT)

    /** HA people by id, for "Assigned to" on task rows. */
    val people: StateFlow<Map<String, String>> = dao.observeMeta(Repository.META_USERS)
        .map { json -> Person.parse(json).associate { it.id to it.name } }
        .state(emptyMap())

    /** What Search looks for; kept across process death like the text field it fills. */
    val query: StateFlow<String> = saved.getStateFlow(QUERY, "")
    fun setQuery(text: String) { saved[QUERY] = text }

    val tasks: StateFlow<List<TaskRow>> = combine(query, myId, today) { q, me, day -> Triple(q, me, day) }
        .flatMapLatest { (q, me, day) -> tasksFor(q, me, day) }
        .state(emptyList())

    private fun tasksFor(query: String, me: String?, today: String): Flow<List<TaskRow>> = when (kind) {
        ListKind.MY_DAY -> dao.observeMyDay(today)
        ListKind.ASSIGNED -> me?.let { dao.observeAssigned(it, today) } ?: flowOf(emptyList())
        ListKind.IMPORTANT -> dao.observeImportant(today)
        ListKind.PLANNED -> dao.observePlanned(today)
        ListKind.LIST -> dao.observeListTasks(listId ?: "", today)
        ListKind.SEARCH -> if (query.isBlank()) flowOf(emptyList()) else dao.search("%" + escapeLike(query.trim()) + "%", today)
    }

    /** Changes the server kept instead of ours. */
    val notice: StateFlow<NoticeEntity?> = dao.observeNotice().state(null)
    fun dismissNotice(id: Long) = app.launchIo { dao.dismissNotice(id) }

    private val _messages = MutableSharedFlow<String>(extraBufferCapacity = 8)
    /** Short messages for the snackbar. */
    val messages: SharedFlow<String> = _messages

    private val _refreshing = MutableStateFlow(false)
    val refreshing: StateFlow<Boolean> = _refreshing.asStateFlow()

    /** Pull down from the top: catch up now, and sync this list with To Do if it is synced there. */
    fun refresh() {
        if (_refreshing.value) return
        _refreshing.value = true
        viewModelScope.launch {
            val message = withContext(Dispatchers.IO) { sync.refreshList(if (kind == ListKind.LIST) listId else null) }
            _refreshing.value = false
            message?.let { _messages.emit(it) }
        }
    }

    private val _msList = MutableStateFlow<MsList?>(null)
    /** Whether this list syncs with Microsoft To Do (known only when I own it, it is linked and HA is reachable). */
    val msList: StateFlow<MsList?> = _msList.asStateFlow()

    init {
        if (kind == ListKind.LIST && listId != null) {
            viewModelScope.launch {
                combine(dao.observeList(listId), dao.observeMeta(Repository.META_USER_ID)) { l, me -> l?.ownerId == me }
                    .distinctUntilChanged()
                    .collectLatest { owner ->
                        if (owner) {
                            _msList.value = withContext(Dispatchers.IO) { runCatching { api.msListStatus(listId) }.getOrNull() }
                        }
                    }
            }
        }
    }

    fun setListSync(enabled: Boolean) {
        val l = _msList.value ?: return
        _msList.value = l.copy(synced = enabled)
        viewModelScope.launch {
            val outcome = withContext(Dispatchers.IO) { runCatching { api.setMsListSync(l.listId, null, enabled) } }
            val ok = outcome.isSuccess
            if (!ok) _msList.value = l
            _messages.emit(
                when {
                    (outcome.exceptionOrNull() as? CommandException)?.code == "busy" -> "Wait for the last list change to finish."
                    !ok -> "Connect to Home Assistant and try again."
                    enabled -> "This list now syncs with Microsoft To Do."
                    else -> "This list no longer syncs with Microsoft To Do. Both apps keep it."
                },
            )
        }
    }

    /** Leaves a list shared with me; [left] runs once the server has agreed. */
    fun leave(left: () -> Unit) {
        val id = listId ?: return
        viewModelScope.launch {
            val ok = runCatching { withContext(Dispatchers.IO) { api.leave(id) } }.isSuccess
            if (ok) left() else _messages.emit("Connect to Home Assistant to leave this list.")
        }
    }

    /** Copies this list and hands the copy's id to [opened]. */
    fun duplicateList(opened: (String) -> Unit) {
        val id = listId ?: return
        viewModelScope.launch { app.io { repo.duplicateList(id) }?.let(opened) }
    }

    fun addTask(text: String, quantity: String?, shopping: Boolean) {
        val due = if (kind == ListKind.PLANNED) today.value else null
        app.launchIo {
            val target = listId ?: dao.inbox()?.id ?: return@launchIo
            val (name, qty) = if (shopping && quantity == null) ShoppingEntry.parse(text) else text to quantity
            repo.addTask(
                listId = target,
                title = name,
                important = kind == ListKind.IMPORTANT,
                due = due,
                myDay = kind == ListKind.MY_DAY,
                quantity = qty,
            )
        }
    }

    suspend fun shoppingSuggestions(prefix: String) = listId?.let { repo.shoppingSuggestions(it, prefix) }.orEmpty()

    fun setCompleted(task: TaskRow) = app.launchIo { repo.setCompleted(task.id, !task.done) }
    fun toggleImportant(task: TaskRow) = app.launchIo { repo.setImportant(task.id, !task.important) }
    fun setQuantity(id: String, quantity: String?) = app.launchIo { repo.setQuantity(id, quantity) }
    fun markImportant(ids: List<String>) = app.launchIo { repo.setImportant(ids, true) }
    fun deleteTasks(ids: List<String>) = app.launchIo { repo.deleteTasks(ids) }
    fun restoreTasks(ids: List<String>) = app.launchIo { repo.restoreTasks(ids) }
    fun moveOrCopy(ids: List<String>, to: String, move: Boolean) =
        app.launchIo { if (move) repo.moveTasks(ids, to) else repo.copyTasks(ids, to) }
    fun moveTaskTo(order: List<Pair<String, String>>, movedId: String) = app.launchIo { repo.moveTaskTo(order, movedId) }

    fun setSort(sort: String?) = listId?.let { id -> app.launchIo { repo.setSort(id, sort) } }
    fun updateList(name: String, icon: String?, color: String?) = listId?.let { id -> app.launchIo { repo.updateList(id, name, icon, color) } }
    fun setListKind(id: String, type: String) = app.launchIo { repo.setListKind(id, type) }
    fun setListDedup(id: String, on: Boolean) = app.launchIo { repo.setListDedup(id, on) }
    fun deleteList() = listId?.let { id -> app.launchIo { repo.deleteList(id) } }

    private companion object {
        const val QUERY = "query"
        fun escapeLike(s: String) = s.replace("\\", "\\\\").replace("%", "\\%").replace("_", "\\_")
    }
}
