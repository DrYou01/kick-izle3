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
    suspend fun live(lang: String): List<Stream> = coroutineScope {
        val codes = if (lang == "all") languages.map { it.first }.filter { it != "all" } else listOf(lang)
        val results = codes.map { c -> async { runCatching { fetchLive(c) } } }.awaitAll()
        val ok = results.mapNotNull { it.getOrNull() }.flatten()
        if (ok.isEmpty()) {
            val err = results.firstNotNullOfOrNull { it.exceptionOrNull() }
            if (err != null) throw err
        }
        ok.distinctBy { it.slug }.sortedByDescending { it.viewers }
    }

    private suspend fun fetchLive(code: String): List<Stream> {
        val (st, body) = KickWeb.get("/stream/livestreams/$code?page=1&limit=40&sort=desc")
        diag = "/stream/livestreams/$code -> HTTP $st, ${body.replace("\n", " ").take(200)}"
        if (st != 200) fail(st, body)
        val t = body.trim()
        val arr: JSONArray = if (t.startsWith("[")) JSONArray(t) else {
            val o = JSONObject(t)
            o.optJSONArray("data")
                ?: o.optJSONArray("livestreams")
                ?: o.optJSONObject("data")?.optJSONArray("livestreams")
                ?: JSONArray()
        }
        val out = ArrayList<Stream>()
        for (i in 0 until arr.length()) {
            val o = arr.optJSONObject(i) ?: continue
            val ch = o.optJSONObject("channel")
            val user = ch?.optJSONObject("user")
            val slug = ch?.firstString("slug") ?: o.firstString("slug", "channel_slug") ?: continue
            val lang = o.firstString("language") ?: ""
            if (lang.isNotBlank() && !lang.equals(code, true)) continue
            val thumb = o.optJSONObject("thumbnail")?.firstString("src", "url") ?: o.firstString("thumbnail")
            val cat = o.optJSONArray("categories")?.optJSONObject(0)?.firstString("name")
                ?: o.optJSONObject("category")?.firstString("name")
            out += Stream(
                slug = slug,
                title = o.firstString("session_title", "stream_title", "title") ?: slug,
                streamer = user?.firstString("username") ?: ch?.firstString("username") ?: slug,
                viewers = o.optInt("viewer_count", 0),
                language = lang.ifBlank { code },
                thumb = thumb,
                avatar = user?.firstString("profile_pic", "profilepic") ?: ch?.firstString("profile_picture"),
                category = cat,
            )
        }
        return out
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

    // ---------------- Oynatma adresi ----------------
    suspend fun playbackUrl(slug: String): String? {
        val (st, body) = KickWeb.get("/api/v2/channels/$slug", auth = true)
        if (st != 200) fail(st, body)
        return JSONObject(body.trim()).firstString("playback_url")
    }
}
