package com.ljyh.mei.source.script

import com.google.gson.JsonElement
import com.google.gson.JsonObject
import com.ljyh.mei.source.api.SourceErrorCode
import com.ljyh.mei.source.api.SourceException
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import java.net.URI

internal val qrLoginActions = setOf("startQrLogin", "pollQrLogin", "cancelQrLogin")

internal fun supportsSourceQrLogin(actions: Set<String>): Boolean = actions.containsAll(qrLoginActions)

internal class SourceQrChallenge(val ticket: String, val url: String)

internal enum class SourceQrPoll { PENDING, SCANNED, EXPIRED, AUTHENTICATED }

internal fun parseSourceQrChallenge(value: JsonElement, providerId: String, network: List<String>): SourceQrChallenge {
    val fields = value.takeIf { it.isJsonObject }?.asJsonObject ?: invalidQrResponse()
    val ticket = fields.qrString("ticket")
    if (ticket.isBlank() || ticket.length > 2048 || ticket.any { it.isISOControl() }) invalidQrResponse()

    val url = fields.qrString("url")
    if (url.length > 8192 || url.any { it.isISOControl() }) invalidQrResponse()
    val uri = runCatching { URI(url) }.getOrNull() ?: invalidQrResponse()
    val host = uri.host?.lowercase() ?: invalidQrResponse()
    if (!uri.scheme.equals("https", ignoreCase = true) || uri.rawUserInfo != null || uri.rawFragment != null ||
        !(uri.rawAuthority.equals(host, ignoreCase = true) || uri.rawAuthority.equals("$host:443", ignoreCase = true)) ||
        !ScriptNetworkPolicy.isHostAllowed(host, network)) invalidQrResponse()

    // QR readers also recognize hexadecimal IPv4 components and local-use DNS names.
    val lastLabel = host.substringAfterLast('.')
    if (lastLabel.all { it.isDigit() } || lastLabel.matches(Regex("0x[0-9a-f]*")) ||
        host == "home.arpa" || host.endsWith(".home.arpa") || lastLabel in setOf("lan", "home", "corp", "intranet")) {
        invalidQrResponse()
    }
    if (providerId == "kugou") {
        if (host != "h5.kugou.com" || uri.rawPath != "/apps/loginQRCode/html/index.html") invalidQrResponse()
        val target = url.toHttpUrlOrNull() ?: invalidQrResponse()
        if (target.querySize != 2 || target.queryParameterValues("appid") != listOf("3116")) invalidQrResponse()
        val code = target.queryParameterValues("qrcode").singleOrNull() ?: invalidQrResponse()
        if (code.isBlank() || code.any { it.isISOControl() }) invalidQrResponse()
    }
    return SourceQrChallenge(ticket, url)
}

internal fun parseSourceQrPoll(value: JsonElement): SourceQrPoll {
    val fields = value.takeIf { it.isJsonObject }?.asJsonObject ?: invalidQrResponse()
    val state = when (fields.qrString("state")) {
        "pending" -> SourceQrPoll.PENDING
        "scanned" -> SourceQrPoll.SCANNED
        "expired" -> SourceQrPoll.EXPIRED
        "authenticated" -> SourceQrPoll.AUTHENTICATED
        else -> invalidQrResponse()
    }
    val authenticated = fields.get("authenticated")?.takeIf { it.isJsonPrimitive && it.asJsonPrimitive.isBoolean }
        ?.asBoolean ?: invalidQrResponse()
    if (authenticated != (state == SourceQrPoll.AUTHENTICATED)) invalidQrResponse()
    return state
}

/** Only the active host poll may replace credentials. Other states can maintain attempt metadata. */
internal fun verifySourceQrStorage(
    action: String, result: JsonElement, previous: Map<String, String>, next: Map<String, String>,
    sessionKeys: Set<String>, allowSessionChange: Boolean,
) {
    if (result.isJsonObject && result.asJsonObject.has("hostEffect")) invalidQrResponse()
    val sessionChanged = if (sessionKeys.isEmpty()) next != previous else sessionKeys.any { next[it] != previous[it] }
    if (!sessionChanged) return
    if (action != "pollQrLogin" || !allowSessionChange || parseSourceQrPoll(result) != SourceQrPoll.AUTHENTICATED) {
        invalidQrResponse()
    }
}

private fun JsonObject.qrString(key: String): String =
    get(key)?.takeIf { it.isJsonPrimitive && it.asJsonPrimitive.isString }?.asString ?: invalidQrResponse()

private fun invalidQrResponse(): Nothing = throw SourceException(SourceErrorCode.INVALID_RESPONSE)
