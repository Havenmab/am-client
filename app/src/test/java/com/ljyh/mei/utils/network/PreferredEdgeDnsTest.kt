package com.ljyh.mei.utils.network

import java.net.InetAddress
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import okhttp3.Dns
import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * The image CDN pool has quick and stalled nodes side by side, and a client cannot tell them apart
 * before it commits to one, so the DNS has to put the quick ones first.
 */
class PreferredEdgeDnsTest {
    private val slow = address(65)
    private val broken = address(67)
    private val fast = address(74)
    private val joined = address(99)
    private val joinedGate = CountDownLatch(1)
    private var now = 0L
    private var pool = listOf(slow, broken, fast)
    private val dns = PreferredEdgeDns(
        system = object : Dns {
            override fun lookup(hostname: String): List<InetAddress> = pool
        },
        clock = { now },
        handshakeMs = { _, address ->
            when (address) {
                fast -> 40L
                slow -> 4_000L
                // A node that joins the pool later is still being measured while the answer is built.
                joined -> {
                    joinedGate.await(2, TimeUnit.SECONDS)
                    900L
                }
                else -> FAILED_HANDSHAKE_MS
            }
        },
    )

    @Test fun quickNodesComeFirst() {
        assertEquals(listOf(fast, slow, broken), dns.lookup("is1-ssl.mzstatic.com"))
    }

    @Test fun unmeasuredNodeSitsBetweenQuickAndSlowOnes() {
        dns.lookup("is1-ssl.mzstatic.com")
        pool = listOf(slow, joined, fast, broken)
        now += 11 * 60_000L

        assertEquals(listOf(fast, joined, slow, broken), dns.lookup("is2-ssl.mzstatic.com"))
        joinedGate.countDown()
    }

    @Test fun otherHostsKeepTheSystemOrder() {
        assertEquals(listOf(slow, broken, fast), dns.lookup("music.126.net"))
    }

    private fun address(last: Byte): InetAddress =
        InetAddress.getByAddress(byteArrayOf(202.toByte(), 168.toByte(), 160.toByte(), last))
}
