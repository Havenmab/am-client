package com.ljyh.mei.source.apple.web

import android.annotation.SuppressLint
import android.content.Context
import android.os.Bundle
import android.webkit.CookieManager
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
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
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
import javax.inject.Inject
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import timber.log.Timber

/**
 * The in-app web sign-in surface (integration plan §2): Apple's own login page runs inside a WebView,
 * the app never sees the password, and the only thing that leaves the page is the media user token
 * cookie, which is handed to [WebAppleMusicSession] and then forgotten.
 *
 * The page polls the cookie rather than inspecting navigation because Apple completes the login in a
 * redirect chain whose last hop is not guaranteed to be a document load.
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
        setContent {
            MusicTheme(seedColor = AppleMusicAccent) {
                val failure by failed.collectAsState()
                AppleMusicLoginPage(
                    failure = failure,
                    onClose = { finish() },
                    onToken = ::completeSignIn,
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

    private companion object {
        const val TAG = "AppleMusic"
    }
}

@Composable
private fun AppleMusicLoginPage(failure: Boolean, onClose: () -> Unit, onToken: (String) -> Unit) {
    val context = LocalContext.current
    val webView = remember(context) { loginWebView(context) }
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
private fun loginWebView(context: Context): WebView = WebView(context).apply {
    settings.javaScriptEnabled = true
    settings.domStorageEnabled = true
    // Apple serves its full web player only to browsers it recognises, and the same UA is used against
    // amp-api, so the page and the API agree on who is asking.
    settings.userAgentString = APPLE_MUSIC_USER_AGENT
    settings.allowFileAccess = false
    settings.allowContentAccess = false
    settings.setSupportMultipleWindows(false)
    webViewClient = AppleMusicWebViewClient()
    CookieManager.getInstance().setAcceptThirdPartyCookies(this, true)
    loadUrl(LOGIN_URL)
}

private class AppleMusicWebViewClient : WebViewClient() {
    /** Apple's login hands off passkeys and shared web credentials through custom schemes; block them. */
    override fun shouldOverrideUrlLoading(view: WebView, request: WebResourceRequest): Boolean {
        val scheme = request.url.scheme
        return scheme != "https" && scheme != "http"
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
