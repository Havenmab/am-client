package com.ljyh.mei.playback

import androidx.media3.exoplayer.drm.ExoMediaDrm
import java.io.IOException
import java.net.ProxySelector
import java.net.SocketTimeoutException
import java.net.UnknownHostException
import java.util.concurrent.ExecutionException
import javax.net.ssl.SSLHandshakeException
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
