package com.dryou.kickizle

import android.os.Handler
import android.os.Looper
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import org.json.JSONArray
import org.json.JSONObject
import java.util.UUID
import java.util.concurrent.TimeUnit

data class ChatMsg(
    val id: String,
    val user: String,
    val color: String?,
    val content: String,
    val badges: List<String>,
)

/**
 * Kick sohbetini okur. Ekim 2026'dan beri Kick, Pusher yerine Centrifugo kullanıyor:
 * 1) web.kick.com/api/v1/realtime/connection -> WebSocket adresi
 * 2) web.kick.com/api/v1/realtime/auth/connection -> misafir token
 * 3) WebSocket (Origin: https://kick.com) -> connect, subscribe chatrooms.<id>.v2
 * Geri çağrılar ana iş parçacığında gelir.
 */
class KickChat(
    private val onMessage: (ChatMsg) -> Unit,
    private val onStatus: (String) -> Unit,
) {
    private companion object {
        const val API = "https://web.kick.com/api/v1/realtime"
        const val FALLBACK_WS = "wss://realtime.us-west-2.platform.kick.com/connection/websocket"
        const val TOKEN_LIFETIME_MS = 40 * 60_000L // misafir token ~45 dk geçerli, öncesinde yenile
    }

    private val main = Handler(Looper.getMainLooper())
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
    private val http = OkHttpClient.Builder()
        .readTimeout(0, TimeUnit.MILLISECONDS)
        .build()
    private val clientId = UUID.randomUUID().toString()
    private var ws: WebSocket? = null
    private var room: Long = 0
    private var job: Job? = null
    @Volatile private var closed = false
    private var cmdId = 1

    fun connect(chatroomId: Long) {
        room = chatroomId
        closed = false
        start()
    }

    fun close() {
        closed = true
        job?.cancel()
        scope.cancel()
        main.removeCallbacksAndMessages(null)
        ws?.close(1000, null)
        ws = null
    }

    private fun status(s: String) = main.post { if (!closed) onStatus(s) }

    private fun start() {
        if (closed) return
        job?.cancel()
        job = scope.launch {
            status("Sohbete bağlanılıyor…")
            val url = try { negotiateUrl() } catch (e: Exception) { null } ?: FALLBACK_WS
            val token = try { guestToken() } catch (e: Exception) {
                status("Sohbet anahtarı alınamadı: ${e.message?.take(120)}. Yeniden deneniyor…")
                delay(5000); start(); return@launch
            }
            openSocket(url, token)
            // Token süresi dolmadan yeni bağlantı kur
            delay(TOKEN_LIFETIME_MS)
            if (!closed) { ws?.close(1000, "refresh"); ws = null; start() }
        }
    }

    private suspend fun negotiateUrl(): String? {
        val body = JSONObject()
            .put("client", JSONObject().put("id", clientId).put("type", "web"))
            .put("capabilities", JSONObject().put("accepted_providers", JSONArray().put("centrifugo")))
        val (st, resp) = KickWeb.post("$API/connection", body.toString(), auth = false)
        if (st !in 200..299) return null
        return findWss(JSONObject(resp.trim()))
    }

    private fun findWss(v: Any?): String? = when (v) {
        is String -> v.takeIf { it.startsWith("wss://") }
        is JSONObject -> v.keys().asSequence().firstNotNullOfOrNull { findWss(v.opt(it)) }
        is JSONArray -> (0 until v.length()).firstNotNullOfOrNull { findWss(v.opt(it)) }
        else -> null
    }

    private suspend fun guestToken(): String {
        val body = JSONObject().put("client_id", clientId).toString()
        val (st, resp) = KickWeb.post("$API/auth/connection", body, auth = false)
        if (st !in 200..299) throw Exception("HTTP $st ${resp.take(100)}")
        val o = JSONObject(resp.trim())
        return o.optJSONObject("data")?.optString("token")?.takeIf { it.isNotBlank() }
            ?: o.optString("token").takeIf { it.isNotBlank() }
            ?: throw Exception("yanıtta token yok")
    }

    private fun send(socket: WebSocket, o: JSONObject) { socket.send(o.toString()) }

    private fun openSocket(url: String, token: String) {
        if (closed) return
        val req = Request.Builder().url(url)
            .header("Origin", "https://kick.com")
            .header("User-Agent", KickWeb.UA)
            .build()
        ws = http.newWebSocket(req, object : WebSocketListener() {
            override fun onOpen(webSocket: WebSocket, response: Response) {
                send(webSocket, JSONObject().put("id", cmdId++)
                    .put("connect", JSONObject().put("token", token).put("name", "js")))
                send(webSocket, JSONObject().put("id", cmdId++)
                    .put("subscribe", JSONObject().put("channel", "chatrooms.$room.v2")))
            }
            override fun onMessage(webSocket: WebSocket, text: String) {
                // Centrifugo birden fazla JSON'u satır satır gönderebilir
                for (line in text.split('\n')) {
                    if (line.isNotBlank()) handle(webSocket, line.trim())
                }
            }
            override fun onFailure(webSocket: WebSocket, t: Throwable, response: Response?) {
                if (webSocket === ws) retry("Sohbet bağlantısı koptu (${response?.code ?: t.message?.take(60)})")
            }
            override fun onClosed(webSocket: WebSocket, code: Int, reason: String) {
                if (webSocket === ws) retry("Sohbet bağlantısı kapandı ($code)")
            }
        })
    }

    private fun retry(msg: String) {
        if (closed) return
        status("$msg, yeniden deneniyor…")
        main.postDelayed({ start() }, 3000)
    }

    private fun handle(socket: WebSocket, line: String) {
        val o = try { JSONObject(line) } catch (e: Exception) { return }

        // Sunucu ping'i boş nesne: {}  -> boş nesneyle cevap ver
        if (o.length() == 0) { socket.send("{}"); return }

        o.optJSONObject("error")?.let {
            status("Sohbet hatası: ${it.optString("message")} (${it.optInt("code")})")
            return
        }
        if (o.has("subscribe")) { status("Bağlandı, mesaj bekleniyor…"); return }

        val push = o.optJSONObject("push") ?: return
        val pub = push.optJSONObject("pub") ?: return
        val pubData = pub.opt("data")
        val envelope: JSONObject = when (pubData) {
            is JSONObject -> pubData
            is String -> try { JSONObject(pubData) } catch (e: Exception) { return }
            else -> return
        }
        if (!envelope.optString("event").endsWith("ChatMessageEvent")) return
        val d: JSONObject = when (val inner = envelope.opt("data")) {
            is JSONObject -> inner
            is String -> try { JSONObject(inner) } catch (e: Exception) { return }
            else -> return
        }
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
        main.post { if (!closed) onMessage(msg) }
    }
}
