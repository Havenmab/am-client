package com.ljyh.mei.source.script

import kotlin.coroutines.AbstractCoroutineContextElement
import kotlin.coroutines.CoroutineContext
import okhttp3.Cookie
import okhttp3.Headers
import okhttp3.HttpUrl
import okhttp3.Request

/** In-memory response cookies for a single phone binding attempt. */
internal class NeteasePhoneBindingCookies : AbstractCoroutineContextElement(Key) {
    companion object Key : CoroutineContext.Key<NeteasePhoneBindingCookies> {
        private val protectedNames = setOf("music_u", "music_a", "__csrf", "urs_appid", "nmcid", "nmdi", "nmtid")
        private const val MAX_COOKIES = 32
        private const val MAX_COOKIE_BYTES = 4096
    }

    private data class CookieKey(val name: String, val domain: String, val path: String)

    private val cookies = linkedMapOf<CookieKey, Cookie>()
    private var closed = false

    @Synchronized
    fun save(url: HttpUrl, headers: Headers): Int {
        if (closed || phoneBindingHttpRoute(url, "POST") == null) return 0
        val now = System.currentTimeMillis()
        cookies.values.removeAll { it.expiresAt <= now }
        val saved = mutableSetOf<CookieKey>()
        for (cookie in Cookie.parseAll(url, headers)) {
            if (cookie.name.lowercase() in protectedNames) continue
            val key = CookieKey(cookie.name, cookie.domain, cookie.path)
            if (cookie.expiresAt <= now) {
                cookies.remove(key)
                saved.remove(key)
                continue
            }
            if (cookie.name.length + cookie.value.length + 1 > MAX_COOKIE_BYTES ||
                cookies.size >= MAX_COOKIES && key !in cookies) continue
            cookies[key] = cookie
            saved.add(key)
        }
        return saved.size
    }

    @Synchronized
    fun attach(request: Request): Pair<Request, Int> {
        if (closed || phoneBindingHttpRoute(request.url, request.method) == null) return request to 0
        val now = System.currentTimeMillis()
        cookies.values.removeAll { it.expiresAt <= now }
        val existing = request.header("Cookie").orEmpty()
        val existingNames = existing.split(';').mapTo(hashSetOf()) { it.substringBefore('=').trim().lowercase() }
        val otherHeaderBytes = request.headers.sumOf { (name, value) ->
            if (name.equals("Cookie", ignoreCase = true)) 0 else name.length + value.length
        }
        val limit = SCRIPT_HEADER_LIMIT_BYTES - otherHeaderBytes - "Cookie".length
        val header = StringBuilder(existing)
        var sent = 0
        for (cookie in cookies.values.filter { it.matches(request.url) }.sortedByDescending { it.path.length }) {
            if (cookie.name.lowercase() in existingNames) continue
            val separatorLength = if (header.isEmpty()) 0 else 2
            val nextLength = header.length + separatorLength + cookie.name.length + 1 + cookie.value.length
            if (nextLength > limit) continue
            if (header.isNotEmpty()) header.append("; ")
            header.append(cookie.name).append('=').append(cookie.value)
            sent++
        }
        return if (sent == 0) request to 0 else request.newBuilder().header("Cookie", header.toString()).build() to sent
    }

    @Synchronized
    fun close() {
        closed = true
        cookies.clear()
    }
}
