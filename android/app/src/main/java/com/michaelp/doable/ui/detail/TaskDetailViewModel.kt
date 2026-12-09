package com.michaelp.doable.ui.detail

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.michaelp.doable.DoableApp
import com.michaelp.doable.data.ListRow
import com.michaelp.doable.data.MemberEntity
import com.michaelp.doable.data.MyDayEntity
import com.michaelp.doable.data.ReminderEntity
import com.michaelp.doable.data.Repository
import com.michaelp.doable.data.StepEntity
import com.michaelp.doable.data.TaskEntity
import com.michaelp.doable.sync.Person
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import java.time.LocalDate
import java.time.OffsetDateTime

/** One task: what its detail screen shows, and the changes made there. */
@OptIn(ExperimentalCoroutinesApi::class)
class TaskDetailViewModel(private val app: DoableApp, private val taskId: String) : ViewModel() {
    private val repo = app.container.repo
    private val dao = repo.dao

    private fun <T> Flow<T>.state(initial: T): StateFlow<T> =
        stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), initial)

    val task: StateFlow<TaskEntity?> = dao.observeTask(taskId).state(null)
    val steps: StateFlow<List<StepEntity>> = dao.observeSteps(taskId).state(emptyList())
    val myDay: StateFlow<MyDayEntity?> = dao.observeMyDayEntry(taskId).state(null)
    val reminder: StateFlow<ReminderEntity?> = dao.observeReminder(taskId).state(null)
    val lists: StateFlow<List<ListRow>> = repo.lists().state(emptyList())
    val myId: StateFlow<String?> = dao.observeMeta(Repository.META_USER_ID).state(null)

    /** Members of the task's list, to assign it to one of them. */
    val members: StateFlow<List<MemberEntity>> = dao.observeTask(taskId)
        .map { it?.listId }
        .distinctUntilChanged()
        .flatMapLatest { listId -> listId?.let(dao::observeMembers) ?: flowOf(emptyList()) }
        .state(emptyList())

    /** HA people by id. */
    val people: StateFlow<Map<String, String>> = dao.observeMeta(Repository.META_USERS)
        .map { json -> Person.parse(json).associate { it.id to it.name } }
        .state(emptyMap())

    fun today(): String = repo.today()

    fun moveTo(listId: String) = app.launchIo { repo.moveTask(taskId, listId) }
    fun setCompleted(done: Boolean) = app.launchIo { repo.setCompleted(taskId, done) }
    fun setTitle(title: String) = app.launchIo { repo.setTitle(taskId, title) }
    fun setImportant(important: Boolean) = app.launchIo { repo.setImportant(taskId, important) }
    fun setQuantity(quantity: String?) = app.launchIo { repo.setQuantity(taskId, quantity) }
    fun setAssignee(userId: String?) = app.launchIo { repo.setAssignee(taskId, userId) }
    fun setInMyDay(on: Boolean) = app.launchIo { repo.setInMyDay(taskId, on) }
    fun setReminder(at: OffsetDateTime?) = app.launchIo { repo.setReminder(taskId, at) }
    fun setDue(due: LocalDate?) = app.launchIo { repo.setDue(taskId, due) }
    fun setNotes(notes: String) = app.launchIo { repo.setNotes(taskId, notes) }
    fun delete() = app.launchIo { repo.deleteTask(taskId) }

    /** A repeat needs a start; To Do uses today. */
    fun setRecurrence(rule: String?, hasDue: Boolean) = app.launchIo {
        repo.setRecurrence(taskId, rule)
        if (rule != null && !hasDue) repo.setDue(taskId, LocalDate.now())
    }

    fun addStep(title: String) = app.launchIo { repo.addStep(taskId, title) }
    fun setStepDone(id: String, done: Boolean) = app.launchIo { repo.setStepDone(id, done) }
    fun setStepTitle(id: String, title: String) = app.launchIo { repo.setStepTitle(id, title) }
    fun deleteStep(id: String) = app.launchIo { repo.deleteStep(id) }
}
