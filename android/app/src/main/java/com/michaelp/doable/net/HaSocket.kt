package com.michaelp.doable.net

import com.michaelp.doable.auth.AuthRepository
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.receiveAsFlow
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.int
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import java.io.IOException
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicInteger

/** A command Home Assistant answered with success = false. */
class CommandException(val code: String, message: String) : IOException("$code: $message")

/**
 * One authenticated connection to Home Assistant's websocket API.
 *
 * [connect] suspends until HA has accepted the access token. Commands are matched to
 * replies by id; subscription events arrive on the channel returned by [subscribe].
 */
class HaSocket(
    private val http: OkHttpClient,
    private val auth: AuthRepository,
) {
    enum class Status { Disconnected, Connecting, Connected }

    private val _status = MutableStateFlow(Status.Disconnected)
    val status: StateFlow<Status> = _status

    // Written by connect/close on the caller's thread, read on OkHttp's listener thread.
    @Volatile private var socket: WebSocket? = null
    @Volatile private var ready: CompletableDeferred<Unit>? = null
    private val nextId = AtomicInteger(1)
    private val pending = ConcurrentHashMap<Int, CompletableDeferred<JsonElement>>()
    private val subscriptions = ConcurrentHashMap<Int, Channel<JsonObject>>()
    @Volatile private var closed = CompletableDeferred<Unit>()

    /** Completes when the current connection drops. */
    suspend fun awaitClosed() = closed.await()

    suspend fun connect() {
        if (_status.value == Status.Connected) return
        val base = auth.baseUrl ?: throw IOException("Not signed in")
        val token = auth.accessToken()
        val wsUrl = base.replaceFirst("https://", "wss://").replaceFirst("http://", "ws://") + "/api/websocket"
        val gate = CompletableDeferred<Unit>()
        ready = gate
        closed = CompletableDeferred()
        _status.value = Status.Connecting
        socket = http.newWebSocket(Request.Builder().url(wsUrl).build(), Listener(token, gate))
        try {
            awaitOrTimeout(gate, 20_000, "Home Assistant did not accept the connection in time")
        } catch (e: Exception) {
            close()
            throw e
        }
        _status.value = Status.Connected
    }

    fun close() {
        val ws = socket ?: return
        ws.close(1000, null)
        dropped(IOException("Closed"))
    }

    /** Sends a command and returns its result. */
    suspend fun call(type: String, fields: Map<String, JsonElement> = emptyMap()): JsonElement {
        val id = nextId.getAndIncrement()
        val reply = CompletableDeferred<JsonElement>()
        pending[id] = reply
        send(id, type, fields)
        return try {
            awaitOrTimeout(reply, 30_000, "No answer from Home Assistant to $type")
        } finally {
            pending.remove(id)
        }
    }

    /** Starts a subscription; returns its first result and the stream of its events. */
    suspend fun subscribe(type: String, fields: Map<String, JsonElement> = emptyMap()): Pair<JsonElement, Flow<JsonObject>> {
        val id = nextId.getAndIncrement()
        val channel = Channel<JsonObject>(Channel.UNLIMITED)
        subscriptions[id] = channel
        val reply = CompletableDeferred<JsonElement>()
        pending[id] = reply
        send(id, type, fields)
        val result = try {
            awaitOrTimeout(reply, 30_000, "No answer from Home Assistant to $type")
        } catch (e: Exception) {
            subscriptions.remove(id)
            throw e
        } finally {
            pending.remove(id)
        }
        return result to channel.receiveAsFlow()
    }

    /**
     * Waits for [deferred], or throws an IOException after [millis]. Not withTimeout: its
     * TimeoutCancellationException is a CancellationException, which callers rethrow as if
     * their own coroutine had been cancelled, so one slow answer would end live sync for good.
     */
    private suspend fun <T> awaitOrTimeout(deferred: CompletableDeferred<T>, millis: Long, message: String): T {
        var done = false
        val value = withTimeoutOrNull(millis) { deferred.await().also { done = true } }
        if (!done) throw IOException(message)
        @Suppress("UNCHECKED_CAST")
        return value as T
    }

    private fun send(id: Int, type: String, fields: Map<String, JsonElement>) {
        val message = buildJsonObject {
            put("id", id)
            put("type", type)
            fields.forEach { (k, v) -> put(k, v) }
        }
        val ws = socket ?: throw IOException("Not connected")
        if (!ws.send(message.toString())) throw IOException("Connection closed")
    }

    private fun dropped(error: Throwable) {
        socket = null
        _status.value = Status.Disconnected
        ready?.completeExceptionally(error)
        pending.values.forEach { it.completeExceptionally(error) }
        pending.clear()
        subscriptions.values.forEach { it.close(error) }
        subscriptions.clear()
        closed.complete(Unit)
    }

    /** [gate] is this connection's own, so a late message can't settle a newer connection's wait. */
    private inner class Listener(private val token: String, private val gate: CompletableDeferred<Unit>) : WebSocketListener() {
        override fun onMessage(webSocket: WebSocket, text: String) {
            val msg = runCatching { Json.parseToJsonElement(text).jsonObject }.getOrNull() ?: return
            when (msg["type"]?.jsonPrimitive?.content) {
                "auth_required" -> webSocket.send(
                    buildJsonObject { put("type", "auth"); put("access_token", token) }.toString(),
                )
                "auth_ok" -> gate.complete(Unit)
                "auth_invalid" -> {
                    auth.invalidateAccessToken()
                    gate.completeExceptionally(IOException("Home Assistant refused the access token"))
                    webSocket.close(1000, null)
                }
                "result" -> {
                    val id = msg["id"]?.jsonPrimitive?.int ?: return
                    val reply = pending[id] ?: return
                    if (msg["success"]?.jsonPrimitive?.booleanOrNull == true) {
                        reply.complete(msg["result"] ?: JsonObject(emptyMap()))
                    } else {
                        subscriptions.remove(id)?.close()
                        val error = msg["error"]?.jsonObject
                        reply.completeExceptionally(
                            CommandException(
                                error?.get("code")?.jsonPrimitive?.content ?: "unknown",
                                error?.get("message")?.jsonPrimitive?.content ?: "",
                            ),
                        )
                    }
                }
                "event" -> {
                    val id = msg["id"]?.jsonPrimitive?.int ?: return
                    val event = msg["event"] as? JsonObject ?: return
                    subscriptions[id]?.trySend(event)
                }
            }
        }

        override fun onFailure(webSocket: WebSocket, t: Throwable, response: Response?) {
            if (webSocket === socket) dropped(t)
        }

        override fun onClosed(webSocket: WebSocket, code: Int, reason: String) {
            if (webSocket === socket) dropped(IOException("Closed: $code"))
        }
    }
}
