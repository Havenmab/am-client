package com.ljyh.mei.playback

import androidx.media3.exoplayer.drm.ExoMediaDrm
import com.ljyh.mei.source.api.SourceErrorCode
import com.ljyh.mei.source.api.SourceException
import java.io.IOException
import java.net.InetAddress
import java.net.Proxy
import java.net.ProxySelector
import java.net.SocketTimeoutException
import java.net.UnknownHostException
import java.util.concurrent.CountDownLatch
import java.util.concurrent.ExecutionException
import javax.net.ssl.SSLHandshakeException
import okhttp3.Dns
import okhttp3.Request
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class StationNetworkTest {
    @Test fun liveRequestsShareSafeRoutingButUseDifferentTimeouts() {
        val clients = StationLiveClients()
        assertSame(clients.manifest.dns, clients.media.dns)
        assertEquals(5_000, clients.manifest.readTimeoutMillis)
        assertEquals(8_000, clients.manifest.callTimeoutMillis)
        assertEquals(9_000, clients.media.readTimeoutMillis)
        assertEquals(12_000, clients.media.callTimeoutMillis)
        for (client in listOf(clients.manifest, clients.media)) {
            assertEquals(3_000, client.connectTimeoutMillis)
            assertSame(Proxy.NO_PROXY, client.proxy)
            assertFalse(client.followSslRedirects)
            assertTrue(client.fastFallback)
            val call = client.newCall(Request.Builder().url("http://example.invalid/live").build())
            assertEquals("Insecure radio URL", assertThrows(IOException::class.java) { call.execute() }.message)
            assertThrows(SourceException::class.java) { client.dns.lookup("127.0.0.1") }
        }
    }

    @Test(timeout = 2_000) fun liveDnsBoundsBlockedSystemLookups() {
        val blocked = CountDownLatch(1)
        val dns = StationLiveDns(Dns { blocked.await(); emptyList() }, timeoutMs = 50)
        try {
            val error = assertThrows(UnknownHostException::class.java) { dns.lookup("radio.test") }
            assertEquals("Radio DNS timeout", error.message)
        } finally {
            blocked.countDown()
        }
    }

    @Test fun liveDnsPreservesAddressPolicyFailures() {
        val error = SourceException(SourceErrorCode.NETWORK)
        val dns = StationLiveDns(Dns { throw error })
        assertSame(error, assertThrows(SourceException::class.java) { dns.lookup("radio.test") })
    }

    @Test fun liveDnsChangesOnlyTheNextLookupOfEachFailedHost() {
        val v4 = listOf("192.0.2.1", "192.0.2.2").map(InetAddress::getByName)
        val v6 = InetAddress.getByName("2001:db8::1")
        val addresses = listOf(v6) + v4
        val dns = StationLiveDns(Dns { addresses })
        dns.failed("manifest.test")
        dns.failed("segment.test")
        assertEquals(addresses, dns.lookup("other.test"))
        assertEquals(v4.reversed(), dns.lookup("manifest.test"))
        assertEquals(addresses, dns.lookup("manifest.test"))
        assertEquals(v4.reversed(), dns.lookup("segment.test"))
        val ipv6Only = StationLiveDns(Dns { listOf(v6) })
        ipv6Only.failed("radio.test")
        assertEquals(listOf(v6), ipv6Only.lookup("radio.test"))
    }

    @Test fun provisioningUsesSystemRoutingAndRejectsCleartextBeforeConnecting() {
        val client = stationProvisionClient()
        assertNull(client.proxy)
        assertSame(ProxySelector.getDefault(), client.proxySelector)
        assertFalse(client.followSslRedirects)
        assertEquals(4_000, client.connectTimeoutMillis)
        assertEquals(12_000, client.callTimeoutMillis)
        val call = client.newCall(Request.Builder().url("http://example.invalid/provision").build())
        assertEquals("Insecure provisioning URL", assertThrows(IOException::class.java) { call.execute() }.message)
    }

    private val endpoint = "https://www.googleapis.com/certificateprovisioning/v1/devicecertificates/create?key=test%2B1"

    @Test fun regionalRetryKeepsPlatformPayloadAndQueryAndIsScopedToTheFailedRequest() {
        val route = StationProvisionRoute(mainland = true)
        val request = ExoMediaDrm.ProvisionRequest(byteArrayOf(1, 2, 3), endpoint)
        val other = ExoMediaDrm.ProvisionRequest(request.data, endpoint)
        val failure = IOException(ExecutionException(SocketTimeoutException()))
        assertThrows(IOException::class.java) {
            route.execute(request) { original, _ ->
                assertSame(request, original)
                throw failure
            }
        }
        assertSame(other, route.execute(other) { value, _ -> value })
        val retry = route.execute(request) { value, _ -> value }
        assertEquals(endpoint.replace("googleapis.com", "googleapis.cn"), retry.defaultUrl)
        assertSame(request.data, retry.data)
        assertSame(request, route.execute(request) { value, _ -> value })
    }

    @Test fun onlyNetworkFailuresOnTheKnownGoogleEndpointInTheRegionCanSwitchHosts() {
        fun unchanged(url: String, error: IOException, mainland: Boolean = true) {
            val route = StationProvisionRoute(mainland)
            val request = ExoMediaDrm.ProvisionRequest(byteArrayOf(1), url)
            assertThrows(IOException::class.java) { route.execute(request) { _, _ -> throw error } }
            assertSame(request, route.execute(request) { value, _ -> value })
        }
        unchanged(endpoint, SocketTimeoutException(), mainland = false)
        unchanged(endpoint, IOException("HTTP 403"))
        unchanged(endpoint, SSLHandshakeException("TLS").apply { initCause(SocketTimeoutException()) })
        unchanged(endpoint.replace("https:", "http:"), SocketTimeoutException())
        unchanged(endpoint.replace(".com/", ".com:8443/"), SocketTimeoutException())
        unchanged(endpoint.replace(".com/", ".com.example.org/"), UnknownHostException())
        unchanged(endpoint.replace("create?", "other?"), UnknownHostException())
        unchanged(endpoint.replace(".com/", ".cn/"), UnknownHostException())
    }

    @Test fun regionalRetryWorksWithAnEnglishAppLanguageAndMainlandTimeZone() {
        assertTrue(mainlandProvisioningRegion("US", "Asia/Shanghai"))
        assertTrue(mainlandProvisioningRegion("CN", "GMT"))
        assertFalse(mainlandProvisioningRegion("TW", "Asia/Taipei"))
        assertFalse(mainlandProvisioningRegion("US", "America/Los_Angeles"))
    }

    @Test fun playbackSessionsAreIndependentAndHaveNoAccountHeaders() {
        val headers = stationMediaHeaders()
        assertNotEquals(headers.getValue("X-Playback-Session-Id"), stationMediaHeaders()["X-Playback-Session-Id"])
        assertNull(headers["Authorization"])
        assertNull(headers["Media-User-Token"])
    }

    @Test fun failuresNeverIncludeQueryStringsOrResponseBodies() {
        val error = IOException("https://example.test/?signedRequest=private", SocketTimeoutException("private"))
        assertEquals("IOException -> SocketTimeoutException", stationFailureSummary(error))
    }
}
