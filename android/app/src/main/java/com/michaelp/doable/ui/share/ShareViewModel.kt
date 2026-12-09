package com.michaelp.doable.ui.share

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.michaelp.doable.DoableApp
import com.michaelp.doable.data.ListEntity
import com.michaelp.doable.data.MemberEntity
import com.michaelp.doable.data.Repository
import com.michaelp.doable.net.CommandException
import com.michaelp.doable.net.HaSocket
import com.michaelp.doable.sync.Person
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.filter
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch

/** Who has a list, and the owner's changes to that (members, the HA to-do entity). */
class ShareViewModel(app: DoableApp, private val listId: String) : ViewModel() {
    private val dao = app.container.repo.dao
    private val sync = app.container.sync

    private fun <T> Flow<T>.state(initial: T): StateFlow<T> =
        stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), initial)

    val list: StateFlow<ListEntity?> = dao.observeList(listId).state(null)
    val members: StateFlow<List<MemberEntity>> = dao.observeMembers(listId).state(emptyList())
    val myId: StateFlow<String?> = dao.observeMeta(Repository.META_USER_ID).state(null)
    /** The household's HA users, as last fetched. */
    val people: StateFlow<List<Person>> = dao.observeMeta(Repository.META_USERS).map(Person::parse).state(emptyList())
    private val socket = app.container.socket
    val online: StateFlow<Boolean> =
        socket.status.map { it == HaSocket.Status.Connected }.state(socket.status.value == HaSocket.Status.Connected)

    private val _busy = MutableStateFlow(false)
    val busy: StateFlow<Boolean> = _busy.asStateFlow()
    private val _error = MutableStateFlow<String?>(null)
    val error: StateFlow<String?> = _error.asStateFlow()

    init {
        // Refresh the household list whenever we are online.
        viewModelScope.launch {
            socket.status.map { it == HaSocket.Status.Connected }
                .distinctUntilChanged()
                .filter { it }
                .collect { runCatching { sync.users() } }
        }
    }

    /** Sets who besides the owner has the list, and optionally whether HA shows it as a to-do entity. */
    fun change(newMembers: List<String>, expose: Boolean? = null) {
        _busy.value = true
        _error.value = null
        viewModelScope.launch {
            try {
                sync.share(listId, newMembers, expose)
            } catch (e: CommandException) {
                _error.value = when (e.code) {
                    "not_owner" -> "Only the owner can change who has this list."
                    "unknown_user" -> "That person is no longer a Home Assistant user."
                    else -> "Home Assistant refused the change (${e.code})."
                }
            } catch (e: Exception) {
                _error.value = "Connect to Home Assistant to change sharing."
            } finally {
                _busy.value = false
            }
        }
    }
}
