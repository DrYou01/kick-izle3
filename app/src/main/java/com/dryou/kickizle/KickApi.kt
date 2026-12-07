package com.dryou.kickizle

import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import org.json.JSONArray
import org.json.JSONObject

data class Stream(
    val slug: String,
    val title: String,
    val streamer: String,
    val viewers: Int,
    val language: String,
    val thumb: String?,
    val avatar: String?,
    val category: String?,
    val live: Boolean = true,
)

object KickApi {
    val languages = listOf(
        "all" to "Hepsi", "tr" to "Türkçe", "en" to "English", "es" to "Español",
        "pt" to "Português", "ru" to "Русский", "de" to "Deutsch", "fr" to "Français",
        "ar" to "العربية", "ja" to "日本語", "ko" to "한국어",
    )

    private fun JSONObject.firstString(vararg keys: String): String? {
        for (k in keys) {
            val v = opt(k)
            if (v is String && v.isNotBlank() && v != "null") return v
        }
        return null
    }

    var diag: String = ""

    private fun fail(status: Int, body: String): Nothing =
        throw Exception("HTTP $status: ${body.replace("\n", " ").take(200)}")

    // ---------------- Tüm canlı yayınlar (dile göre) ----------------
    private val langNames = mapOf(
        "tr" to listOf("tr", "turkish", "türkçe", "turkce"),
        "en" to listOf("en", "english"),
        "es" to listOf("es", "spanish", "español", "espanol"),
        "pt" to listOf("pt", "portuguese", "português", "portugues"),
        "ru" to listOf("ru", "russian", "русский"),
        "de" to listOf("de", "german", "deutsch"),
        "fr" to listOf("fr", "french", "français", "francais"),
        "ar" to listOf("ar", "arabic", "العربية"),
        "ja" to listOf("ja", "japanese", "日本語"),
        "ko" to listOf("ko", "korean", "한국어"),
    )

    private fun langCode(raw: String): String {
        val l = raw.trim().lowercase()
        if (l.isEmpty()) return ""
        for ((code, names) in langNames) if (l in names || l.startsWith("$code-") || l.startsWith("${code}_")) return code
        return l
    }

    suspend fun live(lang: String): List<Stream> = coroutineScope {
        val codes = if (lang == "all") langNames.keys.toList() else listOf(lang)
        val results = codes.map { c -> async { runCatching { fetchLive(c) } } }.awaitAll()
        val ok = results.mapNotNull { it.getOrNull() }.flatten()
        if (ok.isEmpty()) {
            val err = results.firstNotNullOfOrNull { it.exceptionOrNull() }
            if (err != null) throw err
        }
        ok.distinctBy { it.slug }.sortedByDescending { it.viewers }
    }

    private suspend fun fetchLive(code: String): List<Stream> {
        val out = ArrayList<Stream>()
        var seenLangs = mutableSetOf<String>()
        var total = 0
        for (page in 1..4) {
            val (st, body) = KickWeb.get("/stream/livestreams/$code?page=$page&limit=50&sort=desc")
            if (st != 200) {
                diag = "/stream/livestreams/$code -> HTTP $st, ${body.replace("\n", " ").take(200)}"
                if (page == 1) fail(st, body) else break
            }
            val arr = parseArray(body)
            if (arr.length() == 0) break
            total += arr.length()
            for (i in 0 until arr.length()) {
                val o = arr.optJSONObject(i) ?: continue
                val rawLang = o.firstString("language")
                    ?: o.optJSONObject("channel")?.firstString("language") ?: ""
                seenLangs += rawLang
                val lc = langCode(rawLang)
                if (lc.isNotEmpty() && lc != code) continue
                parseStream(o, code)?.let { out += it }
            }
            if (out.size >= 40) break
        }
        diag = "/stream/livestreams/$code: $total yayın geldi, ${out.size} eşleşti. Gelen diller: ${seenLangs.take(8)}"
        return out
    }

    private fun parseArray(body: String): JSONArray {
        val t = body.trim()
        if (t.startsWith("[")) return JSONArray(t)
        val o = JSONObject(t)
        return o.optJSONArray("data")
            ?: o.optJSONArray("livestreams")
            ?: o.optJSONObject("data")?.optJSONArray("livestreams")
            ?: JSONArray()
    }

    private fun parseStream(o: JSONObject, code: String): Stream? {
        val ch = o.optJSONObject("channel")
        val user = ch?.optJSONObject("user") ?: o.optJSONObject("user")
        // Kanal adresi: önce channel.slug, sonra kullanıcı adı. Livestream'in kendi "slug"u kanal değildir.
        val slug = ch?.firstString("slug")
            ?: o.firstString("channel_slug")
            ?: user?.firstString("username")?.lowercase()
            ?: return null
        val thumb = o.optJSONObject("thumbnail")?.firstString("src", "url") ?: o.firstString("thumbnail")
        val cat = o.optJSONArray("categories")?.optJSONObject(0)?.firstString("name")
            ?: o.optJSONObject("category")?.firstString("name")
        return Stream(
            slug = slug,
            title = o.firstString("session_title", "stream_title", "title") ?: slug,
            streamer = user?.firstString("username") ?: ch?.firstString("username") ?: slug,
            viewers = o.optInt("viewer_count", o.optInt("viewers", 0)),
            language = code,
            thumb = thumb,
            avatar = user?.firstString("profile_pic", "profilepic") ?: ch?.firstString("profile_picture"),
            category = cat,
        )
    }

    // ---------------- Takip ettiklerim ----------------
    suspend fun followed(): List<Stream> {
        val all = ArrayList<Stream>()
        var cursor = 0
        for (page in 0 until 10) {
            val (st, body) = KickWeb.get("/api/v2/channels/followed?cursor=$cursor", auth = true)
            if (st == 401 || st == 403) fail(st, "Giriş gerekli veya oturum süresi dolmuş. Çıkış yapıp tekrar giriş yap.")
            if (st != 200) fail(st, body)
            val o = JSONObject(body.trim())
            val arr = o.optJSONArray("channels") ?: JSONArray()
            for (i in 0 until arr.length()) {
                val c = arr.optJSONObject(i) ?: continue
                val slug = c.firstString("channel_slug", "slug") ?: continue
                all += Stream(
                    slug = slug,
                    title = c.firstString("session_title", "stream_title") ?: "",
                    streamer = c.firstString("user_username", "username") ?: slug,
                    viewers = c.optInt("viewer_count", 0),
                    language = "",
                    thumb = null,
                    avatar = c.firstString("profile_picture", "profilepic"),
                    category = c.firstString("category_name"),
                    live = c.optBoolean("is_live", false),
                )
            }
            val next = o.optInt("nextCursor", 0)
            if (next == 0 || arr.length() == 0) break
            cursor = next
        }
        return all.distinctBy { it.slug }
            .sortedWith(compareByDescending<Stream> { it.live }.thenByDescending { it.viewers })
    }

    // ---------------- Kanal bilgisi (oynatma adresi + sohbet odası) ----------------
    data class ChannelInfo(val playbackUrl: String?, val chatroomId: Long?)

    suspend fun channelInfo(slug: String): ChannelInfo {
        val (st, body) = KickWeb.get("/api/v2/channels/$slug", auth = true)
        if (st != 200) fail(st, body)
        val o = JSONObject(body.trim())
        val room = o.optJSONObject("chatroom")?.optLong("id", 0L)?.takeIf { it > 0 }
        return ChannelInfo(o.firstString("playback_url"), room)
    }

    /** Başarılıysa null, değilse hata metni döner. */
    suspend fun sendChat(chatroomId: Long, text: String): String? {
        if (!KickWeb.isLoggedIn()) return "Yazmak için giriş yapmalısın."
        val body = JSONObject().put("content", text).put("type", "message").toString()
        val (st, resp) = KickWeb.post("/api/v2/messages/send/$chatroomId", body)
        return if (st in 200..299) null else "Gönderilemedi (HTTP $st): ${resp.replace("\n", " ").take(140)}"
    }
}
