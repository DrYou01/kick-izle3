package com.dryou.kickizle

import android.os.Handler
import android.os.Looper
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import org.json.JSONObject
import java.util.concurrent.TimeUnit

data class ChatMsg(
    val id: String,
    val user: String,
    val color: String?,
    val content: String,
    val badges: List<String>,
)

/** Kick sohbetini Pusher WebSocket üzerinden okur. Geri çağrılar ana iş parçacığında gelir. */
class KickChat(
    private val onMessage: (ChatMsg) -> Unit,
    private val onStatus: (String) -> Unit,
) {
    private companion object {
        const val URL = "wss://ws-us2.pusher.com/app/32cbd69e4b950bf97679?protocol=7&client=js&version=8.4.0&flash=false"
    }

    private val main = Handler(Looper.getMainLooper())
    private val http = OkHttpClient.Builder()
        .readTimeout(0, TimeUnit.MILLISECONDS)
        .pingInterval(25, TimeUnit.SECONDS)
        .build()
    private var ws: WebSocket? = null
    private var room: Long = 0
    @Volatile private var closed = false

    fun connect(chatroomId: Long) {
        room = chatroomId
        closed = false
        open()
    }

    fun close() {
        closed = true
        main.removeCallbacksAndMessages(null)
        ws?.close(1000, null)
        ws = null
    }

    private fun open() {
        if (closed) return
        main.post { onStatus("Sohbete bağlanılıyor…") }
        val req = Request.Builder().url(URL).header("User-Agent", KickWeb.UA).build()
        ws = http.newWebSocket(req, object : WebSocketListener() {
            override fun onMessage(webSocket: WebSocket, text: String) = handle(webSocket, text)
            override fun onFailure(webSocket: WebSocket, t: Throwable, response: Response?) {
                if (webSocket === ws) retry("Sohbet bağlantısı koptu")
            }
            override fun onClosed(webSocket: WebSocket, code: Int, reason: String) {
                if (webSocket === ws) retry("Sohbet bağlantısı kapandı")
            }
        })
    }

    private fun retry(msg: String) {
        if (closed) return
        main.post { onStatus("$msg, yeniden deneniyor…") }
        main.postDelayed({ open() }, 3000)
    }

    private fun handle(socket: WebSocket, text: String) {
        val o = try { JSONObject(text) } catch (e: Exception) { return }
        when (o.optString("event")) {
            "pusher:connection_established" -> {
                val sub = JSONObject().put("event", "pusher:subscribe")
                    .put("data", JSONObject().put("auth", "").put("channel", "chatrooms.$room.v2"))
                socket.send(sub.toString())
            }
            "pusher:subscription_succeeded" -> main.post { onStatus("") }
            "pusher:ping" -> socket.send(JSONObject().put("event", "pusher:pong").put("data", JSONObject()).toString())
            "App\\Events\\ChatMessageEvent" -> {
                val d = try { JSONObject(o.optString("data")) } catch (e: Exception) { return }
                val sender = d.optJSONObject("sender")
                val ident = sender?.optJSONObject("identity")
                val badges = ArrayList<String>()
                ident?.optJSONArray("badges")?.let { arr ->
                    for (i in 0 until arr.length()) arr.optJSONObject(i)?.optString("type")?.let { badges += it }
                }
                val msg = ChatMsg(
                    id = d.optString("id").ifBlank { System.nanoTime().toString() },
                    user = sender?.optString("username") ?: "?",
                    color = ident?.optString("color")?.takeIf { it.startsWith("#") },
                    content = d.optString("content"),
                    badges = badges,
                )
                main.post { onMessage(msg) }
            }
        }
    }
}
