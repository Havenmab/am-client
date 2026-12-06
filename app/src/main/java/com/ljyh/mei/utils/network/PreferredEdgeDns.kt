package com.ljyh.mei.utils.network

import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.Socket
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import javax.net.ssl.SSLSocket
import javax.net.ssl.SSLSocketFactory
import okhttp3.Dns

/**
 * Orders a host's addresses by how fast each one completes a TLS handshake.
 *
 * Apple's image CDN resolves to a pool of edge nodes. From some networks a couple of them finish a
 * handshake in tens of milliseconds while the rest stall for seconds, and because TCP connects to all of
 * them at once the client commits to an address before it can see the stall. This DNS measures the
 * handshake once per address in the background and puts the quick nodes first; an address it has never
 * measured keeps the system order, and a node that stops answering is simply measured again later.
 */
internal class PreferredEdgeDns(
    private val system: Dns = Dns.SYSTEM,
    private val clock: () -> Long = System::currentTimeMillis,
    private val handshakeMs: (String, InetAddress) -> Long = ::measureHandshakeMs,
) : Dns {
    private val measured = ConcurrentHashMap<String, Measurement>()
    private val probing = ConcurrentHashMap<String, CountDownLatch>()
    private val executor = Executors.newFixedThreadPool(PROBE_THREADS) { runnable ->
        Thread(runnable, "edge-probe").apply { isDaemon = true }
    }

    override fun lookup(hostname: String): List<InetAddress> {
        val addresses = system.lookup(hostname)
        if (addresses.size < 2 || !hostname.endsWith(EDGE_SUFFIX)) return addresses
        // The pool is shared by every host of the CDN, so one warm-up serves the others too: only a table
        // with nothing in it waits, and only until a quick node has answered.
        val cold = addresses.none { measured.containsKey(it.hostAddress) }
        val pending = probe(hostname, addresses)
        if (cold) awaitQuickNode(addresses, pending)
        return addresses.sortedBy { address -> rank(address) }
    }

    /** Starts a measurement for every address whose last one aged out, joining one already in flight. */
    private fun probe(hostname: String, addresses: List<InetAddress>): List<CountDownLatch> {
        val pending = mutableListOf<CountDownLatch>()
        for (address in addresses) {
            val key = address.hostAddress
            val last = measured[key]
            if (last != null && clock() - last.atMs < MEASUREMENT_TTL_MS) continue
            val latch = CountDownLatch(1)
            val running = probing.putIfAbsent(key, latch)
            if (running != null) {
                pending += running
                continue
            }
            pending += latch
            executor.execute {
                try {
                    measured[key] = Measurement(handshakeMs(hostname, address), clock())
                } finally {
                    probing.remove(key, latch)
                    latch.countDown()
                }
            }
        }
        return pending
    }

    private fun awaitQuickNode(addresses: List<InetAddress>, pending: List<CountDownLatch>) {
        val deadline = clock() + FIRST_RESULT_WAIT_MS
        while (pending.any { it.count > 0L } && clock() < deadline &&
            addresses.none { measured[it.hostAddress]?.isQuick() == true }) {
            Thread.sleep(POLL_MS)
        }
    }

    /** Quick handshakes first, then what is unmeasured, then the slow ones, then the ones that failed. */
    private fun rank(address: InetAddress): Long {
        val ms = measured[address.hostAddress]?.ms ?: return UNKNOWN_RANK
        return when {
            ms < 0L -> FAILED_RANK
            ms >= SLOW_HANDSHAKE_MS -> SLOW_RANK + ms
            else -> ms
        }
    }

    private fun Measurement.isQuick(): Boolean = ms in 0 until SLOW_HANDSHAKE_MS

    private data class Measurement(val ms: Long, val atMs: Long)

    private companion object {
        const val EDGE_SUFFIX = ".mzstatic.com"
        const val PROBE_THREADS = 8
        const val MEASUREMENT_TTL_MS = 10 * 60_000L
        const val FIRST_RESULT_WAIT_MS = 1_500L
        const val POLL_MS = 5L
        const val SLOW_HANDSHAKE_MS = 1_500L
        const val UNKNOWN_RANK = 100_000L
        const val SLOW_RANK = 200_000L
        const val FAILED_RANK = 300_000L
    }
}

/** Milliseconds a handshake with [address] took, or [FAILED_HANDSHAKE_MS] when it never completed. */
internal fun measureHandshakeMs(hostname: String, address: InetAddress): Long {
    val startedAt = System.nanoTime()
    return try {
        Socket().use { socket ->
            socket.connect(InetSocketAddress(address, HTTPS_PORT), PROBE_CONNECT_TIMEOUT_MS)
            socket.soTimeout = PROBE_HANDSHAKE_TIMEOUT_MS
            (SSLSocketFactory.getDefault() as SSLSocketFactory)
                .createSocket(socket, hostname, HTTPS_PORT, true)
                .let { it as SSLSocket }
                .use { it.startHandshake() }
        }
        (System.nanoTime() - startedAt) / NANOS_PER_MILLI
    } catch (_: Exception) {
        FAILED_HANDSHAKE_MS
    }
}

internal const val FAILED_HANDSHAKE_MS = -1L
private const val HTTPS_PORT = 443
private const val PROBE_CONNECT_TIMEOUT_MS = 1_500
private const val PROBE_HANDSHAKE_TIMEOUT_MS = 3_000
private const val NANOS_PER_MILLI = 1_000_000L
