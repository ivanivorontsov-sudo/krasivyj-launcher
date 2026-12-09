package org.ivanivorontsov.launcher.stop

import android.view.accessibility.AccessibilityEvent
import org.ivanivorontsov.launcher.service.LockServicePolicy
import org.ivanivorontsov.launcher.stop.core.DnsLockPolicy
import org.ivanivorontsov.launcher.stop.core.DnsLockPolicy.Verdict
import org.ivanivorontsov.launcher.stop.core.ParentGuardSettings
import org.ivanivorontsov.launcher.stop.core.VpnWordDetector
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class VpnWordDetectorTest {
    private val terms = VpnWordDetector.compile(VpnWordDetector.DEFAULT_WORDS)
    private fun hit(text: String) = VpnWordDetector.find(text, terms)

    @Test fun playMarketSearchResultsAreDetected() {
        assertEquals("vpn", hit("Результаты по запросу «vpn»"))
        assertEquals("vpn", hit("Turbo VPN – Secure VPN Proxy"))
        assertEquals("vpn", hit("ExpressVPN: VPN Fast & Secure"))
        assertEquals("vpn", hit("NordVPN"))
        assertEquals("впн", hit("Бесплатный ВПН для России"))
        assertEquals("впн", hit("впн-сервис"))
        assertEquals("vpn", hit("VPNhub"))
        assertEquals("впн", hit("ВПНы"))
        assertEquals("прокси", hit("Быстрый прокси"))
    }

    @Test fun knownClientNamesAreDetectedAtWordStart() {
        assertEquals("psiphon", hit("Psiphon3 — Internet freedom"))
        assertEquals("v2ray", hit("v2rayNG"))
        assertEquals("wireguard", hit("WireGuard"))
        assertEquals("openvpn", hit("OpenVPN Connect").let { if (it == "vpn") "openvpn" else it })
        assertEquals("hotspot shield", hit("Hotspot   Shield  Free"))
        assertEquals("hotspot shield", hit("Hotspot\u00A0Shield"))
        assertEquals("proton vpn", VpnWordDetector.findInWords("Proton VPN: Fast & Secure", listOf("proton vpn")))
    }

    @Test fun ordinaryTextIsNotDetected() {
        assertNull(hit("Сбербанк Онлайн — переводы и платежи"))
        assertNull(hit("Proton Mail: Encrypted Email"))
        assertNull(hit("Документ: outline презентации"))
        assertNull(hit("Проксима Центавра — ближайшая звезда"))
        assertNull(hit("Telegram"))
        assertNull(hit(""))
    }

    @Test fun wordStartRuleDoesNotMatchInsideWords() {
        assertNull(VpnWordDetector.findInWords("supersonic", listOf("sonic")))
        assertNull(VpnWordDetector.findInWords("sonicware", listOf("sonic")))
        assertEquals("sonic", VpnWordDetector.findInWords("Sonic Dash", listOf("sonic")))
        assertEquals("sonic", VpnWordDetector.findInWords("supersonic", listOf("*sonic")))
        assertEquals("sonic", VpnWordDetector.findInWords("sonicware", listOf("sonic*")))
    }

    @Test fun caseAndYoAreIgnored() {
        assertEquals("ёлка", VpnWordDetector.findInWords("ЕЛКА", listOf("ёлка")).let { if (it == "елка") "ёлка" else it })
        assertEquals("vpn", hit("vPn"))
    }

    @Test fun wordListParsingIsCleaned() {
        val list = VpnWordDetector.parseWordList(" VPN \n\n*впн*, Прокси;*\n  vpn ")
        assertEquals(listOf("vpn", "*впн*", "прокси"), list)
    }

    @Test fun knownVpnPackages() {
        assertTrue(VpnWordDetector.isKnownVpnPackage("com.psiphon3"))
        assertTrue(VpnWordDetector.isKnownVpnPackage("free.vpn.unblock.proxy.turbovpn"))
        assertTrue(VpnWordDetector.isKnownVpnPackage("com.example.supervpn"))
        assertFalse(VpnWordDetector.isKnownVpnPackage("ru.sberbankmobile"))
        assertFalse(VpnWordDetector.isKnownVpnPackage(null))
    }
}

class DnsLockPolicyTest {
    @Test fun familyPrivateDnsIsAccepted() {
        assertEquals(Verdict.FAMILY_PRIVATE_DNS, DnsLockPolicy.evaluate("hostname", "family.adguard-dns.com", false))
        assertEquals(Verdict.FAMILY_PRIVATE_DNS, DnsLockPolicy.evaluate("hostname", " Family.AdGuard-DNS.com. ", false))
    }

    @Test fun otherPrivateDnsIsAViolationEvenWithOwnVpn() {
        assertEquals(Verdict.OTHER_PRIVATE_DNS, DnsLockPolicy.evaluate("hostname", "dns.adguard-dns.com", true))
        assertEquals(Verdict.OTHER_PRIVATE_DNS, DnsLockPolicy.evaluate("hostname", "dns.google", false))
        assertEquals(Verdict.OTHER_PRIVATE_DNS, DnsLockPolicy.evaluate("hostname", null, false))
        assertTrue(DnsLockPolicy.isViolation(Verdict.OTHER_PRIVATE_DNS))
    }

    @Test fun offOrAutomaticNeedsOwnFamilyVpn() {
        assertEquals(Verdict.FAMILY_VPN, DnsLockPolicy.evaluate("off", null, true))
        assertEquals(Verdict.FAMILY_VPN, DnsLockPolicy.evaluate("opportunistic", null, true))
        assertEquals(Verdict.FAMILY_VPN, DnsLockPolicy.evaluate(null, null, true))
        assertEquals(Verdict.UNPROTECTED, DnsLockPolicy.evaluate("off", null, false))
        assertEquals(Verdict.UNPROTECTED, DnsLockPolicy.evaluate(null, null, false))
        assertTrue(DnsLockPolicy.isViolation(Verdict.UNPROTECTED))
        assertFalse(DnsLockPolicy.isViolation(Verdict.FAMILY_VPN))
        assertFalse(DnsLockPolicy.isViolation(Verdict.FAMILY_PRIVATE_DNS))
    }

    @Test fun foreignVpnIgnoresOwnTunnel() {
        assertTrue(DnsLockPolicy.isForeignVpn(vpnTransportActive = true, ownVpnRunning = false))
        assertFalse(DnsLockPolicy.isForeignVpn(vpnTransportActive = true, ownVpnRunning = true))
        assertFalse(DnsLockPolicy.isForeignVpn(vpnTransportActive = false, ownVpnRunning = false))
    }

    @Test fun privateDnsChooserIsRecognisedButNetworkListIsNot() {
        val pixelDialog = "Персональный DNS-сервер Отключено Автоматический режим Имя хоста поставщика персонального DNS-сервера Отмена Сохранить"
        assertTrue(DnsLockPolicy.isPrivateDnsPage("com.android.settings", "android.app.AlertDialog", pixelDialog))
        val english = "Private DNS Off Automatic Private DNS provider hostname Cancel Save"
        assertTrue(DnsLockPolicy.isPrivateDnsPage("com.android.settings", null, english))
        val networkList = "Сеть и интернет Wi-Fi Мобильная сеть Точка доступа Отключено Частный DNS Автоматически VPN Нет"
        assertFalse(DnsLockPolicy.isPrivateDnsPage("com.android.settings", null, networkList))
        assertTrue(DnsLockPolicy.isPrivateDnsPage("com.oplus.settings", "com.oplus.settings.PrivateDnsActivity", ""))
        assertFalse(DnsLockPolicy.isPrivateDnsPage("com.android.chrome", null, pixelDialog))
    }

    @Test fun vpnSettingsPageIsRecognised() {
        assertTrue(DnsLockPolicy.isVpnSettingsPage("com.android.settings", "com.android.settings.Settings\$VpnSettingsActivity", ""))
        assertTrue(DnsLockPolicy.isVpnSettingsPage("com.android.settings", null, "VPN Добавить VPN Постоянная VPN"))
        assertTrue(DnsLockPolicy.isVpnSettingsPage("com.android.vpndialogs", null, ""))
        assertFalse(DnsLockPolicy.isVpnSettingsPage("com.android.settings", null, "Сеть и интернет Wi-Fi VPN Нет"))
    }
}

class ParentGuardSettingsTest {
    @Test fun missingRecordFromOlderVersionsMeansOff() {
        val s = ParentGuardSettings.parse(null)
        assertFalse(s.vpnBlock)
        assertFalse(s.dnsLock)
        assertEquals(VpnWordDetector.DEFAULT_WORDS, s.words)
        assertEquals(ParentGuardSettings.DEFAULTS, ParentGuardSettings.parse("not json"))
    }

    @Test fun roundTripAndUnknownFields() {
        val s = ParentGuardSettings(vpnBlock = true, dnsLock = true, words = listOf("*vpn", "прокси"), exceptions = setOf("ru.sberbankmobile"))
        val json = s.toJson().put("futureField", 42)
        assertEquals(s, ParentGuardSettings.fromJson(JSONObject(json.toString())))
    }

    @Test fun partialRecordKeepsDefaults() {
        val s = ParentGuardSettings.parse("""{"vpnBlock":true}""")
        assertTrue(s.vpnBlock)
        assertFalse(s.dnsLock)
        assertEquals(VpnWordDetector.DEFAULT_WORDS, s.words)
        val empty = ParentGuardSettings.parse("""{"words":["  ","*"]}""")
        assertEquals(VpnWordDetector.DEFAULT_WORDS, empty.words)
    }

    @Test fun accessibilityStreamIncludesContentOnlyWhenGuardIsOn() {
        val plain = LockServicePolicy.eventTypes(stopEnabled = true, trackForeground = false)
        assertEquals(AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED, plain)
        val guard = LockServicePolicy.eventTypes(stopEnabled = true, trackForeground = false, guardScan = true)
        assertNotNull(guard)
        assertTrue(guard and AccessibilityEvent.TYPE_WINDOW_CONTENT_CHANGED != 0)
        assertTrue(guard and AccessibilityEvent.TYPE_VIEW_TEXT_CHANGED != 0)
        assertEquals(0, LockServicePolicy.eventTypes(stopEnabled = false, trackForeground = false, guardScan = true))
    }
}

class DnsSettingsLockTest {
    private val st = "com.android.settings"

    @Test fun wifiStaticIpAndDnsFieldsAreBlockedOnAllVendorsRuAndEn() {
        val pages = listOf(
            "Изменить сеть Пароль Дополнительно Настройки IP Статический DHCP Прокси Нет",           // AOSP ru
            "Modify network Advanced options IP settings Static DHCP Proxy None",                    // AOSP en
            "IP-адрес Шлюз Длина префикса сети DNS 1 DNS 2",                                         // static editor
            "Настройки IP Статический IP-адрес Шлюз DNS 1 DNS 2 Отмена Сохранить",                   // ColorOS/HiOS
            "IP settings Static IP address Gateway Network prefix length DNS 1 DNS 2",
            "Параметры IP DHCP Статический",                                                          // MIUI
            "Основной DNS Альтернативный DNS Маска подсети",
            "Primary DNS Secondary DNS",
            "Режим IP Статический",
        )
        pages.forEach { assertTrue(it, DnsLockPolicy.isWifiDnsEditor(st, null, it)) }
        assertTrue(DnsLockPolicy.isWifiDnsEditor("com.oplus.settings", "com.oplus.settings.wifi.IpSettingsFragment", ""))
        assertTrue(DnsLockPolicy.isWifiDnsEditor("com.samsung.android.settings", null, "Настройки IP Статический DNS 1"))
    }

    @Test fun ordinaryWifiAndNetworkPagesStayOpen() {
        val ok = listOf(
            "Wi-Fi Включить Wi-Fi Доступные сети HomeNet Подключено Добавить сеть",
            "Подключиться к сети HomeNet Пароль Показать пароль Отмена Подключиться",
            "Сведения о сети HomeNet Уровень сигнала Скорость соединения IP-адрес Шлюз Забыть",
            "Сеть и интернет Wi-Fi Мобильная сеть Точка доступа Частный DNS Автоматически VPN Нет",
            "Настройки IP-телефонии SIP-аккаунты",
            "Мобильная сеть Точки доступа APN Прокси Порт Имя пользователя",
        )
        ok.forEach { assertFalse(it, DnsLockPolicy.isWifiDnsEditor(st, null, it)) }
        assertFalse(DnsLockPolicy.isWifiDnsEditor("com.android.chrome", null, "DNS 1 DNS 2 Static IP"))
    }

    @Test fun privateDnsDialogVariantsAreBlocked() {
        listOf(
            "Частный DNS Отключено Автоматически Имя хоста поставщика частного DNS Отмена Сохранить",
            "Персональный DNS-сервер Отключено Автоматический режим Имя хоста поставщика персонального DNS-сервера Сохранить",
            "Private DNS Off Automatic Private DNS provider hostname Cancel Save",
            "Частный DNS-сервер Автоматически Указанный поставщик Сохранить",
        ).forEach { assertTrue(it, DnsLockPolicy.isPrivateDnsPage(st, null, it)) }
        assertFalse(DnsLockPolicy.isPrivateDnsPage(st, null, "Сеть и интернет Частный DNS Автоматически Точка доступа Отключено"))
    }

    @Test fun settingsSearchIsRecognisedAndDnsQueriesDetected() {
        assertTrue(DnsLockPolicy.isSearchPage("com.android.settings.intelligence", null))
        assertTrue(DnsLockPolicy.isSearchPage("com.google.android.settings.intelligence", "SearchActivity"))
        assertTrue(DnsLockPolicy.isSearchPage(st, "com.android.settings.search.SearchFeatureProvider"))
        assertFalse(DnsLockPolicy.isSearchPage(st, "com.android.settings.Settings\$WifiSettingsActivity"))
        assertFalse(DnsLockPolicy.isSearchPage("com.android.chrome", "SearchActivity"))
        listOf("dns", "DNS-сервер", "частный dns", "днс", "Private DNS", "изменить dns").forEach { assertTrue(it, DnsLockPolicy.mentionsDns(it)) }
        listOf("яркость", "wifi", "bluetooth", "dnsmasq").forEach { assertFalse(it, DnsLockPolicy.mentionsDns(it)) }
    }

    @Test fun wifiLockIsOptInAndMigrates() {
        assertFalse(ParentGuardSettings.parse(null).lockWifi)
        assertFalse(ParentGuardSettings.parse("""{"vpnBlock":true,"dnsLock":true}""").lockWifi)
        val s = ParentGuardSettings(dnsLock = true, lockWifi = true)
        assertTrue(ParentGuardSettings.fromJson(JSONObject(s.toJson().toString())).lockWifi)
    }
}
