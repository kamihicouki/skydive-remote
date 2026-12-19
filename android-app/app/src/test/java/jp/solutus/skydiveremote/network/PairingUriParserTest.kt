package jp.solutus.skydiveremote.network

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class PairingUriParserTest {

    @Test
    fun parsesFullLanAndTailscalePairingUri() {
        val parsed = PairingUriParser.parse(
            "skydive://pair?host=192.168.1.42&port=8787&ts=100.98.12.34&token=sec123&name=MacBook%20Air"
        )
        assertEquals(
            PairingConfig(
                primaryEndpoint = "192.168.1.42:8787",
                tailscaleEndpoint = "100.98.12.34:8787",
                token = "sec123",
                hostName = "MacBook Air"
            ),
            parsed
        )
    }

    @Test
    fun fallsBackToTailscaleWhenLanMissing() {
        val parsed = PairingUriParser.parse(
            "skydive://pair?ts=100.98.12.34&port=9000"
        )
        assertEquals(
            PairingConfig(
                primaryEndpoint = "100.98.12.34:9000",
                tailscaleEndpoint = null,
                token = "",
                hostName = ""
            ),
            parsed
        )
    }

    @Test
    fun rejectsUnknownSchemeOrMissingHost() {
        assertNull(PairingUriParser.parse("https://example.com/pair?host=192.168.1.42"))
        assertNull(PairingUriParser.parse("skydive://other?host=192.168.1.42"))
        assertNull(PairingUriParser.parse("skydive://pair?port=8787"))
    }
}
