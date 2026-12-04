package com.ljyh.mei.ui.screen.account

import android.os.SystemClock
import android.widget.Toast
import androidx.activity.compose.BackHandler
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import com.google.gson.JsonObject
import com.ljyh.mei.R
import com.ljyh.mei.source.api.SourceErrorCode
import com.ljyh.mei.source.api.SourceException
import com.ljyh.mei.source.script.NeteasePhoneBindingCookies
import com.ljyh.mei.source.shared.SharedOnlineSession
import com.ljyh.mei.ui.local.LocalNavController
import com.ljyh.mei.ui.screen.Screen
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

internal const val PHONE_BINDING_CHANGED = "account.phoneBindingChanged"

@Composable
internal fun AccountPhoneBindingRoute(viewModel: OfficialSourcePageViewModel) {
    val nav = LocalNavController.current
    val context = LocalContext.current
    val route = remember { nav.currentRoute }
    val caller = remember { nav.previousBackStackEntry }
    var attempt by remember { mutableIntStateOf(0) }
    var awaitingLogin by remember { mutableStateOf(false) }
    LaunchedEffect(nav.currentRoute) {
        if (awaitingLogin && nav.currentRoute == route) {
            awaitingLogin = false
            attempt++
        }
    }
    key(attempt) {
        val session = remember(viewModel) { viewModel.phoneBindingSession() }
        PhoneBindingFlow(
            session = session,
            isCurrentRoute = { nav.currentRoute == route },
            onNavigateBack = { nav.navigateUp() },
            onRetry = { attempt++ },
            onLogin = {
                awaitingLogin = true
                Screen.NeteaseLogin.navigate(nav) { addQuery("providerId", viewModel.providerId) }
            },
            onComplete = {
                caller?.takeIf { it.route.substringBefore('?') == Screen.AccountSecurity.route }
                    ?.savedStateHandle?.set(PHONE_BINDING_CHANGED, true)
                Toast.makeText(context, R.string.account_phone_binding_success, Toast.LENGTH_SHORT).show()
                if (nav.currentRoute == route) nav.navigateUp()
            },
        )
    }
}

@Composable
private fun PhoneBindingFlow(
    session: SharedOnlineSession,
    isCurrentRoute: () -> Boolean,
    onNavigateBack: () -> Unit,
    onRetry: () -> Unit,
    onLogin: () -> Unit,
    onComplete: () -> Unit,
) {
    val scope = rememberCoroutineScope()
    val flowCookies = remember(session) { NeteasePhoneBindingCookies() }
    DisposableEffect(flowCookies) {
        onDispose(flowCookies::close)
    }
    var state by remember { mutableStateOf(AccountPhoneBindingUiState(loading = true)) }
    var attemptId by remember { mutableStateOf<String?>(null) }
    var bound by remember { mutableStateOf(false) }
    var maskedNumber by remember { mutableStateOf<String?>(null) }
    var confirmation by remember { mutableStateOf<JsonObject?>(null) }
    var resendAt by remember { mutableLongStateOf(0L) }

    fun isBindingSubmissionPending(): Boolean =
        state.submitting && state.stage != AccountPhoneBindingStage.VerifyCurrent

    BackHandler(enabled = isBindingSubmissionPending()) {}

    fun reset(error: Int? = null, requiresLogin: Boolean = false) {
        flowCookies.close()
        attemptId = null
        maskedNumber = null
        confirmation = null
        resendAt = 0
        state = AccountPhoneBindingUiState(errorRes = error, requiresLogin = requiresLogin)
    }

    fun handleError(failure: Exception) {
        when ((failure as? SourceException)?.code) {
            SourceErrorCode.AUTH_REQUIRED, SourceErrorCode.AUTH_EXPIRED -> reset(requiresLogin = true)
            SourceErrorCode.UNSUPPORTED, SourceErrorCode.MISSING_PROVIDER ->
                reset(R.string.account_phone_binding_unavailable)
            else -> {
                val message = when (failure) {
                    is SourceException -> when (failure.code) {
                        SourceErrorCode.VERIFICATION_REQUIRED -> R.string.account_phone_binding_verification_failed
                        SourceErrorCode.NETWORK -> R.string.error_no_internet
                        SourceErrorCode.TIMEOUT -> R.string.error_timeout
                        else -> R.string.account_phone_binding_unavailable
                    }
                    else -> R.string.account_phone_binding_unavailable
                }
                state = state.copy(
                    loading = false, sendingCode = false, submitting = false, errorRes = message, errorMessage = null,
                )
            }
        }
    }

    fun showCurrentNumber(error: Int? = null) {
        resendAt = 0
        confirmation = null
        state = AccountPhoneBindingUiState(
            stage = AccountPhoneBindingStage.VerifyCurrent,
            maskedPhone = maskedNumber,
            errorRes = error,
        )
    }

    fun showNewNumber() {
        resendAt = 0
        state = AccountPhoneBindingUiState(stage = if (bound) {
            AccountPhoneBindingStage.ChangeToNew
        } else AccountPhoneBindingStage.BindNew)
    }

    LaunchedEffect(session) {
        try {
            val source = session.features()
            if (!source.supports("security", "beginPhoneBinding")) throw SourceException(SourceErrorCode.UNSUPPORTED)
            val result = session.phoneBindingAction(flowCookies, "beginPhoneBinding")
            val stage = result.phoneBindingText("stage")
            if (stage == "blocked") {
                val message = when (result.phoneBindingText("reason")) {
                    "frequencyLimit" -> R.string.account_phone_binding_frequency_limit
                    "recentLogin" -> R.string.account_phone_binding_recent_login
                    "captchaRequired", "unsafeEnvironment" -> R.string.account_phone_binding_verify_required
                    else -> R.string.account_phone_binding_unavailable
                }
                reset(message)
                return@LaunchedEffect
            }
            attemptId = result.phoneBindingText("flowId")?.takeIf { it.length in 1..128 } ?: invalidPhoneBinding()
            bound = result.get("bound")?.takeIf { it.isJsonPrimitive && it.asJsonPrimitive.isBoolean }
                ?.asBoolean ?: invalidPhoneBinding()
            maskedNumber = result.phoneBindingText("maskedNumber")?.takeIf { number ->
                bound && number.length in 5..32 && '*' in number &&
                    number.all { it in '0'..'9' || it in "+* -" }
            }
            when (stage) {
                "old" -> {
                    if (!bound) invalidPhoneBinding()
                    showCurrentNumber()
                }
                "new" -> showNewNumber()
                else -> invalidPhoneBinding()
            }
            source.awaitInvalidation()
        } catch (_: TimeoutCancellationException) {
            currentCoroutineContext().ensureActive()
            reset(R.string.error_timeout)
        } catch (cancelled: CancellationException) {
            if (currentCoroutineContext().isActive) {
                val validSession = try {
                    session.features().ensureCurrent()
                    true
                } catch (_: CancellationException) {
                    false
                }
                reset(if (validSession) R.string.account_phone_binding_verify_required else R.string.account_phone_binding_session_changed)
            }
            throw cancelled
        } catch (failure: Exception) {
            reset()
            handleError(failure)
        }
    }

    LaunchedEffect(resendAt) {
        while (resendAt > 0) {
            val remaining = (resendAt - SystemClock.elapsedRealtime()).coerceAtLeast(0)
            state = state.copy(secondsUntilResend = ((remaining + 999) / 1000).toInt())
            if (remaining == 0L) break
            delay((remaining - 1) % 1000 + 1)
        }
    }

    fun invokeAction(action: String, input: JsonObject, sending: Boolean, consume: (JsonObject) -> Unit) {
        if (!isCurrentRoute()) return
        state = state.copy(sendingCode = sending, submitting = !sending, errorRes = null, errorMessage = null)
        scope.launch {
            try {
                val result = session.phoneBindingAction(flowCookies, action, input)
                when (result.phoneBindingText("stage")) {
                    "expired" -> reset(R.string.account_phone_binding_flow_expired)
                    "rejected" -> {
                        val message = result.phoneBindingMessage()
                        state = state.copy(
                            sendingCode = false,
                            submitting = false,
                            errorRes = R.string.account_phone_binding_unavailable.takeIf { message == null },
                            errorMessage = message,
                        )
                    }
                    else -> consume(result)
                }
            } catch (_: TimeoutCancellationException) {
                currentCoroutineContext().ensureActive()
                handleError(SourceException(SourceErrorCode.TIMEOUT))
            } catch (cancelled: CancellationException) {
                if (currentCoroutineContext().isActive) reset(R.string.account_phone_binding_session_changed)
                throw cancelled
            } catch (failure: Exception) {
                handleError(failure)
            }
        }
    }

    AccountPhoneBindingScreen(
        state = state,
        onNavigateBack = {
            if (isCurrentRoute() && !isBindingSubmissionPending()) {
                flowCookies.close()
                attemptId = null
                confirmation = null
                onNavigateBack()
            }
        },
        onRetry = onRetry,
        onSendCode = send@{ phone, country ->
            val id = attemptId ?: return@send
            if (state.sendingCode || state.submitting || SystemClock.elapsedRealtime() < resendAt) return@send
            invokeAction("sendPhoneBindingCode", phoneBindingParameters(id, phone, country), sending = true) { result ->
                if (result.phoneBindingText("status") != "sent") invalidPhoneBinding()
                val seconds = result.get("cooldownSeconds")?.asInt?.takeIf { it in 1..120 } ?: invalidPhoneBinding()
                resendAt = SystemClock.elapsedRealtime() + seconds * 1_000L
                state = state.copy(sendingCode = false, secondsUntilResend = seconds)
            }
        },
        onSubmit = submit@{ phone, country, code ->
            val id = attemptId ?: return@submit
            if (state.sendingCode || state.submitting) return@submit
            val confirming = state.stage == AccountPhoneBindingStage.ConfirmNew
            val action = if (confirming) "confirmPhoneBinding" else "submitPhoneBindingCode"
            val input = if (confirming) confirmation ?: return@submit else phoneBindingParameters(id, phone, country, code)
            invokeAction(action, input, sending = false) { result ->
                when (result.phoneBindingText("stage")) {
                    "old" -> {
                        if (state.stage != AccountPhoneBindingStage.ChangeToNew ||
                            result.phoneBindingText("reason") != "missingVerification"
                        ) invalidPhoneBinding()
                        showCurrentNumber(R.string.account_phone_binding_verify_required)
                    }
                    "new" -> showNewNumber()
                    "confirm" -> {
                        if (result.phoneBindingText("reason") != "phoneInUse") invalidPhoneBinding()
                        confirmation = input
                        resendAt = 0
                        state = AccountPhoneBindingUiState(stage = AccountPhoneBindingStage.ConfirmNew)
                    }
                    "complete" -> {
                        reset()
                        onComplete()
                    }
                    else -> invalidPhoneBinding()
                }
            }
        },
        onLogin = onLogin,
    )
}

private suspend fun SharedOnlineSession.phoneBindingAction(
    cookies: NeteasePhoneBindingCookies,
    action: String,
    input: JsonObject = JsonObject(),
): JsonObject = withContext(cookies) {
    invoke("security", action, input).takeIf { it.isJsonObject }?.asJsonObject ?: invalidPhoneBinding()
}

private fun phoneBindingParameters(id: String, phone: String, country: String, code: String? = null) =
    JsonObject().apply {
        addProperty("flowId", id)
        addProperty("phone", phone)
        addProperty("countryCode", country)
        code?.let { addProperty("code", it) }
    }

private fun JsonObject.phoneBindingText(field: String): String? =
    get(field)?.takeIf { it.isJsonPrimitive && it.asJsonPrimitive.isString }?.asString

private fun JsonObject.phoneBindingMessage(): String? =
    phoneBindingText("message")?.takeIf { it.length in 1..240 }?.trim()?.takeIf { message ->
        message.isNotEmpty() && message.none {
            it.isISOControl() || it.category == CharCategory.FORMAT || it in "\u2028\u2029"
        }
    }

private fun invalidPhoneBinding(): Nothing = throw SourceException(SourceErrorCode.INVALID_RESPONSE)
