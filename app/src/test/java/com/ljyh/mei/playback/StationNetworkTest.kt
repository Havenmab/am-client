package com.ljyh.mei.playback

import java.io.IOException
import java.net.ProxySelector
import java.net.SocketTimeoutException
import okhttp3.Request
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertThrows
import org.junit.Test

class StationNetworkTest {
    @Test fun provisioningUsesSystemRoutingAndRejectsCleartextBeforeConnecting() {
        val client = stationProvisionClient()
        assertNull(client.proxy)
        assertSame(ProxySelector.getDefault(), client.proxySelector)
        assertFalse(client.followSslRedirects)
        assertEquals(12_000, client.callTimeoutMillis)
        val call = client.newCall(Request.Builder().url("http://example.invalid/provision").build())
        assertEquals("Insecure provisioning URL", assertThrows(IOException::class.java) { call.execute() }.message)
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
