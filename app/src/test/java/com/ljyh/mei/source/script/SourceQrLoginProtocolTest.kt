package com.ljyh.mei.source.script

import com.google.gson.JsonObject
import com.google.gson.JsonParser
import com.ljyh.mei.source.api.SourceErrorCode
import com.ljyh.mei.source.api.SourceException
import com.ljyh.mei.ui.screen.source.awaitSourceQrLogin
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class SourceQrLoginProtocolTest {
    private val ticket = """{"nonce":"demo /+%="}"""
    private val entry = "https://h5.kugou.com/apps/loginQRCode/html/index.html"
    private val url = "$entry?appid=3116&qrcode=sample%2Bcode"

    private fun challenge(link: String = url, value: String = ticket) = JsonObject().apply {
        addProperty("ticket", value)
        addProperty("url", link)
    }

    private fun assertInvalid(block: () -> Unit) {
        val error = assertThrows(SourceException::class.java) { block() }
        assertEquals(SourceErrorCode.INVALID_RESPONSE.name, error.message)
        assertEquals(SourceErrorCode.INVALID_RESPONSE, error.code)
    }

    @Test fun challengePreservesOpaqueTicketAndRequiresAllThreeActions() {
        val actions = setOf("startQrLogin", "pollQrLogin", "cancelQrLogin")
        assertTrue(supportsSourceQrLogin(actions + "webLogin"))
        for (action in actions) assertFalse(supportsSourceQrLogin(actions - action))
        val parsed = parseSourceQrChallenge(challenge(), "kugou", listOf("*.kugou.com"))
        assertEquals(ticket, parsed.ticket)
        assertEquals(url, parsed.url)
        assertFalse(parsed.toString().contains(ticket))
        assertFalse(parsed.toString().contains(url))
        for (bad in listOf(" ", "abc\u0000def", "line\nbreak", "x".repeat(2049))) {
            assertInvalid { parseSourceQrChallenge(challenge(value = bad), "kugou", listOf("*.kugou.com")) }
        }
        assertInvalid { parseSourceQrChallenge(challenge().apply { addProperty("ticket", 42) }, "kugou", listOf("*.kugou.com")) }
    }

    @Test fun kugouOnlyAcceptsItsOfficialQrLoginPageAndApplication() {
        val grants = listOf("*.kugou.com")
        val alternateOrder = "$entry?qrcode=sample&appid=3116"
        assertEquals(alternateOrder, parseSourceQrChallenge(challenge(alternateOrder), "kugou", grants).url)
        for (bad in listOf(
            url.replace("h5.", "www."), url.replace("/html/", "/else/../html/"),
            "$entry?appid=3116", "$entry?appid=3116&qrcode=", "$entry?appid=3116&qrcode=%0A",
            "$entry?appid=1058&qrcode=sample", "$url&qrcode=second", "$url&next=https://example.org/",
        )) assertInvalid { parseSourceQrChallenge(challenge(bad), "kugou", grants) }
        assertInvalid { parseSourceQrChallenge(challenge(), "kugou", listOf("www.kugou.com")) }
    }

    @Test fun genericChallengesRequireApprovedPublicHttpsOrigins() {
        val origin = "login.example.org"
        val good = "https://$origin:443/approve"
        assertEquals(good, parseSourceQrChallenge(challenge(good), "other", listOf("*.example.org")).url)
        for (bad in listOf(
            "http://$origin", "https://$origin:444/approve", "https://user@$origin", "https://@$origin",
            "https://$origin/approve#extra", "https://$origin.evil.org/approve", "https://[::1]/approve",
        )) assertInvalid { parseSourceQrChallenge(challenge(bad), "other", listOf(origin)) }
        for (local in listOf("127.0.0.1", "0x7f.0x0.0x0.0x1", "localhost", "router.local", "router.home.arpa")) {
            assertInvalid { parseSourceQrChallenge(challenge("https://$local/"), "other", listOf(local)) }
        }
    }

    @Test fun onlyAnExplicitConfirmedPollCanReplaceOrClearSessionKeys() {
        val original = mapOf("credential" to "old")
        val metadata = original + ("attempt" to "digest")
        val keys = setOf("credential")
        val pending = JsonParser.parseString("""{"state":"scanned","authenticated":false}""")
        val confirmed = JsonParser.parseString("""{"state":"authenticated","authenticated":true}""")
        for (action in listOf("startQrLogin", "pollQrLogin", "cancelQrLogin")) {
            verifySourceQrStorage(action, pending, original, metadata, keys, true)
            assertInvalid { verifySourceQrStorage(action, pending, original, emptyMap(), keys, true) }
            assertInvalid { verifySourceQrStorage(action, pending, original, metadata, emptySet(), true) }
            if (action != "pollQrLogin") {
                assertInvalid { verifySourceQrStorage(action, confirmed, original, emptyMap(), keys, true) }
            }
        }
        val updated = mapOf("credential" to "verified")
        assertInvalid { verifySourceQrStorage("pollQrLogin", confirmed, original, updated, keys, false) }
        verifySourceQrStorage("pollQrLogin", confirmed, original, updated, keys, true)
        assertInvalid { verifySourceQrStorage("pollQrLogin", JsonParser.parseString("""{"hostEffect":{}}"""), original, original, keys, true) }
    }

    @Test fun waitsForConfirmationAfterScanAndRetainsConfirmedSession() = runTest {
        val states = listOf(SourceQrPoll.PENDING, SourceQrPoll.SCANNED, SourceQrPoll.AUTHENTICATED).iterator()
        var scans = 0
        val terminal = awaitSourceQrLogin(
            start = { SourceQrChallenge(ticket, url) },
            show = { assertEquals(url, it) },
            poll = { assertEquals(ticket, it); states.next() },
            onScanned = { scans++ },
            cancel = { error("A confirmed challenge should not be cancelled") },
        )
        assertEquals(SourceQrPoll.AUTHENTICATED, terminal)
        assertEquals(1, scans)
    }

    @Test fun anUnconfirmedChallengeExpiresAfterBoundedPolling() = runTest {
        var calls = 0
        val abandoned = mutableListOf<String>()
        val terminal = awaitSourceQrLogin(
            start = { SourceQrChallenge(ticket, url) }, show = {},
            poll = { calls++; SourceQrPoll.PENDING }, onScanned = {},
            cancel = { abandoned += it },
        )
        assertEquals(SourceQrPoll.EXPIRED, terminal)
        assertEquals(60, calls)
        assertEquals(listOf(ticket), abandoned)
    }

    @Test fun closingDuringAPollCancelsOnlyTheCurrentTicket() = runTest {
        val polling = CompletableDeferred<Unit>()
        val abandoned = mutableListOf<String>()
        val job = launch {
            awaitSourceQrLogin(start = { SourceQrChallenge(ticket, url) }, show = {},
                poll = { polling.complete(Unit); kotlinx.coroutines.awaitCancellation() },
                onScanned = {}, cancel = { abandoned += it })
        }
        polling.await()
        job.cancelAndJoin()
        assertEquals(listOf(ticket), abandoned)
    }

    @Test fun pollingRequiresConsistentStateAndBooleanReceipt() {
        for (state in SourceQrPoll.entries) {
            val signedIn = state == SourceQrPoll.AUTHENTICATED
            fun receipt(flag: Boolean) = JsonObject().apply {
                addProperty("state", state.name.lowercase())
                addProperty("authenticated", flag)
            }
            assertEquals(state, parseSourceQrPoll(receipt(signedIn)))
            assertInvalid { parseSourceQrPoll(receipt(!signedIn)) }
        }
        for (bad in listOf("null", "[]", "{}", """{"state":"unknown","authenticated":false}""",
            """{"state":"pending"}""", """{"state":"authenticated","authenticated":"true"}""")) {
            assertInvalid { parseSourceQrPoll(JsonParser.parseString(bad)) }
        }
    }
}
