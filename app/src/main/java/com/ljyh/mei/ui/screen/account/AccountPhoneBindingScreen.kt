package com.ljyh.mei.ui.screen.account

import androidx.annotation.StringRes
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.asPaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import com.ljyh.mei.R
import com.ljyh.mei.ui.component.MeiloXProgressIndicator
import com.ljyh.mei.ui.local.LocalPlayerAwareWindowInsets
import com.ljyh.mei.ui.navigation.MeiloXPinnedPage
import io.github.neoruaa.glasmio.core.IosTypography
import io.github.neoruaa.glasmio.core.LocalGlassColors
import io.github.neoruaa.glasmio.glass.GlassEmphasis
import io.github.neoruaa.glasmio.ui.GlasmioButton
import io.github.neoruaa.glasmio.ui.GlasmioButtonSize
import io.github.neoruaa.glasmio.ui.GlasmioGroupedList
import io.github.neoruaa.glasmio.ui.GlasmioTextField

internal enum class AccountPhoneBindingStage { VerifyCurrent, ChangeToNew, BindNew, ConfirmNew }

internal data class AccountPhoneBindingUiState(
    val stage: AccountPhoneBindingStage? = null,
    val maskedPhone: String? = null,
    val loading: Boolean = false,
    val sendingCode: Boolean = false,
    val submitting: Boolean = false,
    val secondsUntilResend: Int = 0,
    @StringRes val errorRes: Int? = null,
    val errorMessage: String? = null,
    val requiresLogin: Boolean = false,
)

@Composable
internal fun AccountPhoneBindingScreen(
    state: AccountPhoneBindingUiState,
    onNavigateBack: () -> Unit,
    onRetry: () -> Unit,
    onSendCode: (phone: String, countryCode: String) -> Unit,
    onSubmit: (phone: String, countryCode: String, code: String) -> Unit,
    onLogin: () -> Unit,
) {
    val stage = state.stage
    val title = stringResource(when (stage) {
        AccountPhoneBindingStage.VerifyCurrent -> R.string.account_phone_verify_current
        AccountPhoneBindingStage.ChangeToNew -> R.string.account_phone_change
        AccountPhoneBindingStage.BindNew -> R.string.account_phone_link
        AccountPhoneBindingStage.ConfirmNew -> R.string.account_phone_confirm_link
        null -> R.string.account_phone_binding
    })
    val error = state.errorMessage ?: state.errorRes?.let { stringResource(it) }
    MeiloXPinnedPage(
        title = title,
        onNavigateBack = onNavigateBack,
        bottomPadding = LocalPlayerAwareWindowInsets.current.asPaddingValues().calculateBottomPadding(),
    ) { padding ->
        val colors = LocalGlassColors.current
        if (stage == null || state.requiresLogin) {
            Column(
                modifier = Modifier.fillMaxSize().padding(padding).padding(horizontal = 20.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(12.dp, Alignment.CenterVertically),
            ) {
                when {
                    state.requiresLogin -> GlasmioButton(onLogin) { Text(stringResource(R.string.netease_login)) }
                    state.loading || error == null -> MeiloXProgressIndicator(color = colors.accent)
                    else -> {
                        Text(error, style = IosTypography.subheadline, color = colors.destructive)
                        GlasmioButton(onRetry) { Text(stringResource(R.string.retry)) }
                    }
                }
            }
        } else key(stage) {
            val modifier = Modifier.align(Alignment.TopCenter).imePadding().widthIn(max = 480.dp)
                    .fillMaxWidth().verticalScroll(rememberScrollState()).padding(padding)
                    .padding(top = 12.dp)
            if (stage == AccountPhoneBindingStage.ConfirmNew) {
                Column(modifier, verticalArrangement = Arrangement.spacedBy(14.dp)) {
                    Text(
                        stringResource(R.string.account_phone_existing_number_confirmation),
                        modifier = Modifier.padding(horizontal = 4.dp),
                        style = IosTypography.body,
                        color = colors.content,
                    )
                    PhoneBindingError(error)
                    PhoneBindingSubmit(
                        label = stringResource(R.string.confirm),
                        enabled = !state.loading && !state.submitting,
                        submitting = state.submitting,
                        onClick = { onSubmit("", "", "") },
                    )
                    GlasmioButton(
                        onClick = onNavigateBack,
                        modifier = Modifier.fillMaxWidth(),
                        enabled = !state.loading && !state.submitting,
                    ) { Text(stringResource(R.string.cancel)) }
                }
            } else {
                PhoneBindingForm(modifier, stage, state, error, onSendCode, onSubmit)
            }
        }
    }
}

@Composable
private fun PhoneBindingForm(
    modifier: Modifier,
    stage: AccountPhoneBindingStage,
    state: AccountPhoneBindingUiState,
    error: String?,
    onSendCode: (phone: String, countryCode: String) -> Unit,
    onSubmit: (phone: String, countryCode: String, code: String) -> Unit,
) {
    val colors = LocalGlassColors.current
    val focusManager = LocalFocusManager.current
    val verifyCurrent = stage == AccountPhoneBindingStage.VerifyCurrent
    val busy = state.loading || state.sendingCode || state.submitting
    var countryCode by remember { mutableStateOf("86") }
    var phone by remember { mutableStateOf("") }
    var code by remember { mutableStateOf("") }
    val phoneReady = countryCode.isNotEmpty() && phone.length in 5..20
    val canSend = phoneReady && state.secondsUntilResend == 0 && !busy
    val canSubmit = phoneReady && code.length in 4..8 && !busy
    val submit = {
        if (canSubmit) {
            focusManager.clearFocus()
            onSubmit(phone, countryCode, code)
        }
    }

    Column(modifier, verticalArrangement = Arrangement.spacedBy(14.dp)) {
        state.maskedPhone?.takeIf { verifyCurrent && it.isNotBlank() }?.let { maskedPhone ->
            Text(
                stringResource(R.string.account_phone_current_number, maskedPhone),
                modifier = Modifier.padding(horizontal = 4.dp),
                style = IosTypography.subheadline,
                color = colors.secondaryContent,
            )
        }
        GlasmioGroupedList {
            val countryLabel = stringResource(R.string.account_phone_country_code)
            GlasmioTextField(
                value = countryCode,
                onValueChange = { value ->
                    val digits = value.filter { it in '0'..'9' }.take(4)
                    if (digits != countryCode) code = ""
                    countryCode = digits
                },
                modifier = Modifier.semantics { contentDescription = countryLabel },
                placeholder = "+86",
                enabled = !busy,
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Phone, imeAction = ImeAction.Next),
                trailing = { Text(countryLabel, style = IosTypography.subheadline, color = colors.secondaryContent) },
            )
            val phoneLabel = stringResource(if (verifyCurrent) R.string.account_phone_old else R.string.account_phone_new)
            GlasmioTextField(
                value = phone,
                onValueChange = { value ->
                    val digits = value.filter { it in '0'..'9' }.take(20)
                    if (digits != phone) code = ""
                    phone = digits
                },
                modifier = Modifier.semantics { contentDescription = phoneLabel },
                placeholder = phoneLabel,
                enabled = !busy,
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Phone, imeAction = ImeAction.Next),
            )
            val codeLabel = stringResource(R.string.netease_mobile_login_sms_code)
            GlasmioTextField(
                value = code,
                onValueChange = { code = it.filter { digit -> digit in '0'..'9' }.take(8) },
                placeholder = codeLabel,
                enabled = !busy,
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.NumberPassword, imeAction = ImeAction.Done),
                keyboardActions = KeyboardActions(onDone = { submit() }),
                trailing = {
                    val label = when {
                        state.sendingCode -> stringResource(R.string.netease_mobile_login_sms_sending)
                        state.secondsUntilResend > 0 ->
                            stringResource(R.string.netease_mobile_login_sms_countdown, state.secondsUntilResend)
                        else -> stringResource(R.string.account_send_code)
                    }
                    Box(
                        modifier = Modifier.heightIn(min = 48.dp).clickable(enabled = canSend, role = Role.Button) {
                            focusManager.clearFocus()
                            onSendCode(phone, countryCode)
                        }.padding(horizontal = 8.dp),
                        contentAlignment = Alignment.Center,
                    ) {
                        Text(label, style = IosTypography.subheadline, color = if (canSend) colors.accent else colors.tertiaryContent)
                    }
                },
            )
        }
        PhoneBindingError(error)
        PhoneBindingSubmit(
            label = stringResource(if (verifyCurrent) R.string.account_phone_next else R.string.confirm),
            enabled = canSubmit,
            submitting = state.submitting,
            onClick = submit,
        )
    }
}

@Composable
private fun PhoneBindingError(error: String?) {
    if (error != null) Text(
        error,
        modifier = Modifier.padding(horizontal = 4.dp),
        style = IosTypography.subheadline,
        color = LocalGlassColors.current.destructive,
    )
}

@Composable
private fun PhoneBindingSubmit(label: String, enabled: Boolean, submitting: Boolean, onClick: () -> Unit) {
    GlasmioButton(
        onClick = onClick,
        modifier = Modifier.fillMaxWidth(),
        enabled = enabled,
        size = GlasmioButtonSize.Large,
        emphasis = GlassEmphasis.Prominent,
    ) {
        if (submitting) MeiloXProgressIndicator(
            modifier = Modifier.padding(end = 8.dp),
            size = 18.dp,
            color = LocalContentColor.current,
        )
        Text(label)
    }
}
