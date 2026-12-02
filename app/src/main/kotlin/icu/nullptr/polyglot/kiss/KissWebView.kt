package icu.nullptr.polyglot.kiss

import android.app.Activity
import android.content.Context
import android.content.Intent
import android.graphics.Color
import android.graphics.RectF
import android.net.Uri
import android.util.Base64
import android.view.MotionEvent
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.webkit.JavaScriptReplyProxy
import androidx.webkit.WebViewCompat
import androidx.webkit.WebViewFeature
import icu.nullptr.polyglot.module
import okhttp3.Call
import okhttp3.Callback
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.Response
import org.json.JSONObject
import java.io.IOException

internal class KissWebView(
    context: Context,
    private val player: Boolean = false,
    private val onPlayerMessage: (JSONObject) -> Unit = {},
    private val onOptionsTheme: (JSONObject) -> Unit = {},
    private val onOptionsDirty: () -> Unit = {},
) : WebView(context) {
    private val calls = mutableMapOf<Int, Call>()
    private var playerChannel: JavaScriptReplyProxy? = null
    private var regions = emptyList<RectF>()
    private var disposed = false

    init {
        setBackgroundColor(if (player) Color.TRANSPARENT else Color.BLACK)
        settings.javaScriptEnabled = true
        settings.domStorageEnabled = true
        settings.allowFileAccess = false
        settings.allowContentAccess = false
        isVerticalScrollBarEnabled = !player
        webViewClient = object : WebViewClient() {
            override fun shouldInterceptRequest(view: WebView, request: WebResourceRequest): WebResourceResponse? {
                val url = request.url
                if (!url.isLocal()) return null
                val path = when {
                    url.path == "/watch" || url.path?.startsWith("/shorts/") == true -> "watch.html"
                    else -> url.path.orEmpty().removePrefix("/")
                }
                if (path.split('/').any { it == ".." }) return notFound()
                val stream = try { module.res.assets.open("kiss/$path") } catch (_: IOException) { return notFound() }
                val mime = when (path.substringAfterLast('.')) {
                    "mjs", "js" -> "text/javascript"
                    "css" -> "text/css"
                    "wasm" -> "application/wasm"
                    "json" -> "application/json"
                    "png" -> "image/png"
                    "jpg" -> "image/jpeg"
                    "svg" -> "image/svg+xml"
                    "ico" -> "image/x-icon"
                    "html" -> "text/html"
                    else -> "application/octet-stream"
                }
                return WebResourceResponse(mime, if (mime.startsWith("text/")) "UTF-8" else null, 200, "OK", headers, stream)
            }

            override fun shouldOverrideUrlLoading(view: WebView, request: WebResourceRequest): Boolean {
                if (request.url.isLocal()) return false
                if (request.isForMainFrame && request.hasGesture()) open(request.url)
                return true
            }
        }
        check(WebViewFeature.isFeatureSupported(WebViewFeature.WEB_MESSAGE_LISTENER)) { "Update Android System WebView" }
        WebViewCompat.addWebMessageListener(this, "KissAndroid", setOf(ORIGIN)) { _, message, _, mainFrame, reply ->
            if (!mainFrame || disposed) return@addWebMessageListener
            val json = message.data?.let { runCatching { JSONObject(it) }.getOrNull() } ?: return@addWebMessageListener
            when (json.optString("type")) {
                "fetch" -> fetch(json, reply)
                "cancelFetch" -> calls.remove(json.optInt("id"))?.cancel()
                "open" -> open(Uri.parse(json.optString("url")))
                "optionsTheme" -> onOptionsTheme(json)
                "optionsDirty" -> onOptionsDirty()
                "regions" -> {
                    val items = json.getJSONArray("regions")
                    val scale = json.optDouble("scale", 1.0).toFloat()
                    regions = List(items.length()) { index ->
                        val item = items.getJSONArray(index)
                        RectF(item.getDouble(0).toFloat() * scale, item.getDouble(1).toFloat() * scale,
                            item.getDouble(2).toFloat() * scale, item.getDouble(3).toFloat() * scale)
                    }
                }
                else -> if (player) {
                    if (json.optString("type") == "ready") playerChannel = reply
                    onPlayerMessage(json)
                }
            }
        }
    }

    fun load(path: String) {
        playerChannel = null
        regions = emptyList()
        loadUrl("$ORIGIN/$path")
    }

    fun playerState(state: JSONObject) {
        state.put("type", "player")
        playerChannel?.postMessage(state.toString())
    }

    override fun dispatchTouchEvent(event: MotionEvent): Boolean {
        // The transparent WebView is above the player, but only KISS controls consume gestures.
        if (player && event.actionMasked == MotionEvent.ACTION_DOWN && regions.none { it.contains(event.x, event.y) }) return false
        return super.dispatchTouchEvent(event)
    }

    override fun destroy() {
        disposed = true
        calls.values.forEach(Call::cancel)
        calls.clear()
        playerChannel = null
        super.destroy()
    }

    private fun open(uri: Uri) {
        if (uri.isLocal()) {
            if (uri.path == "/options.html") {
                val activity = context as? Activity ?: return
                if (player) KissOptions.show(activity, uri.encodedFragment) else loadUrl(uri.toString())
            }
        } else if (uri.scheme == "https") {
            runCatching { context.startActivity(Intent(Intent.ACTION_VIEW, uri)) }
        }
    }

    private fun fetch(message: JSONObject, reply: JavaScriptReplyProxy) {
        val id = message.getInt("id")
        val url = message.getString("url")
        fun send(type: String, data: JSONObject = JSONObject()) {
            post { if (!disposed && id in calls) reply.postMessage(data.put("type", type).put("id", id).toString()) }
        }
        val request = runCatching {
            require(Uri.parse(url).scheme == "https")
            val method = message.getString("method")
            val body = if (!message.isNull("body")) Base64.decode(message.getString("body"), Base64.DEFAULT).toRequestBody()
                else if (method in listOf("POST", "PUT", "PATCH", "PROPPATCH", "REPORT")) ByteArray(0).toRequestBody() else null
            val builder = Request.Builder().url(url).method(method, body)
            val values = message.getJSONArray("headers")
            for (index in 0 until values.length()) {
                val pair = values.getJSONArray(index)
                val name = pair.getString(0)
                if (!name.equals("Cookie", ignoreCase = true)) builder.header(name, pair.getString(1))
            }
            builder.build()
        }.getOrElse {
            reply.postMessage(JSONObject().put("type", "error").put("id", id).put("message", "Invalid HTTPS request").toString())
            return
        }
        val call = http.newCall(request)
        calls[id] = call
        call.enqueue(object : Callback {
            override fun onFailure(call: Call, e: IOException) = fail(call)

            override fun onResponse(call: Call, response: Response) {
                try {
                    response.use {
                        val responseHeaders = JSONObject()
                        for (name in response.headers.names()) {
                            if (!name.equals("Set-Cookie", ignoreCase = true)) responseHeaders.put(name, response.headers.values(name).joinToString(", "))
                        }
                        send("headers", JSONObject().put("status", response.code).put("statusText", response.message).put("headers", responseHeaders))
                        response.body?.byteStream()?.let { stream ->
                            val buffer = ByteArray(16 * 1024)
                            while (!call.isCanceled()) {
                                val count = stream.read(buffer)
                                if (count < 0) break
                                send("chunk", JSONObject().put("data", Base64.encodeToString(buffer, 0, count, Base64.NO_WRAP)))
                            }
                        }
                    }
                    send("done")
                } catch (_: IOException) {
                    fail(call)
                } finally {
                    post { calls.remove(id) }
                }
            }

            private fun fail(call: Call) {
                if (!call.isCanceled()) send("error", JSONObject().put("message", "HTTPS request failed"))
                post { calls.remove(id) }
            }
        })
    }

    private fun Uri.isLocal(): Boolean = scheme == "https" && host == HOST && port == -1
    private fun notFound() = WebResourceResponse("text/plain", "UTF-8", 404, "Not Found", emptyMap(), null)

    private companion object {
        const val HOST = "kiss-translator.android.invalid"
        const val ORIGIN = "https://$HOST"
        val http = OkHttpClient.Builder().followSslRedirects(false).build()
        val headers = mapOf(
            "Content-Security-Policy" to "default-src 'self'; script-src 'self' 'wasm-unsafe-eval'; style-src 'self' 'unsafe-inline' https:; img-src 'self' https: data: blob:; font-src 'self' https: data:; connect-src 'self' https:; worker-src 'self' blob:; media-src 'self' blob:; frame-src 'self'; object-src 'none'",
            "Cross-Origin-Opener-Policy" to "same-origin",
            "Cross-Origin-Embedder-Policy" to "credentialless",
        )
    }
}
