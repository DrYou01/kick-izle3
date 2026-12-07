package com.dryou.kickizle

import android.annotation.SuppressLint
import android.content.Context
import android.os.Handler
import android.os.Looper
import android.webkit.CookieManager
import android.webkit.JavascriptInterface
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import org.json.JSONObject
import java.net.URLDecoder
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap

/**
 * Kick'e istekleri gizli bir WebView içinden (kick.com kaynağında fetch ile) atar.
 * Böylece Cloudflare doğrulaması ve giriş çerezleri gerçek tarayıcı gibi çalışır.
 */
object KickWeb {
    const val UA = "Mozilla/5.0 (Linux; Android 13; Pixel 7) AppleWebKit/537.36 " +
        "(KHTML, like Gecko) Chrome/124.0.0.0 Mobile Safari/537.36"

    private var webView: WebView? = null
    private val ready = CompletableDeferred<Unit>()
    private val pending = ConcurrentHashMap<String, CompletableDeferred<Pair<Int, String>>>()

    @SuppressLint("SetJavaScriptEnabled")
    fun configure(w: WebView) {
        w.settings.javaScriptEnabled = true
        w.settings.domStorageEnabled = true
        w.settings.userAgentString = UA
        w.settings.mixedContentMode = WebSettings.MIXED_CONTENT_COMPATIBILITY_MODE
        CookieManager.getInstance().setAcceptCookie(true)
        CookieManager.getInstance().setAcceptThirdPartyCookies(w, true)
    }

    fun init(context: Context) {
        if (webView != null) return
        val app = context.applicationContext
        Handler(Looper.getMainLooper()).post {
            if (webView != null) return@post
            val w = WebView(app)
            configure(w)
            w.addJavascriptInterface(Bridge(), "Android")
            w.webViewClient = object : WebViewClient() {
                override fun onPageFinished(view: WebView?, url: String?) {
                    if (!ready.isCompleted) ready.complete(Unit)
                }
            }
            webView = w
            w.onResume()
            w.loadUrl("https://kick.com/")
        }
    }

    class Bridge {
        @JavascriptInterface
        fun onResult(id: String, status: Int, body: String) {
            pending[id]?.complete(status to body)
        }
    }

    fun sessionToken(): String? {
        val cookies = CookieManager.getInstance().getCookie("https://kick.com") ?: return null
        val part = cookies.split(";").map { it.trim() }
            .firstOrNull { it.startsWith("session_token=") } ?: return null
        val raw = part.removePrefix("session_token=")
        return try { URLDecoder.decode(raw, "UTF-8") } catch (e: Exception) { raw }
    }

    fun isLoggedIn(): Boolean = !sessionToken().isNullOrBlank()

    fun logout() {
        CookieManager.getInstance().removeAllCookies(null)
        CookieManager.getInstance().flush()
    }

    /** [path] kick.com'a göreli olmalı, örn. "/api/v2/channels/xqc". */
    suspend fun get(path: String, auth: Boolean = false): Pair<Int, String> {
        withTimeout(30_000) { ready.await() }
        val id = UUID.randomUUID().toString()
        val d = CompletableDeferred<Pair<Int, String>>()
        pending[id] = d
        val headers = JSONObject().put("Accept", "application/json")
        if (auth) sessionToken()?.let { headers.put("Authorization", "Bearer $it") }
        val js = "fetch(${JSONObject.quote(path)},{headers:$headers,credentials:'include'})" +
            ".then(function(r){return r.text().then(function(t){Android.onResult(${JSONObject.quote(id)},r.status,t);});})" +
            ".catch(function(e){Android.onResult(${JSONObject.quote(id)},0,String(e));});"
        withContext(Dispatchers.Main) { webView?.evaluateJavascript(js, null) }
        return try {
            withTimeout(25_000) { d.await() }
        } finally {
            pending.remove(id)
        }
    }
}
