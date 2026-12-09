package app.divan

import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.ServiceConnection
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.SystemClock
import de.blinkt.openvpn.R as OpenVpnR
import de.blinkt.openvpn.VpnProfile
import de.blinkt.openvpn.core.ConfigParser
import de.blinkt.openvpn.core.Connection
import de.blinkt.openvpn.core.ConnectionStatus
import de.blinkt.openvpn.core.IOpenVPNServiceInternal
import de.blinkt.openvpn.core.OpenVPNService
import de.blinkt.openvpn.core.ProfileManager
import de.blinkt.openvpn.core.VPNLaunchHelper
import de.blinkt.openvpn.core.VpnStatus
import java.io.StringReader
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.HttpURLConnection
import java.net.InetSocketAddress
import java.net.Proxy
import java.net.Socket
import java.net.URL
import kotlin.concurrent.thread
import kotlin.random.Random

/** How far the VPN got. The pages get its name in lower case and word it themselves (assets/vpn.js). */
enum class VpnPhase {
    OFF,
    ASK, // the TV asks whether divan may make a VPN
    SERVER, TUNNEL, // connecting: waiting for the server; it answered
    SITES, // connected, finding out whether websites open
    OK, // they do
    BAD, // connected, but they don't
    DEAD; // can't connect

    val connecting get() = this == SERVER || this == TUNNEL
    val connected get() = this == SITES || this == OK || this == BAD
    val failed get() = this == BAD || this == DEAD
}

/** A VPN from the phone: [conf] is the .ovpn file, [cc] the country it comes out in ("" until it has worked once).
 *  [ms], [okAt] and [badAt] are what the last checks found: how fast a page opened, when one did and when none did. */
data class SavedVpn(
    val id: String, val name: String, val conf: String, val user: String = "", val pass: String = "",
    val cc: String = "", val ms: Int = 0, val okAt: Long = 0, val badAt: Long = 0,
)

/** The same file again is the same VPN. */
fun vpnId(conf: String) = Integer.toHexString(conf.trim().hashCode())

/** What to go back to when [cur] fails: the other VPN that worked last. */
fun lastGood(list: List<SavedVpn>, cur: String) = list.filter { it.id != cur && it.okAt > it.badAt }.maxByOrNull { it.okAt }

/** Where OpenVPN reporting [level] takes us from [now], null = nowhere. OpenVPN retries forever, so DEAD holds until
 *  it's really connected; otherwise a dead server would blink "connecting" all the time. */
fun vpnPhase(now: VpnPhase, level: ConnectionStatus?): VpnPhase? = when (level) {
    ConnectionStatus.LEVEL_CONNECTED -> VpnPhase.SITES.takeUnless { now.connected }
    ConnectionStatus.LEVEL_START, ConnectionStatus.LEVEL_CONNECTING_NO_SERVER_REPLY_YET ->
        VpnPhase.SERVER.takeUnless { now == VpnPhase.DEAD || now.connecting }
    ConnectionStatus.LEVEL_CONNECTING_SERVER_REPLIED -> VpnPhase.TUNNEL.takeUnless { now == VpnPhase.DEAD || now == it }
    ConnectionStatus.LEVEL_AUTH_FAILED, ConnectionStatus.LEVEL_WAITING_FOR_USER_INPUT,
    ConnectionStatus.LEVEL_NONETWORK, ConnectionStatus.LEVEL_VPNPAUSED -> VpnPhase.DEAD
    else -> null
}

/** A page opened: in how many ms, and in which country ("" = no telling). */
class Reach(val ms: Int, val cc: String)

/** The country in the answer of Cloudflare's /cdn-cgi/trace ("loc=NL" among other lines). */
fun traceCountry(body: String) = Regex("^loc=([A-Z]{2})$", RegexOption.MULTILINE).find(body)?.groupValues?.get(1) ?: ""

/** Turns VPNs on and off, and keeps finding out whether websites open through the one that's on: "connected" alone
 *  doesn't mean they do. Main thread only. [changed] gets the phase before the change. */
class VpnControl(
    private val ctx: Context, private val store: Store, private val proxyPort: Int, private val changed: (VpnPhase) -> Unit,
) {
    var phase = VpnPhase.OFF
        private set
    /** Why it's DEAD: "auth" = wrong login, "net" = the TV is offline, "" = the server doesn't answer. */
    var why = ""
        private set
    /** Each VPN's server: ms to its answer, −1 = none. Not here = no telling. */
    val pings = HashMap<String, Int>()
    private val main = Handler(Looper.getMainLooper())
    private var turn = 0 // changes with the phase, so a check that comes back late is dropped
    private var off = false // turned off here, so OpenVPN is to stop, whatever it still says
    private var awake = true
    private var pingedAt = 0L
    private val giveUp = Runnable { to(VpnPhase.DEAD) }
    private val ended = Runnable { if (phase.connecting) to(VpnPhase.DEAD) else if (phase.connected) to(VpnPhase.OFF) }
    private val again = Runnable { check() }
    private val listener = object : VpnStatus.StateListener {
        override fun updateState(state: String?, logmessage: String?, localizedResId: Int, level: ConnectionStatus?, intent: Intent?) {
            main.post { level(level) }
        }

        override fun setConnectedVPN(uuid: String?) {}
    }

    init {
        VpnStatus.addStateListener(listener) // says at once if a VPN is already on
    }

    fun close() {
        VpnStatus.removeStateListener(listener)
        main.removeCallbacksAndMessages(null)
        turn++
    }

    fun start(v: SavedVpn) {
        off = false
        main.removeCallbacks(ended)
        store.vpnCur = v.id
        to(VpnPhase.SERVER)
        runCatching { Vpn.start(ctx, v) }.onFailure { to(VpnPhase.DEAD) }
    }

    fun stop() {
        off = true
        Vpn.stop(ctx)
        to(VpnPhase.OFF)
    }

    fun asking() = to(VpnPhase.ASK)
    fun denied() = to(VpnPhase.OFF)

    fun pause() {
        awake = false
        main.removeCallbacks(again)
    }

    fun resume() {
        awake = true
        check()
    }

    private fun level(l: ConnectionStatus?) {
        if (off) {
            val p = vpnPhase(VpnPhase.OFF, l)
            if (p != null && p != VpnPhase.DEAD) Vpn.stop(ctx) // turned off while still starting, it didn't hear
            return
        }
        main.removeCallbacks(ended)
        if (l == ConnectionStatus.LEVEL_NOTCONNECTED) { // also in passing, while one VPN is swapped for another
            main.postDelayed(ended, 6000)
            return
        }
        to(vpnPhase(phase, l) ?: return, when (l) {
            ConnectionStatus.LEVEL_AUTH_FAILED, ConnectionStatus.LEVEL_WAITING_FOR_USER_INPUT -> "auth"
            ConnectionStatus.LEVEL_NONETWORK, ConnectionStatus.LEVEL_VPNPAUSED -> "net"
            else -> ""
        })
    }

    private fun to(p: VpnPhase, because: String = "") {
        val from = phase
        turn++
        main.removeCallbacks(again)
        if (p != VpnPhase.TUNNEL) main.removeCallbacks(giveUp) // TUNNEL goes on with SERVER's deadline
        if (p == VpnPhase.SERVER) main.postDelayed(giveUp, 20_000)
        phase = p
        why = because
        if (p == VpnPhase.SITES) check()
        changed(from)
    }

    /** Do websites open? Asked on connecting, when a page fails to load, and every now and then. */
    fun check() {
        if (!phase.connected || !awake) return
        val mine = ++turn
        main.removeCallbacks(again)
        thread {
            val r = Vpn.reach(proxyPort)
            main.post {
                if (mine != turn) return@post
                store.vpnChecked(store.vpnCur, r)
                to(if (r != null) VpnPhase.OK else VpnPhase.BAD)
                main.postDelayed(again, if (r != null) 60_000 else 10_000)
            }
        }
    }

    /** Which of the saved VPNs' servers are there? Goes out the way everything in divan does, so through a VPN that
     *  works; one that doesn't (or is just connecting) would make them all look dead. */
    fun ping() {
        val now = SystemClock.elapsedRealtime()
        if (phase.connecting || phase == VpnPhase.SITES || phase == VpnPhase.BAD || now - pingedAt < 15_000) return
        pingedAt = now
        for (v in store.vpns) if (v.id != store.vpnCur || !phase.connected) thread {
            val ms = Vpn.ping(ctx, v)
            main.post {
                if (ms == null) pings.remove(v.id) else pings[v.id] = ms
                changed(phase)
            }
        }
    }
}

/** OpenVPN (the engine of "OpenVPN for Android", built into divan) carrying only divan's own traffic. */
object Vpn {
    private fun profile(ctx: Context, v: SavedVpn): VpnProfile {
        val cp = ConfigParser()
        cp.parseConfig(StringReader(v.conf))
        return cp.convertProfile().apply {
            mName = "divan"
            mAllowedAppsVpnAreDisallowed = false // i.e. the list below is the only app that goes through the VPN
            mAllowedAppsVpn = hashSetOf(ctx.packageName)
            if (v.user.isNotEmpty()) mUsername = v.user
            if (v.pass.isNotEmpty()) mPassword = v.pass
        }
    }

    /** null if the .ovpn is usable as is (but see [needsLogin]), otherwise what's wrong with it. */
    fun check(ctx: Context, v: SavedVpn): String? = try {
        profile(ctx, v).checkProfile(ctx).takeIf { it != OpenVpnR.string.no_error_found }?.let(ctx::getString)
    } catch (e: Exception) {
        ctx.getString(R.string.vpn_bad_file, e.message)
    }

    fun needsLogin(ctx: Context, v: SavedVpn) = profile(ctx, v).needUserPWInput(null, null) != 0

    fun start(ctx: Context, v: SavedVpn) {
        val vp = profile(ctx, v)
        ProfileManager.setTemporaryProfile(ctx, vp)
        VPNLaunchHelper.startOpenVpn(vp, ctx.applicationContext, "divan", true)
    }

    fun stop(ctx: Context) {
        val app = ctx.applicationContext
        app.bindService(Intent(app, OpenVPNService::class.java).setAction(OpenVPNService.START_SERVICE), object : ServiceConnection {
            override fun onServiceConnected(name: ComponentName, binder: IBinder) {
                runCatching { IOpenVPNServiceInternal.Stub.asInterface(binder).stopVPN(false) }
                app.unbindService(this)
            }

            override fun onServiceDisconnected(name: ComponentName) {}
        }, Context.BIND_AUTO_CREATE)
    }

    /** Opens a tiny page the way websites are opened: through divan's local proxy on [port], and so with divan's DNS
     *  and outside proxy. Two sites, three goes: a single hiccup or a blocked site isn't a broken VPN. null = nothing opened. */
    fun reach(port: Int): Reach? {
        val proxy = Proxy(Proxy.Type.HTTP, InetSocketAddress("127.0.0.1", port))
        for (url in listOf("https://www.cloudflare.com/cdn-cgi/trace", "https://www.google.com/generate_204", "https://www.cloudflare.com/cdn-cgi/trace")) {
            val t0 = SystemClock.elapsedRealtime()
            runCatching {
                val c = URL(url).openConnection(proxy) as HttpURLConnection
                c.connectTimeout = 5000
                c.readTimeout = 5000
                c.setRequestProperty("Connection", "close") // a kept connection could date from before the VPN
                val body = c.inputStream.bufferedReader().use { it.readText() }
                return Reach((SystemClock.elapsedRealtime() - t0).toInt(), traceCountry(body))
            }
            Thread.sleep(1000)
        }
        return null
    }

    /** Is the VPN's server there? ms to its answer, −1 = none, null = can't be told without connecting. */
    fun ping(ctx: Context, v: SavedVpn): Int? {
        val p = runCatching { profile(ctx, v) }.getOrNull() ?: return null
        var sure = true
        for (c in p.mConnections.filter { it.mEnabled }.take(3)) {
            // ponytail: a UDP server with a TLS key (tls-auth, tls-crypt) ignores a hello that isn't signed with it
            if (c.mProxyType != Connection.ProxyType.NONE || c.mUseUdp && p.mUseTLSAuth) { sure = false; continue }
            val t0 = SystemClock.elapsedRealtime()
            val ok = runCatching {
                val to = InetSocketAddress(c.mServerName, c.mServerPort.toInt())
                if (c.mUseUdp) DatagramSocket().use { s ->
                    s.soTimeout = 3000
                    s.connect(to)
                    val hello = helloPacket()
                    repeat(2) { s.send(DatagramPacket(hello, hello.size)) }
                    s.receive(DatagramPacket(ByteArray(64), 64))
                } else Socket().use { it.connect(to, 3000) }
            }.isSuccess
            if (ok) return (SystemClock.elapsedRealtime() - t0).toInt()
        }
        return if (sure) -1 else null
    }

    /** The first packet of an OpenVPN handshake (P_CONTROL_HARD_RESET_CLIENT_V2, 7 in the top five bits): a random
     *  session id, nothing to acknowledge, packet 0. A server answers it, and forgets about us when nothing follows. */
    private fun helloPacket() = byteArrayOf(0x38) + Random.nextBytes(8) + ByteArray(5)
}
