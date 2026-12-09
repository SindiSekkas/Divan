package app.divan

import de.blinkt.openvpn.core.ConnectionStatus.LEVEL_AUTH_FAILED
import de.blinkt.openvpn.core.ConnectionStatus.LEVEL_CONNECTED
import de.blinkt.openvpn.core.ConnectionStatus.LEVEL_CONNECTING_NO_SERVER_REPLY_YET
import de.blinkt.openvpn.core.ConnectionStatus.LEVEL_CONNECTING_SERVER_REPLIED
import de.blinkt.openvpn.core.ConnectionStatus.LEVEL_NOTCONNECTED
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Test

class VpnTest {
    @Test
    fun phases() {
        assertEquals(VpnPhase.TUNNEL, vpnPhase(VpnPhase.SERVER, LEVEL_CONNECTING_SERVER_REPLIED))
        assertEquals(VpnPhase.SITES, vpnPhase(VpnPhase.TUNNEL, LEVEL_CONNECTED)) // connected isn't "works" yet
        assertNull(vpnPhase(VpnPhase.OK, LEVEL_CONNECTED))
        assertEquals(VpnPhase.SERVER, vpnPhase(VpnPhase.OK, LEVEL_CONNECTING_NO_SERVER_REPLY_YET)) // lost, reconnecting
        assertNull(vpnPhase(VpnPhase.DEAD, LEVEL_CONNECTING_NO_SERVER_REPLY_YET)) // OpenVPN's retries don't blink
        assertNull(vpnPhase(VpnPhase.DEAD, LEVEL_CONNECTING_SERVER_REPLIED))
        assertEquals(VpnPhase.SITES, vpnPhase(VpnPhase.DEAD, LEVEL_CONNECTED)) // one of them got through
        assertEquals(VpnPhase.DEAD, vpnPhase(VpnPhase.TUNNEL, LEVEL_AUTH_FAILED))
        assertEquals(VpnPhase.SITES, vpnPhase(VpnPhase.OFF, LEVEL_CONNECTED)) // it was on when divan started
        assertNull(vpnPhase(VpnPhase.SERVER, LEVEL_NOTCONNECTED))
    }

    @Test
    fun saved() {
        val a = SavedVpn("a", "a", "", okAt = 10)
        val b = SavedVpn("b", "b", "", okAt = 20)
        val broke = SavedVpn("c", "c", "", okAt = 30, badAt = 40)
        val new = SavedVpn("d", "d", "")
        assertEquals(b, lastGood(listOf(new, a, b, broke), "d"))
        assertEquals(a, lastGood(listOf(new, a, b, broke), "b")) // never the one that just failed
        assertNull(lastGood(listOf(new, broke), "a"))
        assertEquals(vpnId("remote h 1194\n"), vpnId("remote h 1194"))
        assertNotEquals(vpnId("remote h 1194"), vpnId("remote h 1195"))
    }

    @Test
    fun country() {
        assertEquals("NL", traceCountry("fl=1\nip=1.2.3.4\nloc=NL\ntls=TLSv1.3\n"))
        assertEquals("", traceCountry("fl=1\nloc=T1\n")) // Tor
        assertEquals("", traceCountry(""))
    }
}
