package org.ivanivorontsov.launcher.ui

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Intent
import android.net.VpnService
import android.os.Build
import android.os.ParcelFileDescriptor
import java.io.FileInputStream
import java.io.FileOutputStream
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.InetAddress
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong
import kotlin.concurrent.thread

/**
 * DNS-only VPN proxy.
 *
 * The TUN interface gets its own client address (.2), while the virtual DNS server is .1.
 * Only packets addressed to .1 are routed into the TUN; ordinary application traffic never enters it.
 */
class DnsVpnService : VpnService() {
    private val lifecycleLock = Any()
    private val running = AtomicBoolean(false)
    private val generation = AtomicLong(0L)

    @Volatile private var tun: ParcelFileDescriptor? = null
    @Volatile private var worker: Thread? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        val locked = org.ivanivorontsov.launcher.stop.ParentShield.dnsLockActive()
        if (intent?.action == ACTION_STOP) {
            // Parental DNS lock: only the password-unlocked Stop Screen settings may switch DNS off.
            if (locked && intent.getBooleanExtra(EXTRA_AUTHORIZED, false).not()) {
                android.widget.Toast.makeText(this, "DNS закреплён родительским контролем (Стоп-экран)", android.widget.Toast.LENGTH_LONG).show()
                if (tunnelUp) return START_STICKY
                stopSelf()
                return START_NOT_STICKY
            }
            stopTunnel()
            stopSelf()
            return START_NOT_STICKY
        }

        val family = locked || (intent?.getBooleanExtra(EXTRA_FAMILY, false)
            ?: getSharedPreferences(PREFS, MODE_PRIVATE).getBoolean(EXTRA_FAMILY, false))
        getSharedPreferences(PREFS, MODE_PRIVATE).edit().putBoolean(EXTRA_FAMILY, family).apply()

        startForeground(NOTIFICATION_ID, notification(family))
        startTunnel(family)
        return START_STICKY
    }

    private fun startTunnel(family: Boolean) {
        synchronized(lifecycleLock) {
            val session = generation.incrementAndGet()
            running.set(true)
            startedAt = android.os.SystemClock.elapsedRealtime()
            tunnelFamily = family

            // Invalidate and close the previous session before the replacement is established.
            runCatching { tun?.close() }
            tun = null
            worker?.interrupt()

            worker = thread(name = "SuperSmartDnsTunnel-$session") {
                runTunnel(family, session)
            }
        }
    }

    private fun runTunnel(family: Boolean, session: Long) {
        var sessionTun: ParcelFileDescriptor? = null
        var failed = false
        val prefs = getSharedPreferences(PREFS, MODE_PRIVATE)

        try {
            val builder = Builder()
                .setSession(if (family) "СуперСмарт · AdGuard Family DNS" else "СуперСмарт · AdGuard DNS")
                .setMtu(TUN_MTU)
                // Do not reuse the DNS server address as the interface's own address.
                .addAddress(TUN_ADDRESS, 32)
                .addDnsServer(VIRTUAL_DNS)
                // Host route only: normal IPv4/IPv6 internet traffic remains outside this VPN.
                .addRoute(VIRTUAL_DNS, 32)

            sessionTun = builder.establish()
                ?: throw IllegalStateException("VPN permission was not granted")

            val accepted = synchronized(lifecycleLock) {
                if (generation.get() != session || !running.get()) {
                    false
                } else {
                    tun = sessionTun
                    true
                }
            }
            if (!accepted) return
            tunnelUp = true

            prefs.edit()
                .putBoolean(KEY_ENABLED, true)
                .putBoolean(KEY_ERROR, false)
                .putBoolean(KEY_UPSTREAM_ERROR, false)
                .apply()

            val input = FileInputStream(sessionTun!!.fileDescriptor)
            val output = FileOutputStream(sessionTun!!.fileDescriptor)
            val packet = ByteArray(MAX_TUN_PACKET)

            while (isCurrent(session)) {
                val length = try {
                    input.read(packet)
                } catch (error: Exception) {
                    if (!isCurrent(session)) break
                    throw error
                }
                if (length < 0) break

                val request = DnsPacketCodec.parseIpv4UdpDns(packet, length) ?: continue
                val response = forwardDns(request.dnsPayload, family)
                val safeResponse = response ?: DnsPacketCodec.buildServFail(request.dnsPayload)
                if (safeResponse == null) continue

                if (response == null) {
                    prefs.edit().putBoolean(KEY_UPSTREAM_ERROR, true).apply()
                } else {
                    prefs.edit().putBoolean(KEY_UPSTREAM_ERROR, false).apply()
                }

                val reply = DnsPacketCodec.buildIpv4UdpReply(request, safeResponse)
                if (reply.size <= TUN_MTU) {
                    output.write(reply)
                } else {
                    // Oversized DNS answers are returned as SERVFAIL rather than writing a packet
                    // larger than the TUN MTU and risking a stuck resolver on the phone.
                    val fail = DnsPacketCodec.buildServFail(request.dnsPayload) ?: continue
                    output.write(DnsPacketCodec.buildIpv4UdpReply(request, fail))
                    prefs.edit().putBoolean(KEY_UPSTREAM_ERROR, true).apply()
                }
            }
        } catch (_: Exception) {
            if (isCurrent(session)) {
                failed = true
                prefs.edit().putBoolean(KEY_ERROR, true).apply()
            }
        } finally {
            runCatching { sessionTun?.close() }
            synchronized(lifecycleLock) {
                // A stale worker must never close or mark the replacement session as stopped.
                if (generation.get() == session) {
                    if (tun === sessionTun) tun = null
                    running.set(false)
                    tunnelUp = false
                    worker = null
                    prefs.edit().putBoolean(KEY_ENABLED, false).apply()
                    if (failed) prefs.edit().putBoolean(KEY_ERROR, true).apply()
                    stopForeground(STOP_FOREGROUND_REMOVE)
                    stopSelf()
                }
            }
        }
    }

    private fun isCurrent(session: Long): Boolean =
        running.get() && generation.get() == session

    /**
     * Each upstream attempt has its own protected UDP socket. This prevents a delayed response
     * from the first resolver being mistaken for the answer to a later DNS request.
     */
    private fun forwardDns(query: ByteArray, family: Boolean): ByteArray? {
        val queryId = if (query.size >= 2) DnsPacketCodec.u16(query, 0) else return null
        val upstreams = if (family) FAMILY_UPSTREAMS else DEFAULT_UPSTREAMS

        for (upstream in upstreams) {
            try {
                val address = InetAddress.getByName(upstream)
                val answer = DatagramSocket().use { socket ->
                    if (!protect(socket)) throw IllegalStateException("Unable to protect DNS upstream socket")
                    socket.soTimeout = UPSTREAM_TIMEOUT_MS
                    socket.connect(address, DNS_PORT)
                    socket.send(DatagramPacket(query, query.size, address, DNS_PORT))

                    val buffer = ByteArray(MAX_DNS_PACKET)
                    val received = DatagramPacket(buffer, buffer.size)
                    socket.receive(received)

                    if (received.length < 12) {
                        null
                    } else {
                        val candidate = received.data.copyOf(received.length)
                        if (DnsPacketCodec.u16(candidate, 0) == queryId &&
                            (candidate[2].toInt() and 0x80) != 0
                        ) candidate else null
                    }
                }
                if (answer != null) return answer
            } catch (_: Exception) {
                // Try the second official AdGuard IPv4 resolver.
            }
        }
        return null
    }

    private fun stopTunnel() {
        synchronized(lifecycleLock) {
            generation.incrementAndGet()
            running.set(false)
            runCatching { tun?.close() }
            tun = null
            worker?.interrupt()
            worker = null
            tunnelUp = false
        }
        getSharedPreferences(PREFS, MODE_PRIVATE).edit().putBoolean(KEY_ENABLED, false).apply()
        stopForeground(STOP_FOREGROUND_REMOVE)
    }

    override fun onRevoke() {
        stopTunnel()
        org.ivanivorontsov.launcher.stop.ParentShield.onOwnVpnRevoked()
        super.onRevoke()
    }

    override fun onDestroy() {
        stopTunnel()
        super.onDestroy()
    }

    private fun notification(family: Boolean): Notification {
        val manager = getSystemService(NotificationManager::class.java)
        if (Build.VERSION.SDK_INT >= 26) {
            manager.createNotificationChannel(
                NotificationChannel(CHANNEL, "СуперСмарт · DNS", NotificationManager.IMPORTANCE_LOW)
            )
        }
        val stop = PendingIntent.getService(
            this,
            1,
            Intent(this, DnsVpnService::class.java).setAction(ACTION_STOP),
            PendingIntent.FLAG_UPDATE_CURRENT or
                if (Build.VERSION.SDK_INT >= 23) PendingIntent.FLAG_IMMUTABLE else 0
        )
        val builder = if (Build.VERSION.SDK_INT >= 26) {
            Notification.Builder(this, CHANNEL)
        } else {
            @Suppress("DEPRECATION")
            Notification.Builder(this)
        }
        return builder.setSmallIcon(android.R.drawable.stat_sys_warning)
            .setContentTitle("СуперСмарт · DNS включён")
            .setContentText(if (family) "AdGuard Family · фильтр сайтов" else "AdGuard DNS · стандартный")
            .setOngoing(true)
            .addAction(Notification.Action.Builder(null, "Выключить DNS", stop).build())
            .build()
    }

    companion object {
        const val ACTION_START = "org.ivanivorontsov.launcher.DNS_START"
        const val ACTION_STOP = "org.ivanivorontsov.launcher.DNS_STOP"
        const val EXTRA_FAMILY = "family_dns"
        /** Set only by the password-unlocked Stop Screen settings: allows switching DNS off under the lock. */
        const val EXTRA_AUTHORIZED = "authorized"
        /** The tunnel is established (the launcher's own VPN is the active one). */
        @Volatile var tunnelUp = false
        @Volatile var tunnelFamily = false
        @Volatile var startedAt = 0L
        const val PREFS = "uyut_dns"
        const val KEY_ERROR = "dns_error"
        const val KEY_ENABLED = "enabled"
        const val KEY_UPSTREAM_ERROR = "upstream_error"

        private const val CHANNEL = "uyut_dns_vpn"
        private const val NOTIFICATION_ID = 7042
        private const val DNS_PORT = 53
        private const val TUN_MTU = 1500
        private const val TUN_ADDRESS = "10.111.0.2"
        private const val VIRTUAL_DNS = "10.111.0.1"
        private const val MAX_TUN_PACKET = 32_767
        private const val MAX_DNS_PACKET = 4_096
        private const val UPSTREAM_TIMEOUT_MS = 1_200

        // Current official AdGuard IPv4 endpoints (primary + secondary).
        private val DEFAULT_UPSTREAMS = listOf("94.140.14.14", "94.140.15.15")
        private val FAMILY_UPSTREAMS = listOf("94.140.14.15", "94.140.15.16")
    }
}
