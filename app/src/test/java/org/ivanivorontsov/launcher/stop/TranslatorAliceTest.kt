package org.ivanivorontsov.launcher.stop

import org.ivanivorontsov.launcher.stop.core.TranslatorAlice
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class TranslatorAliceTest {
    @Test fun translatorPackageOnly() {
        assertTrue(TranslatorAlice.isTranslator("ru.yandex.translate"))
        assertTrue(TranslatorAlice.isTranslator("ru.yandex.translate.beta"))
        assertFalse(TranslatorAlice.isTranslator("com.yandex.browser"))
        assertFalse(TranslatorAlice.isTranslator("ru.yandex.searchplugin"))
    }

    @Test fun aliceScreenByClassOrTitle() {
        assertTrue(TranslatorAlice.isAliceScreen("ru.yandex.translate", "ru.yandex.translate.alice.AliceActivity", null))
        assertTrue(TranslatorAlice.isAliceScreen("ru.yandex.translate", "ru.yandex.translate.ui.MainActivity", "Алиса AI"))
        assertTrue(TranslatorAlice.isAliceScreen("ru.yandex.translate", null, "Чат с Алисой"))
        assertFalse(TranslatorAlice.isAliceScreen("ru.yandex.translate", "ru.yandex.translate.ui.MainActivity", "Алиса переводится как Alice"))
        assertFalse(TranslatorAlice.isAliceScreen("com.android.settings", "alice", "Алиса AI"))
    }
}
