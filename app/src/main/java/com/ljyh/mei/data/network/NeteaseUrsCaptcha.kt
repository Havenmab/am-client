package com.ljyh.mei.data.network

import android.annotation.SuppressLint
import android.app.Activity
import android.app.Dialog
import android.content.Context
import android.graphics.Color
import android.net.Uri
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.util.Log
import android.webkit.JavascriptInterface
import android.webkit.WebResourceError
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.FrameLayout
import androidx.webkit.ProfileStore
import androidx.webkit.ScriptHandler
import androidx.webkit.WebMessageCompat
import androidx.webkit.WebViewCompat
import androidx.webkit.WebViewFeature
import java.io.IOException
import java.security.MessageDigest
import java.util.Locale
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import org.json.JSONObject

/** Only the web-based behavior verification used by URS SMS login. */
internal object NeteaseUrsCaptcha {
    @SuppressLint("SetJavaScriptEnabled")
    suspend fun validate(activity: Activity, type: String, sourceNamespace: String? = null): String = withContext(Dispatchers.Main) {
        check(!activity.isFinishing && !activity.isDestroyed) { "Sign-in screen closed" }
        suspendCancellableCoroutine { continuation ->
            val profileName = sourceNamespace?.let { namespace ->
                check(WebViewFeature.isFeatureSupported(WebViewFeature.MULTI_PROFILE)) { "Isolated web profiles are unavailable" }
                captchaProfileName(namespace)
            }
            val web = WebView(activity)
            if (profileName != null) {
                ProfileStore.getInstance().getOrCreateProfile(profileName)
                WebViewCompat.setProfile(web, profileName)
            }
            val dialog = Dialog(activity)
            val handler = Handler(Looper.getMainLooper())
            var finished = false
            fun complete(value: String?, error: Throwable?) {
                handler.post {
                    if (finished) return@post
                    finished = true
                    dialog.setOnDismissListener(null)
                    dialog.dismiss()
                    web.stopLoading()
                    web.removeJavascriptInterface("JSInterface")
                    web.destroy()
                    if (profileName != null) runCatching { ProfileStore.getInstance().deleteProfile(profileName) }
                    if (continuation.isActive) {
                        if (error != null) continuation.resumeWithException(error)
                        else continuation.resume(checkNotNull(value))
                    }
                }
            }
            val bridge = CaptchaBridge(
                load = { handler.post { if (type == "1" || type == "2") web.evaluateJavascript("popupCaptcha()", null) } },
                ready = { handler.post { if (type != "1" && type != "2") web.evaluateJavascript("captchaVerify()", null) } },
                valid = { token -> complete(token, null) },
                failure = { complete(null, IOException(it)) },
            )
            web.settings.apply {
                javaScriptEnabled = true
                domStorageEnabled = true
                allowFileAccess = false
                allowContentAccess = false
            }
            web.setBackgroundColor(Color.WHITE)
            web.addJavascriptInterface(bridge, "JSInterface")
            web.webViewClient = object : WebViewClient() {
                override fun shouldOverrideUrlLoading(view: WebView, request: WebResourceRequest): Boolean {
                    val host = request.url.host.orEmpty()
                    return request.url.scheme != "https" ||
                        !(host.endsWith(".126.net") || host.endsWith(".163.com") ||
                            host.endsWith(".163yun.com"))
                }
            }
            val width = minOf(activity.resources.displayMetrics.widthPixels,
                (360 * activity.resources.displayMetrics.density).toInt())
            dialog.setContentView(web, FrameLayout.LayoutParams(width,
                (420 * activity.resources.displayMetrics.density).toInt()))
            dialog.setOnCancelListener { complete(null, IOException("安全验证已取消")) }
            dialog.setOnDismissListener { complete(null, IOException("安全验证已关闭")) }
            continuation.invokeOnCancellation { complete(null, IOException("安全验证已取消")) }
            val captchaId = when (type) {
                "1" -> "314d356dc2a24c76972661b5f37a6cdf"
                "2" -> "4ba2dc25febe4a08a5462dd88c44c1e1"
                else -> "4ee324321f2e45c788dfd4773c3a1f76"
            }
            val url = captchaUrl(captchaId)
                .appendQueryParameter("popupStyles.width", (width / activity.resources.displayMetrics.density).toString())
                .appendQueryParameter("lang", "zh-CN")
                .appendQueryParameter("mobileTimeout", "15000")
                .appendQueryParameter("defaultFallback", "true")
                .appendQueryParameter("errorFallbackCount", "3")
                .apply { if (type != "1" && type != "2") appendQueryParameter("mode", "bind") }
                .build()
            dialog.show()
            web.loadUrl(url.toString())
        }
    }
}

/** Public methods must retain their JavaScript names after release shrinking. */
internal class CaptchaBridge(
    private val load: () -> Unit,
    private val ready: () -> Unit,
    private val valid: (String) -> Unit,
    private val failure: (String) -> Unit,
) {
    @JavascriptInterface fun onLoad() = load()
    @JavascriptInterface fun onReady(width: Int, height: Int) = ready()
    @JavascriptInterface fun onError(error: String) {
        val code = runCatching { JSONObject(error).optInt("code") }.getOrDefault(0)
        failure("安全验证加载失败 [$code]")
    }
    @JavascriptInterface fun onValidate(result: String, token: String, message: String, next: String) {
        if (next != "true" && token.isNotBlank()) valid(token)
    }
}

private const val CAPTCHA_ORIGIN = "https://cstaticdun.126.net"
private const val CAPTCHA_PATH = "/api/v2/mobile.v2.13.5.html"
private const val ACCOUNT_CAPTCHA_ID = "73a18dc827b24b18ad0783701a75277d"
private const val ACCOUNT_BRIDGE = "MeiloXAccountCaptcha"

private fun captchaUrl(id: String): Uri.Builder = Uri.parse(CAPTCHA_ORIGIN + CAPTCHA_PATH)
    .buildUpon()
    .appendQueryParameter("captchaId", id)
    .appendQueryParameter("os", "android")
    .appendQueryParameter("osVer", Build.VERSION.RELEASE)
    .appendQueryParameter("sdkVer", "3.4.3")

private fun captchaProfileName(namespace: String): String = "meilox-captcha-" +
    MessageDigest.getInstance("SHA-256").digest(namespace.toByteArray()).joinToString("") { "%02x".format(it) }

private val accountCaptchaHosts = setOf(
    "cstaticdun.126.net", "cstaticdun1.126.net", "cstaticdun-v6.126.net",
    "acstatic-dun.126.net", "acstatic-dun-v6.126.net",
    "necaptcha.nosdn.127.net", "necaptcha-nosdn.126.net", "necaptcha-v6.nosdn.127.net",
)

private fun accountCaptchaResourceAllowed(url: Uri): Boolean {
    if (url.scheme != "https" || (url.port != -1 && url.port != 443) || url.userInfo != null) return false
    val host = url.host.orEmpty()
    return host.endsWith(".dun.163.com") || host.endsWith(".dun.163yun.com") || host in accountCaptchaHosts
}

/** Owns the isolated verification page embedded by the Compose account alert. */
internal class AccountCaptchaWebView(context: Context) : WebView(context) {
    private var profileName: String? = null
    private var script: ScriptHandler? = null
    private var listenerInstalled = false
    private var closed = false

    @SuppressLint("SetJavaScriptEnabled")
    fun loadChallenge(
        namespace: String,
        width: Int,
        onReady: (Int) -> Unit,
        onFailed: () -> Unit,
        onValidated: (String) -> Unit,
    ) {
        fun failed(code: Int) {
            if (closed) return
            Log.w("AccountCaptcha", "Verification content failed to load, code=$code")
            onFailed()
        }
        try {
            check(WebViewFeature.isFeatureSupported(WebViewFeature.WEB_MESSAGE_LISTENER) &&
                WebViewFeature.isFeatureSupported(WebViewFeature.DOCUMENT_START_SCRIPT) &&
                WebViewFeature.isFeatureSupported(WebViewFeature.MULTI_PROFILE))
            val name = captchaProfileName(namespace)
            ProfileStore.getInstance().getOrCreateProfile(name)
            profileName = name
            WebViewCompat.setProfile(this, name)
            settings.apply {
                javaScriptEnabled = true
                domStorageEnabled = true
                allowFileAccess = false
                allowContentAccess = false
                mixedContentMode = WebSettings.MIXED_CONTENT_NEVER_ALLOW
            }
            setBackgroundColor(Color.TRANSPARENT)
            val origins = setOf(CAPTCHA_ORIGIN)
            WebViewCompat.addWebMessageListener(this, ACCOUNT_BRIDGE, origins) { _, message, sourceOrigin, isMainFrame, _ ->
                if (closed || !isMainFrame || sourceOrigin.toString().trimEnd('/') != CAPTCHA_ORIGIN ||
                    message.type != WebMessageCompat.TYPE_STRING
                ) return@addWebMessageListener
                val event = message.data?.takeIf { it.length <= 16_384 }
                    ?.let { runCatching { JSONObject(it) }.getOrNull() } ?: return@addWebMessageListener
                val arguments = event.optJSONArray("args")
                when (event.optString("method")) {
                    "onLoad" -> evaluateJavascript("popupCaptcha()", null)
                    "onReady" -> onReady(arguments?.optInt(1) ?: 0)
                    "onError" -> failed(
                        runCatching { JSONObject(arguments?.optString(0).orEmpty()).optInt("code") }.getOrDefault(0),
                    )
                    "onValidate" -> if (arguments?.optString(0) == "true" && arguments.optString(3) != "true") {
                        val token = arguments.optString(1)
                        if (token.isNotBlank() && token.length <= 8192 && token.none { it.isISOControl() }) onValidated(token)
                    }
                }
            }
            listenerInstalled = true
            script = WebViewCompat.addDocumentStartJavaScript(this, """
                if (window === window.top) {
                    const bridge = window.$ACCOUNT_BRIDGE;
                    Object.defineProperty(window, 'JSInterface', {value: Object.freeze(
                        Object.fromEntries(['onLoad', 'onReady', 'onError', 'onValidate'].map(method =>
                            [method, (...args) => bridge.postMessage(JSON.stringify({method, args}))]))
                    )});
                    document.addEventListener('DOMContentLoaded', () => {
                        const style = document.createElement('style');
                        style.textContent = [
                            '.yidun_modal { background: transparent !important; box-shadow: none !important; }',
                            '.yidun_modal__header { display: none !important; }'
                        ].join('\n');
                        document.head.appendChild(style);
                    }, {once: true});
                }
            """.trimIndent(), origins)
            webViewClient = object : WebViewClient() {
                override fun shouldOverrideUrlLoading(view: WebView, request: WebResourceRequest): Boolean =
                    !accountCaptchaResourceAllowed(request.url) || request.isForMainFrame &&
                        (request.url.host != "cstaticdun.126.net" || request.url.path != CAPTCHA_PATH)

                override fun shouldInterceptRequest(view: WebView, request: WebResourceRequest): WebResourceResponse? =
                    if (request.url.scheme != "data" && !accountCaptchaResourceAllowed(request.url)) {
                        WebResourceResponse("text/plain", "utf-8", null)
                    } else null

                override fun onReceivedError(view: WebView, request: WebResourceRequest, error: WebResourceError) {
                    if (request.isForMainFrame) failed(error.errorCode)
                }

                override fun onReceivedHttpError(view: WebView, request: WebResourceRequest, error: WebResourceResponse) {
                    if (request.isForMainFrame) failed(error.statusCode)
                }
            }
            loadUrl(captchaUrl(ACCOUNT_CAPTCHA_ID)
                .appendQueryParameter("popupStyles.width", "$width.0")
                .appendQueryParameter("popupStyles.capBarHeight", "0px")
                .appendQueryParameter("popupStyles.capBarTextColor", "transparent")
                .appendQueryParameter("popupStyles.capBarBorderColor", "transparent")
                .appendQueryParameter("popupStyles.opacity", "0")
                .appendQueryParameter("popupStyles.radius", "0")
                .appendQueryParameter("popupStyles.paddingTop", "0")
                .appendQueryParameter("popupStyles.paddingBottom", "0")
                .appendQueryParameter("popupStyles.capPaddingTop", "0")
                .appendQueryParameter("popupStyles.capPaddingBottom", "0")
                .appendQueryParameter("popupStyles.capPaddingLeft", "0")
                .appendQueryParameter("popupStyles.capPaddingRight", "0")
                .appendQueryParameter("lang", accountCaptchaLanguage())
                .appendQueryParameter("mobileTimeout", "10000")
                .appendQueryParameter("defaultFallback", "false")
                .build().toString())
        } catch (_: Exception) {
            post { failed(0) }
        }
    }

    fun closeChallenge() {
        if (closed) return
        closed = true
        stopLoading()
        runCatching { script?.remove() }
        if (listenerInstalled) runCatching { WebViewCompat.removeWebMessageListener(this, ACCOUNT_BRIDGE) }
        destroy()
        profileName?.let { name -> runCatching { ProfileStore.getInstance().deleteProfile(name) } }
    }
}

private fun accountCaptchaLanguage(): String {
    val locale = Locale.getDefault()
    return when (locale.language) {
        "zh" -> when (locale.country) {
            "HK" -> "zh-HK"
            "TW" -> "zh-TW"
            else -> "zh-CN"
        }
        "en" -> if (locale.country == "US") "en-US" else "en-GB"
        "in" -> "id"
        "iw" -> "he"
        "nb" -> "no"
        "tl" -> "fil"
        else -> locale.language.ifBlank { "zh-CN" }
    }
}
