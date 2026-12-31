package com.v2ray.ang.ui.settings

import com.v2ray.ang.AppConfig
import com.v2ray.ang.ui.mobile.settings.ADAPTE_SETTINGS_COVERED_KEYS
import java.io.File
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class SettingsKeyParityTest {

    private fun appMainDir(): File {
        val cwd = File(System.getProperty("user.dir") ?: ".")
        val candidates = listOf(
            File(cwd, "src/main"),
            File(cwd, "app/src/main"),
            File(cwd, "V2rayNG/app/src/main"),
        )
        return candidates.firstOrNull { it.isDirectory }
            ?: error("Cannot locate app/src/main from ${cwd.absolutePath}")
    }

    @Test
    fun everyLegacySettingsKeyIsCoveredByNewSettings() {
        val legacyFile = File(appMainDir(), "java/com/v2ray/ang/ui/mobile/SettingsActivity.kt")
        assertTrue(legacyFile.isFile, "Expected SettingsActivity.kt at ${legacyFile.absolutePath}")

        val source = legacyFile.readText(Charsets.UTF_8)
        val constantNames = Regex("""AppConfig\.(PREF_[A-Z0-9_]+)""")
            .findAll(source)
            .map { it.groupValues[1] }
            .toSet()

        assertTrue(
            constantNames.size >= 40,
            "Expected at least 40 preference keys in SettingsActivity.kt, found ${constantNames.size}",
        )

        val legacyKeys = constantNames.associateWith { name ->
            AppConfig::class.java.getField(name).get(null) as String
        }

        val missing = legacyKeys.filterValues { it !in ADAPTE_SETTINGS_COVERED_KEYS }
        assertTrue(
            missing.isEmpty(),
            "SettingsActivity.kt references keys missing from the new settings screens: $missing",
        )
    }

    @Test
    fun settingsTranslationsMatchPlayerLocalesAndBaseKeys() {
        val resDir = File(appMainDir(), "res")
        val playerLocaleDirs = resDir.listFiles { file ->
            file.isDirectory && File(file, "adapte_player.xml").isFile
        }?.sortedBy { it.name }.orEmpty()

        assertTrue(playerLocaleDirs.isNotEmpty(), "Expected adapte_player.xml locale directories")

        fun extractNames(file: File): Set<String> {
            val content = file.readText(Charsets.UTF_8)
            return Regex("""<(?:string|string-array)\s+name="([^"]+)"""")
                .findAll(content)
                .map { it.groupValues[1] }
                .toSet()
        }

        for (
            name in listOf(
                "adapte_settings.xml",
                "adapte_screens.xml",
                "adapte_nav.xml",
                "adapte_servers.xml",
                "adapte_internal_screens.xml",
            )
        ) {
            val baseFile = File(resDir, "values/$name")
            assertTrue(baseFile.isFile, "Missing base values/$name")
            val baseKeys = extractNames(baseFile)
            assertTrue(baseKeys.isNotEmpty(), "Base $name must not be empty")

            for (dir in playerLocaleDirs) {
                val file = File(dir, name)
                assertTrue(file.isFile, "Missing ${dir.name}/$name")
                assertEquals(baseKeys, extractNames(file), "Key mismatch in ${dir.name}/$name")
            }
        }
    }
}
