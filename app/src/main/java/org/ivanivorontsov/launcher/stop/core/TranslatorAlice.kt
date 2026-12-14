package org.ivanivorontsov.launcher.stop.core

/**
 * Alice inside Yandex Translator (the chat added in June 2025 and expanded on 11 Dec 2026).
 * Translation itself stays available. Only the assistant chat is closed.
 *
 * Package is [ru.yandex.translate](https://play.google.com/store/apps/details?id=ru.yandex.translate).
 * The chat is usually a screen whose class contains alice/assistant, or whose title is
 * «Алиса AI» / «Чат с Алисой». A translated sentence that merely contains the name is not enough.
 */
object TranslatorAlice {
    private val packages = setOf(
        "ru.yandex.translate",
        "com.yandex.translate",
    )

    private val classMarkers = listOf("alice", "alisa", "yandexgpt", "assistant")

    private val titles = listOf(
        "алиса ai",
        "чат с алисой",
        "алиса в чате",
        "alice ai",
    )

    fun isTranslator(pkg: String?): Boolean {
        if (pkg == null) return false
        if (pkg in packages) return true
        return pkg.startsWith("ru.yandex.translate.") || pkg.startsWith("com.yandex.translate.")
    }

    fun isAliceScreen(pkg: String?, className: CharSequence?, text: String?): Boolean {
        if (!isTranslator(pkg)) return false
        val klass = className?.toString()?.lowercase().orEmpty()
        if (classMarkers.any { klass.contains(it) }) return true
        val body = text?.lowercase()?.replace('ё', 'е').orEmpty()
        if (body.isEmpty()) return false
        return titles.any { body.contains(it) }
    }
}
