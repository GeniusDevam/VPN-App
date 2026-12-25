package io.github.geniusdevam.vpnapp

import de.blinkt.openvpn.core.ICSOpenVPNApplication

/**
 * Starts the app's own logic with the process, not with the first screen. Android can start the VPN service without any screen
 * (Always-on VPN after a reboot, or a restart after the app's process ended), and that tunnel needs the same supervision as one the
 * user started: recognised, shown with its server, and switched to another server when this one is gone.
 */
class App : ICSOpenVPNApplication() {
    override fun onCreate() {
        super.onCreate()
        PlainFiles.remove(this) // before the VPN service can load its saved profile
        Session.init(this)
    }
}
