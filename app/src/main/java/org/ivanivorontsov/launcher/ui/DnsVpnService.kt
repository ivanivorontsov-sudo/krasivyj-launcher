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
import java.util.concurrent.ArrayBlockingQueue
import java.util.concurrent.ThreadPoolExecutor
import java.util.concurrent.TimeUnit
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
        if (privateDnsStrict(this)) {
            // Android applies strict Private DNS to the VPN's DNS servers too and can only reach resolvers inside
            // the VPN's routes, so with this tunnel every lookup would fail ("no internet"). A strict Private DNS
            // already does the filtering, therefore the tunnel is neither needed nor started.
            getSharedPreferences(PREFS, MODE_PRIVATE).edit().putBoolean(KEY_ENABLED, false).putBoolean(KEY_ERROR, false)
                .putBoolean(KEY_STRICT_CONFLICT, true).apply()
            android.widget.Toast.makeText(this, "Включён «Частный DNS» с именем хоста: встроенный DNS-VPN не нужен и не запускается, чтобы не оставить телефон без интернета", android.widget.Toast.LENGTH_LONG).show()
            stopForeground(STOP_FOREGROUND_REMOVE)
            stopSelf()
            return START_NOT_STICKY
        }
        getSharedPreferences(PREFS, MODE_PRIVATE).edit().putBoolean(KEY_STRICT_CONFLICT, false).apply()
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
                // The tunnel fd is read by a dedicated thread; make that explicit rather than rely on defaults.
                .setBlocking(true)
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
            val upstream = DnsUpstream(if (family) DnsUpstream.FAMILY_SERVERS else DnsUpstream.DEFAULT_SERVERS, { protect(it) })
            var lastUpstreamOk = true
            val proxy = DnsProxy(upstream::forward, TUN_MTU) { ok ->
                if (ok != lastUpstreamOk) { lastUpstreamOk = ok; prefs.edit().putBoolean(KEY_UPSTREAM_ERROR, !ok).apply() }
            }
            // Queries are answered in parallel: one slow or unreachable resolver must not stall every other lookup.
            val pool = ThreadPoolExecutor(2, 8, 20, TimeUnit.SECONDS, ArrayBlockingQueue(128), ThreadPoolExecutor.DiscardOldestPolicy())
            val packet = ByteArray(MAX_TUN_PACKET)
            fun write(reply: ByteArray?) {
                if (reply == null) return
                synchronized(output) { runCatching { output.write(reply) } }
            }

            try {
                while (isCurrent(session)) {
                    val length = try {
                        input.read(packet)
                    } catch (error: Exception) {
                        if (!isCurrent(session)) break
                        throw error
                    }
                    if (length < 0) break
                    if (length == 0) { Thread.sleep(20); continue }
                    when (proxy.classify(packet, length)) {
                        DnsProxy.Kind.TCP -> write(proxy.tcpReset(packet, length))
                        DnsProxy.Kind.DNS_QUERY -> {
                            val copy = packet.copyOf(length)
                            pool.execute { if (isCurrent(session)) write(runCatching { proxy.answer(copy, copy.size) }.getOrNull()) }
                        }
                        DnsProxy.Kind.IGNORE -> {}
                    }
                }
            } finally {
                pool.shutdownNow()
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
        const val KEY_STRICT_CONFLICT = "strict_private_dns"

        /** `private_dns_mode == hostname` (strict). Unreadable -> not strict. */
        fun privateDnsStrict(ctx: android.content.Context): Boolean = runCatching {
            android.provider.Settings.Global.getString(ctx.contentResolver, "private_dns_mode")
        }.getOrNull()?.trim()?.lowercase() == "hostname"

        private const val CHANNEL = "uyut_dns_vpn"
        private const val NOTIFICATION_ID = 7042
        private const val DNS_PORT = 53
        private const val TUN_MTU = 1500
        private const val TUN_ADDRESS = "10.111.0.2"
        private const val VIRTUAL_DNS = "10.111.0.1"
        private const val MAX_TUN_PACKET = 32_767

    }
}
