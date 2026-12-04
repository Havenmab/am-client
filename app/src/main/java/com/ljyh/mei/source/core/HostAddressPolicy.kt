package com.ljyh.mei.source.core

import com.ljyh.mei.source.api.SourceErrorCode
import com.ljyh.mei.source.api.SourceException
import java.net.IDN
import java.net.InetAddress
import okhttp3.Dns

/** System DNS may return a local proxy's synthetic address; TLS still authenticates the declared hostname. */
internal fun validateResolvedAddresses(addresses: List<InetAddress>) {
    if (addresses.isEmpty() || addresses.any { address ->
            val bytes = address.address
            val fakeIp = bytes.size == 4 && (bytes[0].toInt() and 255) == 198 &&
                (bytes[1].toInt() and 255) in 18..19
            !isPublicAddress(address) && !fakeIp
        }) throw SourceException(SourceErrorCode.NETWORK)
}

internal fun isPublicAddress(address: InetAddress): Boolean {
    if (address.isAnyLocalAddress || address.isLoopbackAddress || address.isLinkLocalAddress ||
        address.isSiteLocalAddress || address.isMulticastAddress) return false
    val bytes = address.address.map { it.toInt() and 255 }
    if (bytes.size == 4) return bytes[0] !in setOf(0, 10, 127) && bytes[0] < 224 &&
        !(bytes[0] == 169 && bytes[1] == 254) && !(bytes[0] == 172 && bytes[1] in 16..31) &&
        !(bytes[0] == 192 && bytes[1] in setOf(0, 168)) && !(bytes[0] == 100 && bytes[1] in 64..127) &&
        !(bytes[0] == 198 && bytes[1] in 18..19)
    // Permit global unicast only; reject ULA, mapped IPv4, transition and scoped addresses.
    return bytes.size == 16 && bytes[0] in 0x20..0x3f && address.hostAddress?.contains('%') != true &&
        !(bytes[0] == 0x20 && bytes[1] == 0x01 && bytes[2] == 0 && bytes[3] == 0) &&
        !(bytes[0] == 0x20 && bytes[1] == 0x02)
}

/** Rejects anything that is not a plain public domain name: IP literals, wildcards, ports, private suffixes. */
internal fun validateDomain(domain: String) {
    if (domain.length !in 4..253 || domain != domain.lowercase() || domain.endsWith('.') ||
        !domain.contains('.') || domain.contains('*') || domain.contains(':') ||
        runCatching { IDN.toASCII(domain) }.getOrNull() != domain ||
        !Regex("[a-z0-9](?:[a-z0-9.-]*[a-z0-9])?").matches(domain) ||
        domain.split('.').any { it.isBlank() || it.length > 63 || it.startsWith('-') || it.endsWith('-') } ||
        domain.endsWith(".local") || domain.endsWith(".localhost") || domain.endsWith(".internal") ||
        domain.all { it.isDigit() || it == '.' }) {
        throw SourceException(SourceErrorCode.PERMISSION_DENIED, "Host is not an allowed domain")
    }
}

/** Host lookups keep the address check after the source script policy is removed. */
internal val publicAddressDns: Dns = Dns { host -> Dns.SYSTEM.lookup(host).also(::validateResolvedAddresses) }
