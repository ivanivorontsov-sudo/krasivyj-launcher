package org.ivanivorontsov.launcher.stop.core

import org.json.JSONArray
import org.json.JSONObject
import java.util.Locale

/**
 * Settings of the parental-control extras of «Стоп-экран» (1.4.23):
 * VPN interception and the AdGuard Family DNS lock. Stored next to the Stop Screen settings,
 * changed only inside the password-protected Stop Screen settings.
 *
 * Migration: older versions have no record at all -> [DEFAULTS] (both features off, so an update
 * never starts blocking on its own). Unknown/missing fields keep defaults; future fields are ignored.
 */
data class ParentGuardSettings(
    val vpnBlock: Boolean = false,
    val dnsLock: Boolean = false,
    /** Device Owner only, opt-in: forbid changing Wi-Fi settings altogether (DISALLOW_CONFIG_WIFI). */
    val lockWifi: Boolean = false,
    /** Words/phrases searched on screen. A leading «*» matches anywhere inside a word. */
    val words: List<String> = VpnWordDetector.DEFAULT_WORDS,
    /** Packages where on-screen words are never checked (e.g. a banking app that shows «VPN detected»). */
    val exceptions: Set<String> = emptySet(),
) {
    /** Turning a lock off, dropping a word or adding an exception makes protection weaker. */
    fun isLoosening(next: ParentGuardSettings): Boolean {
        if (vpnBlock && !next.vpnBlock) return true
        if (dnsLock && !next.dnsLock) return true
        if (lockWifi && !next.lockWifi) return true
        if (!exceptions.containsAll(next.exceptions)) return true
        val kept = words.map { it.trim() }.filter { it.isNotEmpty() }.toSet()
        val nextWords = next.words.map { it.trim() }.filter { it.isNotEmpty() }.toSet()
        return !nextWords.containsAll(kept)
    }

    fun toJson(): JSONObject = JSONObject().apply {
        put("version", VERSION)
        put("vpnBlock", vpnBlock)
        put("dnsLock", dnsLock)
        put("lockWifi", lockWifi)
        put("words", JSONArray(words))
        put("exceptions", JSONArray(exceptions.sorted()))
    }

    companion object {
        const val VERSION = 1
        val DEFAULTS = ParentGuardSettings()

        fun fromJson(o: JSONObject?): ParentGuardSettings {
            if (o == null) return DEFAULTS
            val words = o.optJSONArray("words")?.let { a -> (0 until a.length()).map { a.optString(it) } }
                ?.let { VpnWordDetector.cleanWords(it) }
            val exceptions = o.optJSONArray("exceptions")?.let { a -> (0 until a.length()).map { a.optString(it).trim() } }
                ?.filter { it.isNotEmpty() }?.toSet()
            return ParentGuardSettings(
                vpnBlock = o.optBoolean("vpnBlock", DEFAULTS.vpnBlock),
                dnsLock = o.optBoolean("dnsLock", DEFAULTS.dnsLock),
                lockWifi = o.optBoolean("lockWifi", DEFAULTS.lockWifi),
                words = words?.takeIf { it.isNotEmpty() } ?: DEFAULTS.words,
                exceptions = exceptions ?: DEFAULTS.exceptions,
            )
        }

        fun parse(text: String?): ParentGuardSettings =
            if (text.isNullOrBlank()) DEFAULTS else runCatching { fromJson(JSONObject(text)) }.getOrDefault(DEFAULTS)
    }
}

/**
 * Finds VPN/proxy mentions in on-screen text. Pure Kotlin so it is unit-tested on the JVM.
 *
 * Matching rules (case-insensitive, «ё» = «е», non-breaking/odd spaces collapsed):
 *  - `*term` — anywhere, also inside a word («ExpressVPN», «TurboVPN», «ВПН-сервис»);
 *  - `term`  — at the start of a word («прокси», «Psiphon3», «v2rayNG»), not in the middle;
 *  - a phrase with spaces («hotspot shield») — the same, spaces match any run of separators.
 */
object VpnWordDetector {
    val DEFAULT_WORDS: List<String> = listOf(
        "*vpn*", "*впн*", "прокси", "proxy", "proton vpn", "hotspot shield", "psiphon", "outline vpn",
        "v2ray*", "xray*", "wireguard", "openvpn", "shadowsocks*", "hiddify*", "amnezia*", "nekobox", "v2box",
        "tunnelbear", "windscribe", "ultrasurf", "orbot", "lantern vpn", "obfs4", "vless", "vmess", "trojan-go", "sing-box",
    )

    data class Term(val raw: String, val pattern: String, val anyBefore: Boolean, val anyAfter: Boolean)

    fun cleanWords(words: List<String>): List<String> =
        words.map { normalize(it) }.filter { it.isNotBlank() && it.trim('*').isNotBlank() }.distinct()

    /** Parses a multi-line / comma-separated text from the settings field. */
    fun parseWordList(text: String): List<String> = cleanWords(text.split('\n', ',', ';'))

    fun compile(words: List<String>): List<Term> = cleanWords(words).map { w ->
        Term(w, w.trim('*').trim(), w.startsWith("*"), w.endsWith("*"))
    }.filter { it.pattern.isNotEmpty() }

    fun normalize(s: String): String {
        val lower = s.lowercase(Locale.ROOT).replace('ё', 'е')
        val sb = StringBuilder(lower.length)
        var space = false
        for (c in lower) {
            val ws = c.isWhitespace() || c == '\u00A0' || c == '\u202F' || c == '\u2007'
            if (ws) { if (!space && sb.isNotEmpty()) sb.append(' '); space = true } else { sb.append(c); space = false }
        }
        return sb.toString().trimEnd()
    }

    /** Display form of a term (without the wildcards). */
    fun label(term: Term) = term.pattern

    /**
     * First matched term, or null.
     * Rules: a word must start at a word boundary unless it begins with «*», and must end at a word
     * boundary unless it ends with «*»; digits right after a word are allowed («Psiphon3»).
     */
    fun find(text: String, terms: List<Term>): String? {
        if (text.isEmpty() || terms.isEmpty()) return null
        val t = normalize(text)
        for (term in terms) {
            var from = 0
            while (true) {
                val i = t.indexOf(term.pattern, from)
                if (i < 0) break
                val end = i + term.pattern.length
                val startOk = term.anyBefore || i == 0 || !t[i - 1].isLetterOrDigit()
                val endOk = term.anyAfter || end >= t.length || !t[end].isLetter()
                if (startOk && endOk) return label(term)
                from = i + 1
            }
        }
        return null
    }

    fun findInWords(text: String, words: List<String>): String? = find(text, compile(words))

    /**
     * Well-known VPN/proxy client packages. Every VPN app must also declare an
     * `android.net.VpnService` service; the launcher checks that too, this list catches the
     * known ones even before Android reports their service (e.g. right after installation).
     */
    val KNOWN_VPN_PACKAGES: Set<String> = setOf(
        "ch.protonvpn.android", "hotspotshield.android.vpn", "com.psiphon3", "com.psiphon3.subscription",
        "org.outline.android.client", "com.v2ray.ang", "com.wireguard.android", "net.openvpn.openvpn",
        "de.blinkt.openvpn", "com.github.shadowsocks", "app.hiddify.com", "org.amnezia.vpn",
        "moe.nb4a", "com.nordvpn.android", "com.expressvpn.vpn", "free.vpn.unblock.proxy.turbovpn",
        "com.tunnelbear.android", "com.windscribe.vpn", "org.torproject.android", "org.getlantern.lantern",
        "com.cloudflare.onedotonedotonedotone", "com.surfshark.vpnclient.android", "com.privateinternetaccess.android",
        "free.vpn.unblock.proxy.vpnmaster", "com.free.vpn.super.hotspot.open", "com.kaspersky.secure.connection",
        "com.avast.android.secureline", "com.adguard.vpn", "com.zaneschepke.wireguardautotunnel",
        "io.nekohasekai.sfa", "com.v2raytun.android", "dev.hexasoftware.v2box",
    )

    fun isKnownVpnPackage(pkg: String?): Boolean {
        if (pkg.isNullOrEmpty()) return false
        if (pkg in KNOWN_VPN_PACKAGES) return true
        val p = pkg.lowercase(Locale.ROOT)
        return p.contains("vpn") || p.contains("v2ray") || p.contains("shadowsocks") || p.contains("wireguard")
    }
}

/**
 * The AdGuard Family DNS lock: only this provider is allowed while the lock is on.
 * Values follow AOSP `Settings.Global.PRIVATE_DNS_MODE` / `PRIVATE_DNS_SPECIFIER`.
 */
object DnsLockPolicy {
    const val FAMILY_HOST = "family.adguard-dns.com"
    val FAMILY_IPV4 = listOf("94.140.14.15", "94.140.15.16")

    const val MODE_OFF = "off"
    const val MODE_OPPORTUNISTIC = "opportunistic"
    const val MODE_HOSTNAME = "hostname"

    enum class Verdict {
        /** Private DNS is family.adguard-dns.com (strict) — the best state. */
        FAMILY_PRIVATE_DNS,
        /** Private DNS off/automatic but the launcher's own Family DNS VPN filters all DNS. */
        FAMILY_VPN,
        /** Private DNS is set to another provider: it bypasses any filtering. */
        OTHER_PRIVATE_DNS,
        /** Nothing filters DNS (Private DNS off/automatic and the Family VPN is not running). */
        UNPROTECTED,
    }

    fun isFamilyHost(host: String?): Boolean {
        val h = host?.trim()?.trimEnd('.')?.lowercase(Locale.ROOT) ?: return false
        return h == FAMILY_HOST
    }

    /**
     * @param mode Private DNS mode as stored by Android, null if unknown (old Android/not readable;
     *             AOSP's default when unset is «opportunistic»).
     * @param ownFamilyVpn the launcher's DNS-only VPN is running with the Family upstreams.
     */
    fun evaluate(mode: String?, specifier: String?, ownFamilyVpn: Boolean): Verdict {
        val m = mode?.trim()?.lowercase(Locale.ROOT)
        if (m == MODE_HOSTNAME) {
            return if (isFamilyHost(specifier)) Verdict.FAMILY_PRIVATE_DNS else Verdict.OTHER_PRIVATE_DNS
        }
        return if (ownFamilyVpn) Verdict.FAMILY_VPN else Verdict.UNPROTECTED
    }

    fun isViolation(v: Verdict) = v == Verdict.OTHER_PRIVATE_DNS || v == Verdict.UNPROTECTED

    /** A foreign VPN is anything with TRANSPORT_VPN while the launcher's own tunnel is not the active one. */
    fun isForeignVpn(vpnTransportActive: Boolean, ownVpnRunning: Boolean): Boolean = vpnTransportActive && !ownVpnRunning

    // ---------------- Settings pages (Accessibility) ----------------

    private val PRIVATE_DNS_TITLES = listOf(
        "частный dns", "персональный dns", "личный dns", "private dns", "приватный dns", "защищенный dns", "частный днс",
        "персональный днс", "dns через tls", "dns-over-tls", "secure dns", "безопасный dns"
    )
    private val PRIVATE_DNS_EDITOR_MARKERS = listOf(
        "имя хоста", "hostname", "host name", "указать хост", "указанный поставщик", "поставщик частного dns",
        "поставщика персонального dns", "поставщика частного dns", "private dns provider", "specified provider",
        "dns-over-tls", "сохранить", "save"
    )
    private val VPN_PAGE_MARKERS = listOf(
        "добавить vpn", "add vpn", "постоянная vpn", "постоянный vpn", "always-on vpn", "блокировать соединения без vpn",
        "block connections without vpn", "профиль vpn", "vpn profile", "настройки vpn", "vpn settings"
    )

    /**
     * Pages where a DNS server can be typed in: Wi-Fi «Изменить сеть» → «Дополнительно» → IP settings
     * (Android, ColorOS/realme, HiOS/Tecno, MIUI, One UI), «Статический»/Static, fields «DNS 1» / «DNS 2».
     * Patterns avoid phrases like «настройки IP-телефонии».
     */
    private const val B = "(?<![\\p{L}\\p{N}])"          // left word boundary (Cyrillic-safe)
    private const val E = "(?![\\p{L}\\p{N}])"          // right word boundary
    private val WIFI_IP_EDITOR = listOf(
        Regex(B + "dns ?[12]" + E), Regex(B + "днс ?[12]" + E), Regex(B + "dns[ -]?сервер ?[12]" + E),
        Regex("настройки ip" + E + "(?!-)"), Regex("параметры ip" + E + "(?!-)"), Regex("режим ip" + E + "(?!-)"),
        Regex("ip settings"), Regex("ip assignment"), Regex(B + "ip mode"),
        Regex("статический ip"), Regex("static ip"), Regex("ручная настройка ip"),
        Regex("длина префикса"), Regex("network prefix length"), Regex("prefix length"),
        Regex("primary dns"), Regex("secondary dns"), Regex("основной dns"), Regex("альтернативный dns"),
    )
    private val DNS_WORD = Regex(B + "dns" + E + "|днс|" + B + "dns-")

    val SETTINGS_PACKAGES = setOf(
        "com.android.settings", "com.coloros.settings", "com.oplus.settings", "com.samsung.android.settings",
        "com.miui.securitycenter", "com.android.vpndialogs", "com.oplus.wirelesssettings", "com.coloros.wirelesssettings",
        "com.android.settings.intelligence", "com.google.android.settings.intelligence", "com.transsion.settings",
        "com.android.wifi.dialog", "com.google.android.wifi.dialog", "com.android.wifi.resources",
        "com.samsung.android.settings.intelligence", "com.miui.settings",
    )

    fun isSettingsPackage(pkg: String) = pkg in SETTINGS_PACKAGES

    /** Settings search (AOSP: settings.intelligence) — typing «DNS» / «VPN» there is a way around the page checks. */
    fun isSearchPage(pkg: String, className: CharSequence?): Boolean {
        if (!isSettingsPackage(pkg)) return false
        if (pkg.endsWith("settings.intelligence")) return true
        val cls = className?.toString()?.lowercase(Locale.ROOT).orEmpty()
        return cls.contains("search")
    }

    fun mentionsDns(text: String): Boolean = DNS_WORD.containsMatchIn(VpnWordDetector.normalize(text))

    /** An editor in which DNS servers / static IP can be changed (Wi-Fi network edit, advanced options). */
    fun isWifiDnsEditor(pkg: String, className: CharSequence?, pageText: String): Boolean {
        if (!isSettingsPackage(pkg)) return false
        val cls = className?.toString()?.lowercase(Locale.ROOT).orEmpty()
        if (cls.contains("ipsettings") || cls.contains("staticip") || cls.contains("dnssettings")) return true
        val t = VpnWordDetector.normalize(pageText)
        return WIFI_IP_EDITOR.any { it.containsMatchIn(t) }
    }

    /** Private DNS chooser (dialog or page) — not the network list that merely shows the summary row. */
    fun isPrivateDnsPage(pkg: String, className: CharSequence?, pageText: String): Boolean {
        if (!isSettingsPackage(pkg)) return false
        val cls = className?.toString()?.lowercase(Locale.ROOT).orEmpty()
        if (cls.contains("privatedns")) return true
        val t = VpnWordDetector.normalize(pageText)
        if (PRIVATE_DNS_TITLES.none { t.contains(it) }) return false
        return PRIVATE_DNS_EDITOR_MARKERS.any { t.contains(it) }
    }

    /** Settings → VPN (list of VPN profiles, always-on) and the system VPN consent dialog. */
    fun isVpnSettingsPage(pkg: String, className: CharSequence?, pageText: String): Boolean {
        if (pkg == "com.android.vpndialogs") return true
        if (!isSettingsPackage(pkg)) return false
        val cls = className?.toString()?.lowercase(Locale.ROOT).orEmpty()
        if (cls.contains("vpnsettings") || cls.contains(".vpn2.") || cls.endsWith("vpnactivity")) return true
        val t = VpnWordDetector.normalize(pageText)
        return VPN_PAGE_MARKERS.any { t.contains(it) }
    }
}
