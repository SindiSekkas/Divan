package app.divan

import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.ServiceConnection
import android.os.IBinder
import de.blinkt.openvpn.R as OpenVpnR
import de.blinkt.openvpn.VpnProfile
import de.blinkt.openvpn.core.ConfigParser
import de.blinkt.openvpn.core.ConnectionStatus
import de.blinkt.openvpn.core.IOpenVPNServiceInternal
import de.blinkt.openvpn.core.OpenVPNService
import de.blinkt.openvpn.core.ProfileManager
import de.blinkt.openvpn.core.VPNLaunchHelper
import de.blinkt.openvpn.core.VpnStatus
import java.io.StringReader

/** OpenVPN (the engine of "OpenVPN for Android", built into divan) carrying only divan's own traffic. */
object Vpn {
    private fun profile(ctx: Context, config: String, user: String, pass: String): VpnProfile {
        val cp = ConfigParser()
        cp.parseConfig(StringReader(config))
        return cp.convertProfile().apply {
            mName = "divan"
            mAllowedAppsVpnAreDisallowed = false // i.e. the list below is the only app that goes through the VPN
            mAllowedAppsVpn = hashSetOf(ctx.packageName)
            if (user.isNotEmpty()) mUsername = user
            if (pass.isNotEmpty()) mPassword = pass
        }
    }

    /** null if the .ovpn is usable as is, otherwise what's wrong with it. */
    fun check(ctx: Context, config: String, user: String, pass: String): String? = try {
        val vp = profile(ctx, config, user, pass)
        val err = vp.checkProfile(ctx)
        when {
            err != OpenVpnR.string.no_error_found -> ctx.getString(err)
            vp.needUserPWInput(null, null) != 0 -> ctx.getString(R.string.vpn_needs_login)
            else -> null
        }
    } catch (e: Exception) {
        ctx.getString(R.string.vpn_bad_file, e.message)
    }

    fun start(ctx: Context, config: String, user: String, pass: String) {
        val vp = profile(ctx, config, user, pass)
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

    /** [onChange] gets the state as a string resource. */
    fun listen(onChange: (on: Boolean, text: Int) -> Unit) = VpnStatus.addStateListener(object : VpnStatus.StateListener {
        override fun updateState(state: String?, logmessage: String?, localizedResId: Int, level: ConnectionStatus?, intent: Intent?) {
            val text = when (level) {
                ConnectionStatus.LEVEL_CONNECTED -> R.string.vpn_connected
                ConnectionStatus.LEVEL_NOTCONNECTED, null, ConnectionStatus.UNKNOWN_LEVEL -> R.string.vpn_off
                ConnectionStatus.LEVEL_AUTH_FAILED -> R.string.vpn_auth_failed
                ConnectionStatus.LEVEL_NONETWORK -> R.string.vpn_no_network
                ConnectionStatus.LEVEL_VPNPAUSED -> R.string.vpn_paused
                else -> R.string.vpn_connecting
            }
            val on = level != null && level !in setOf(
                ConnectionStatus.LEVEL_NOTCONNECTED, ConnectionStatus.UNKNOWN_LEVEL, ConnectionStatus.LEVEL_AUTH_FAILED
            )
            onChange(on, text)
        }

        override fun setConnectedVPN(uuid: String?) {}
    })
}
