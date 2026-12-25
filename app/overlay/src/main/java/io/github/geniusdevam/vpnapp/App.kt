package io.github.geniusdevam.vpnapp

import de.blinkt.openvpn.core.ICSOpenVPNApplication
import kotlin.concurrent.thread

/**
 * Starts the app's own logic with the process, not with the first screen. Android can start the VPN service without any screen
 * (Always-on VPN after a reboot, or a restart after the app's process ended), and that tunnel needs the same supervision as one the
 * user started: recognised, shown with its server, and switched to another server when this one is gone.
 */
class App : ICSOpenVPNApplication() {
    override fun onCreate() {
        super.onCreate()
        PlainFiles.remove(this) // before the VPN service can load its saved profile
        // Loading the saved data (server list, history) takes a while on a slow phone. Android gives a service 20 seconds to start,
        // counted from here and at its slowest just after boot, so the service does not wait for it: a tunnel that starts meanwhile is
        // recognised as soon as the data is there. The screen, which needs the data, waits for it in its own call of init().
        thread(name = "session-init") { Session.init(this) }
    }
}
