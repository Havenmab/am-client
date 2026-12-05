package com.ljyh.mei.source.apple.web

import android.annotation.SuppressLint
import android.content.Context
import android.os.Bundle
import android.os.Message
import android.webkit.ConsoleMessage
import android.webkit.CookieManager
import android.webkit.WebChromeClient
import android.webkit.WebResourceRequest
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.lifecycle.lifecycleScope
import com.ljyh.mei.R
import com.ljyh.mei.source.api.SourceException
import com.ljyh.mei.ui.theme.MusicTheme
import dagger.hilt.android.AndroidEntryPoint
import java.util.Locale
import javax.inject.Inject
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import timber.log.Timber

/**
 * The in-app web sign-in surface: Apple's own login route runs inside a WebView, the app never sees the
 * password, and the only thing that leaves the page is the media user token cookie.
 *
 * Two paths reach a token on purpose. The page is the normal one; pasting the cookie is the escape
 * hatch for a storefront whose web sign-in refuses to render inside a WebView, which is otherwise a
 * dead end for the user.
 */
@AndroidEntryPoint
class AppleMusicLoginActivity : ComponentActivity() {
    @Inject lateinit var session: WebAppleMusicSession

    private val failed = MutableStateFlow(false)
    private var completing = false

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        CookieManager.getInstance().setAcceptCookie(true)
        val storefront = preferredStorefront()
        setContent {
            MusicTheme(seedColor = AppleMusicAccent) {
                val failure by failed.collectAsState()
                AppleMusicLoginPage(
                    storefront = storefront,
                    failure = failure,
                    onClose = { finish() },
                    onToken = ::completeSignIn,
                    onSubmitManual = ::submitManualToken,
                )
            }
        }
    }

    private fun completeSignIn(token: String) {
        if (completing) return
        completing = true
        lifecycleScope.launch {
            val stored = try {
                session.completeSignIn(token)
                true
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: Exception) {
                Timber.tag(TAG).w(
                    "Apple Music sign-in could not be stored (%s)",
                    (error as? SourceException)?.code?.name ?: error.javaClass.simpleName,
                )
                false
            }
            if (!stored) {
                // Keep the page alive: the browser session behind it is still usable for a retry.
                completing = false
                failed.value = true
                return@launch
            }
            setResult(RESULT_OK)
            finish()
        }
    }

    /** A pasted value is either the raw token or a whole cookie header; both are accepted. */
    private fun submitManualToken(text: String) {
        val token = appleMediaUserToken(text) ?: normalizeMediaUserToken(text)
        if (token == null) {
            failed.value = true
            return
        }
        completeSignIn(token)
    }

    /** The sign-in route is storefront scoped, so the device's region picks the storefront to open. */
    private fun preferredStorefront(): String {
        val region = Locale.getDefault().country
        val plausible = region.length == 2 && region.all { it in 'a'..'z' || it in 'A'..'Z' }
        return if (plausible) region.lowercase(Locale.ROOT) else FALLBACK_STOREFRONT
    }

    private companion object {
        const val TAG = "AppleMusic"
    }
}

@Composable
private fun AppleMusicLoginPage(
    storefront: String,
    failure: Boolean,
    onClose: () -> Unit,
    onToken: (String) -> Unit,
    onSubmitManual: (String) -> Unit,
) {
    val context = LocalContext.current
    val webView = remember(context, storefront) { loginWebView(context, storefront) }
    var manual by rememberSaveable { mutableStateOf(false) }
    var pasted by rememberSaveable { mutableStateOf("") }
    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(MaterialTheme.colorScheme.background)
            .windowInsetsPadding(
                WindowInsets.safeDrawing.only(WindowInsetsSides.Top + WindowInsetsSides.Horizontal),
            ),
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 12.dp, vertical = 4.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                text = stringResource(R.string.apple_music_login_title),
                style = MaterialTheme.typography.titleMedium,
                modifier = Modifier.weight(1f).padding(start = 4.dp),
            )
            TextButton(onClick = { webView.reload() }) {
                Text(stringResource(R.string.apple_music_login_reload))
            }
            TextButton(onClick = onClose) {
                Text(stringResource(R.string.apple_music_login_close))
            }
        }
        Text(
            text = stringResource(R.string.apple_music_login_hint),
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.padding(horizontal = 16.dp, vertical = 4.dp),
        )
        if (manual) {
            OutlinedTextField(
                value = pasted,
                onValueChange = { pasted = it },
                label = { Text(stringResource(R.string.apple_music_login_manual_hint)) },
                maxLines = 3,
                modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 4.dp),
            )
            TextButton(
                onClick = { onSubmitManual(pasted) },
                enabled = pasted.isNotBlank(),
                modifier = Modifier.padding(horizontal = 8.dp),
            ) {
                Text(stringResource(R.string.apple_music_login_manual_save))
            }
        } else {
            TextButton(onClick = { manual = true }, modifier = Modifier.padding(horizontal = 8.dp)) {
                Text(stringResource(R.string.apple_music_login_manual))
            }
        }
        if (failure) {
            Text(
                text = stringResource(R.string.apple_music_login_error),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.error,
                modifier = Modifier.padding(horizontal = 16.dp, vertical = 4.dp),
            )
        }
        AndroidView(factory = { webView }, modifier = Modifier.fillMaxWidth().weight(1f))
    }
    LaunchedEffect(webView) { pollMediaUserToken()?.let(onToken) }
    DisposableEffect(webView) {
        onDispose {
            webView.stopLoading()
            webView.destroy()
        }
    }
}

/** JavaScript and DOM storage are both required by the login page; local file access is not. */
@SuppressLint("SetJavaScriptEnabled")
private fun loginWebView(context: Context, storefront: String): WebView {
    val web = WebView(context)
    web.settings.apply {
        javaScriptEnabled = true
        domStorageEnabled = true
        databaseEnabled = true
        // Apple serves its full web player only to browsers it recognises, and the same UA is used
        // against amp-api, so the page and the API agree on who is asking.
        userAgentString = APPLE_MUSIC_USER_AGENT
        allowFileAccess = false
        allowContentAccess = false
        javaScriptCanOpenWindowsAutomatically = true
        // The header's sign-in control opens a popup; without multi-window support the click is simply
        // dropped, which is what leaves the page looking like it has no sign-in form at all.
        setSupportMultipleWindows(true)
    }
    web.webViewClient = AppleMusicWebViewClient()
    web.webChromeClient = AppleMusicChromeClient(open = { url -> web.loadUrl(url) })
    CookieManager.getInstance().setAcceptThirdPartyCookies(web, true)
    web.loadUrl(appleMusicLoginUrl(storefront))
    return web
}

private class AppleMusicWebViewClient : WebViewClient() {
    /** Apple's login hands off passkeys and shared web credentials through custom schemes; block them. */
    override fun shouldOverrideUrlLoading(view: WebView, request: WebResourceRequest): Boolean {
        val scheme = request.url.scheme
        return scheme != "https" && scheme != "http"
    }
}

/**
 * A popup WebView is invisible, so the first URL it reaches is replayed in the visible one. Dialogs stay
 * silent on purpose: Apple's page never needs one for a password sign-in.
 */
private class AppleMusicChromeClient(private val open: (String) -> Unit) : WebChromeClient() {
    override fun onCreateWindow(
        view: WebView,
        isDialog: Boolean,
        isUserGesture: Boolean,
        resultMsg: Message,
    ): Boolean {
        val transport = resultMsg.obj as? WebView.WebViewTransport ?: return false
        val popup = WebView(view.context)
        popup.webViewClient = object : WebViewClient() {
            override fun shouldOverrideUrlLoading(inner: WebView, request: WebResourceRequest): Boolean {
                open(request.url.toString())
                inner.destroy()
                return true
            }

            override fun onPageCommitVisible(inner: WebView, url: String) {
                open(url)
                inner.destroy()
            }
        }
        transport.webView = popup
        resultMsg.sendToTarget()
        return true
    }

    override fun onConsoleMessage(message: ConsoleMessage): Boolean {
        if (CONSOLE_LOGGING) {
            Timber.tag(TAG).d("music.apple.com console: %s", message.message())
        }
        return true
    }

    private companion object {
        const val TAG = "AppleMusic"
        const val CONSOLE_LOGGING = false
    }
}

/**
 * Bounded polling instead of a navigation callback: the token lands in the shared cookie jar, not in
 * the document, and the poll gives up long before an abandoned page could keep the CPU busy.
 */
private suspend fun pollMediaUserToken(): String? {
    val manager = CookieManager.getInstance()
    manager.setAcceptCookie(true)
    repeat(MAX_COOKIE_POLLS) {
        val token = withContext(Dispatchers.IO) {
            appleMediaUserToken(manager.getCookie(APPLE_MUSIC_ORIGIN))
        }
        if (token != null) {
            withContext(Dispatchers.IO) { manager.flush() }
            return token
        }
        delay(COOKIE_POLL_INTERVAL_MS)
    }
    return null
}

private val AppleMusicAccent = Color(0xFFFF4245)
private const val COOKIE_POLL_INTERVAL_MS = 1_500L
private const val MAX_COOKIE_POLLS = 160
