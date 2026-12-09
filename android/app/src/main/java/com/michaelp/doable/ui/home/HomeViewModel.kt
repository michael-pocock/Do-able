package com.michaelp.doable.ui.home

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.michaelp.doable.DoableApp
import com.michaelp.doable.data.GroupEntity
import com.michaelp.doable.data.ListRow
import com.michaelp.doable.data.MetaEntity
import com.michaelp.doable.data.Repository
import com.michaelp.doable.data.SmartCounts
import com.michaelp.doable.sync.SyncEngine
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch

private const val META_COLLAPSED = "collapsed_groups"

/** Home's data (lists, groups, counts, sync status) and the changes made from it. */
@OptIn(ExperimentalCoroutinesApi::class)
class HomeViewModel(private val app: DoableApp) : ViewModel() {
    private val repo = app.container.repo

    private fun <T> Flow<T>.state(initial: T): StateFlow<T> =
        stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), initial)

    val lists: StateFlow<List<ListRow>> = repo.lists().state(emptyList())
    val groups: StateFlow<List<GroupEntity>> = repo.groups().state(emptyList())
    val counts: StateFlow<SmartCounts> = repo.smartCounts().state(SmartCounts(0, 0, 0))
    val assignedCount: StateFlow<Int> = repo.dao.observeMeta(Repository.META_USER_ID)
        .flatMapLatest { me -> me?.let { repo.dao.observeAssignedCount(it) } ?: flowOf(0) }
        .state(0)
    val sync: StateFlow<SyncEngine.State> = app.container.sync.state
    val pending: StateFlow<Int> = repo.dao.observeOutboxSize().state(0)
    val userName: StateFlow<String?> = repo.dao.observeMeta(Repository.META_USER_NAME).state(null)

    /** Ids of the groups the person has folded away. */
    val collapsed: StateFlow<Set<String>> = repo.dao.observeMeta(META_COLLAPSED)
        .map { text -> text?.split(',')?.filter { it.isNotEmpty() }?.toSet() ?: emptySet() }
        .state(emptySet())

    private suspend fun saveCollapsed(ids: Set<String>) = repo.dao.setMeta(MetaEntity(META_COLLAPSED, ids.joinToString(",")))

    fun toggleCollapsed(id: String) {
        val current = collapsed.value
        val next = if (id in current) current - id else current + id
        app.launchIo { saveCollapsed(next) }
    }

    /** A list dropped on a group's header joins that group, which opens to show where it went. */
    fun moveListIntoGroup(listId: String, groupId: String) {
        val current = collapsed.value
        val open = current - groupId
        app.launchIo {
            if (open != current) saveCollapsed(open)
            repo.setListGroup(listId, groupId)
        }
    }

    fun applyLayout(layout: HomeLayout) {
        app.launchIo { repo.applyHomeLayout(layout.top, layout.groups, layout.moves) }
    }

    /** Creates the list, then hands its id to [opened] on the main thread. */
    fun createList(name: String, icon: String?, color: String?, kind: String, opened: (String) -> Unit) {
        viewModelScope.launch { opened(app.io { repo.createList(name, icon, color, kind) }) }
    }

    fun createGroup(name: String) = app.launchIo { repo.createGroup(name) }

    fun renameGroup(id: String, name: String) = app.launchIo { repo.renameGroup(id, name) }

    fun ungroup(id: String) = app.launchIo { repo.deleteGroup(id) }

    fun signOut() = app.launchIo { app.container.signOut(app) }
}
