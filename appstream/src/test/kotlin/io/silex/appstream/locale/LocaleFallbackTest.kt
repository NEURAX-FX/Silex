package io.silex.appstream.locale

import org.junit.jupiter.api.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

class LocaleFallbackTest {

    @Test
    fun `normalizes POSIX and BCP-47 locale tags consistently`() {
        assertEquals("", LocaleTag.normalize(null))
        assertEquals("", LocaleTag.normalize(""))
        assertEquals("", LocaleTag.normalize("C"))
        assertEquals("", LocaleTag.normalize("POSIX"))
        assertEquals("zh-CN", LocaleTag.normalize("zh_CN.UTF-8"))
        assertEquals("zh-CN", LocaleTag.normalize("zh-cn"))
        assertEquals("zh-Hans-CN", LocaleTag.normalize("zh_Hans_CN"))
        assertEquals("ca-valencia", LocaleTag.normalize("ca@valencia"))
        assertEquals("ca-valencia", LocaleTag.normalize("ca-valencia"))
        assertEquals("sr-Latn", LocaleTag.normalize("sr@latin"))
        assertEquals("sr-Latn-RS", LocaleTag.normalize("sr_RS@latin"))
    }

    @Test
    fun `resolves fallback chain across script, region, variant, and default`() {
        val map = LocalizedMap.fromMap(
            mapOf(
                "" to "Default Name",
                "en-GB" to "Colour",
                "zh-CN" to "简体中文",
                "zh-TW" to "繁體中文",
                "ca" to "Català",
                "de" to "Deutsch",
            )
        )

        assertEquals("简体中文", map.resolve("zh_CN.UTF-8"))
        assertEquals("简体中文", map.resolve("zh-Hans-CN"))
        assertEquals("简体中文", map.resolve("zh-Hans"))
        assertEquals("繁體中文", map.resolve("zh-Hant"))
        assertEquals("Català", map.resolve("ca@valencia"))
        assertEquals("Deutsch", map.resolve("de_AT"))
        assertEquals("Colour", map.resolve("en_GB"))
        assertEquals("Default Name", map.resolve("ja_JP"))
        assertNull(
            map.resolve(
                LocalePreference(
                    preferred = listOf(LocaleTag.parse("ja_JP")),
                    fallbackToDefault = false,
                    fallbackToEnglish = false,
                    fallbackToAny = false,
                )
            )
        )
    }

    @Test
    fun `parses POSIX environment variable precedence LANGUAGE over LC_ALL and LANG`() {
        val pref = LocalePreference.fromEnvironment(
            mapOf(
                "LANGUAGE" to "zh_CN:de_DE:en_GB",
                "LANG" to "fr_FR.UTF-8",
            )
        )
        assertEquals(listOf("zh-CN", "de-DE", "en-GB", "fr-FR"), pref.preferred.map { it.canonical })
    }

    @Test
    fun `LocaleFilter accepts preferred chain and default while rejecting unrelated locales`() {
        val filter = LocaleFilter.forPreference(LocalePreference.of("zh-CN"))
        assertTrue(filter.accept(""))
        assertTrue(filter.accept("zh-CN"))
        assertTrue(filter.accept("zh-Hans"))
        assertTrue(filter.accept("zh"))
        assertTrue(filter.accept("en"))
        assertFalse(filter.accept("ru"))
        assertFalse(filter.accept("ja"))
    }
}
