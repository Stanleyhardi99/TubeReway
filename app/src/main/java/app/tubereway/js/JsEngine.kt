package app.tubereway.js

import android.annotation.SuppressLint
import android.content.Context
import android.os.Handler
import android.os.Looper
import android.webkit.JavascriptInterface
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebView
import android.webkit.WebViewClient
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.withTimeout
import java.io.ByteArrayInputStream
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicLong

/**
 * A hidden WebView used only to RUN JavaScript that YouTube's own checks need: Google's BotGuard
 * (for the proof-of-origin token) and the player's stream-address function. It has no network:
 * `blockNetworkLoads` is on and every request it might make is answered empty. Whatever it needs
 * from the internet is fetched by the app through [app.tubereway.net.Front] and handed in.
 *
 * Large inputs (a 2.5 MB player script) are not pasted into the code: JavaScript takes them with
 * `Host.take(key)`.
 */
class JsEngine private constructor(private val web: WebView) {
    class JsError(m: String) : Exception(m)

    private val main = Handler(Looper.getMainLooper())
    private val waiting = ConcurrentHashMap<String, CompletableDeferred<String>>()
    private val blobs = ConcurrentHashMap<String, String>()
    private val ids = AtomicLong()

    @Suppress("unused")
    private inner class Host {
        @JavascriptInterface fun done(id: String, ok: Boolean, value: String) {
            val d = waiting.remove(id) ?: return
            if (ok) d.complete(value) else d.completeExceptionally(JsError(value.take(400)))
        }
        @JavascriptInterface fun take(key: String): String = blobs.remove(key) ?: ""
    }

    /** Hands [value] to the next `Host.take(key)` call. */
    fun put(key: String, value: String) { blobs[key] = value }

    /** Runs [body] (the body of an async JS function; `return` its string result) and returns that result. */
    suspend fun run(body: String, timeoutMs: Long = 60_000): String {
        val id = "j" + ids.incrementAndGet()
        val d = CompletableDeferred<String>()
        waiting[id] = d
        val js = "(async function(){try{const r=await (async function(){$body})();Host.done('$id',true,String(r));}" +
            "catch(e){Host.done('$id',false,String((e&&e.stack)||e));}})();"
        main.post { web.evaluateJavascript(js, null) }
        return try { withTimeout(timeoutMs) { d.await() } } finally { waiting.remove(id) }
    }

    fun close() = main.post { web.destroy() }

    companion object {
        /** Creates the WebView on the main thread with [html] loaded at https://www.youtube.com/. */
        @SuppressLint("SetJavaScriptEnabled", "JavascriptInterface")
        suspend fun create(context: Context, html: String): JsEngine {
            val ready = CompletableDeferred<JsEngine>()
            Handler(Looper.getMainLooper()).post {
                try {
                    if (app.tubereway.BuildConfig.DEBUG) WebView.setWebContentsDebuggingEnabled(true)
                    val w = WebView(context.applicationContext)
                    w.settings.javaScriptEnabled = true
                    w.settings.blockNetworkLoads = true
                    w.settings.allowFileAccess = false
                    w.settings.allowContentAccess = false
                    w.settings.domStorageEnabled = false
                    w.settings.userAgentString = UA
                    val e = JsEngine(w)
                    w.addJavascriptInterface(e.Host(), "Host")
                    if (app.tubereway.BuildConfig.DEBUG) w.webChromeClient = object : android.webkit.WebChromeClient() {
                        override fun onConsoleMessage(m: android.webkit.ConsoleMessage): Boolean {
                            android.util.Log.d("TubeRewayJs", "${m.messageLevel()} ${m.message().take(300)} @${m.lineNumber()}")
                            return true
                        }
                    }
                    w.webViewClient = object : WebViewClient() {
                        override fun onPageFinished(view: WebView, url: String) {
                            if (app.tubereway.BuildConfig.DEBUG) android.util.Log.d("TubeRewayJs", "page finished $url")
                            if (url.startsWith("https://" + app.tubereway.net.H.YT)) ready.complete(e)
                        }
                        // Everything the page itself might fetch is answered empty. ⚠ Not the page: answering its
                        // own load leaves the WebView on about:blank and no script ever runs (measured on the emulator).
                        override fun shouldInterceptRequest(view: WebView, request: WebResourceRequest): WebResourceResponse? =
                            if (request.isForMainFrame || request.url.scheme == "blob" || request.url.scheme == "data") null
                            else WebResourceResponse("text/plain", "utf-8", 204, "No Content", emptyMap(), ByteArrayInputStream(ByteArray(0)))
                    }
                    w.loadDataWithBaseURL("https://" + app.tubereway.net.H.YT + "/", html, "text/html", "utf-8", null)
                } catch (t: Throwable) {
                    ready.completeExceptionally(t) // no WebView on this device
                }
            }
            return withTimeout(150_000) { ready.await() } // a first WebView start is slow on a cheap TV box / loaded emulator (>60 s measured)
        }

        /** A desktop Chrome, as the web player identifies itself to BotGuard. */
        const val UA = "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/131.0.0.0 Safari/537.36"
    }
}
