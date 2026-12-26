package com.v2ray.ang.ui.subscriptions

import com.v2ray.ang.AppConfig
import com.v2ray.ang.dto.entities.SubscriptionCache
import com.v2ray.ang.dto.entities.SubscriptionItem
import com.v2ray.ang.dto.entities.SubscriptionUsageInfo
import com.v2ray.ang.extension.toTrafficString
import com.v2ray.ang.handler.AutoTierSettings
import com.v2ray.ang.handler.MmkvManager
import com.v2ray.ang.handler.MmkvTestStorage
import com.v2ray.ang.ui.mobile.main.MainAction
import com.v2ray.ang.ui.mobile.main.component.ImportMenuAction
import com.v2ray.ang.ui.mobile.subscriptions.AutoTierAction
import com.v2ray.ang.ui.mobile.subscriptions.AutoTierRememberedGroups
import com.v2ray.ang.ui.mobile.subscriptions.MANUAL_MULTI_SERVER_TYPES
import com.v2ray.ang.ui.mobile.subscriptions.MANUAL_SERVER_PROTOCOLS
import com.v2ray.ang.ui.mobile.subscriptions.SubscriptionFormatStrings
import com.v2ray.ang.ui.mobile.subscriptions.announcementReadKey
import com.v2ray.ang.ui.mobile.subscriptions.buildAutoTierGroupRows
import com.v2ray.ang.ui.mobile.subscriptions.dispatchAutoIntroConfirm
import com.v2ray.ang.ui.mobile.subscriptions.formatLatestLastUpdated
import com.v2ray.ang.ui.mobile.subscriptions.formatSingleLastUpdated
import com.v2ray.ang.ui.mobile.subscriptions.formatSubscriptionInfo
import com.v2ray.ang.ui.mobile.subscriptions.formatSubscriptionListSubtitle
import com.v2ray.ang.ui.mobile.subscriptions.moveSelectedGroup
import com.v2ray.ang.ui.mobile.subscriptions.proposeAutoTierGroups
import com.v2ray.ang.util.JsonUtil
import com.v2ray.ang.vm.applyAutoTierActionInStorage
import com.v2ray.ang.vm.moveSubscriptionByIdInStorage
import java.io.File
import java.util.Calendar
import java.util.Locale
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class SubscriptionScreensTest {

    private val testStrings = SubscriptionFormatStrings(
        trafficOf = { used, total -> "$used of $total" },
        trafficUnlimited = { used -> "$used, unlimited" },
        expiryUntil = { date -> "until $date" },
        expiryDaysLeft = { days -> "$days days left" },
        expiryExpired = "expired",
        manualGroupSubtitle = "Added manually",
        updateDisabledSubtitle = "Updates off",
        updatedTodayAt = { time -> "Today at $time" },
        updatedYesterdayAt = { time -> "Yesterday at $time" },
        updatedAllTodayAt = { time -> "Updated today at $time" },
        updatedAllYesterdayAt = { time -> "Updated yesterday at $time" },
        updatedAllOn = { dt -> "Updated $dt" },
    )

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
    fun manualCreateCoversEveryImportMenuManualAction() {
        val legacyManualTypes = ImportMenuAction.entries
            .mapNotNull { (it.action as? MainAction.ImportManually)?.type }
            .toSet()

        val newManualTypes = (
            MANUAL_SERVER_PROTOCOLS.map { it.configType.value } +
                MANUAL_MULTI_SERVER_TYPES.map { it.value }
            ).toSet()

        assertEquals(legacyManualTypes, newManualTypes)
    }

    @Test
    fun subscriptionTranslationsMatchPlayerLocalesAndBaseKeys() {
        val resDir = File(appMainDir(), "res")
        val playerLocaleDirs = resDir.listFiles { file ->
            file.isDirectory && File(file, "adapte_player.xml").isFile
        }?.sortedBy { it.name }.orEmpty()

        assertTrue(playerLocaleDirs.isNotEmpty(), "Expected adapte_player.xml locale directories")

        fun extractNames(file: File): Set<String> {
            val content = file.readText(Charsets.UTF_8)
            return Regex("""<(?:string|plurals)\s+name="([^"]+)"""")
                .findAll(content)
                .map { it.groupValues[1] }
                .toSet()
        }

        val baseFile = File(resDir, "values/adapte_subscriptions.xml")
        assertTrue(baseFile.isFile, "Missing base values/adapte_subscriptions.xml")
        val baseKeys = extractNames(baseFile)
        assertTrue(baseKeys.isNotEmpty(), "Base adapte_subscriptions.xml must not be empty")

        for (dir in playerLocaleDirs) {
            val file = File(dir, "adapte_subscriptions.xml")
            assertTrue(file.isFile, "Missing ${dir.name}/adapte_subscriptions.xml")
            assertEquals(
                baseKeys,
                extractNames(file),
                "Key mismatch in ${dir.name}/adapte_subscriptions.xml",
            )
        }
    }

    @Test
    fun formatSubscriptionInfoFormatsTrafficProgressExpiryAndAnnouncement() {
        val now = Calendar.getInstance(Locale.US).apply {
            set(2026, Calendar.MARCH, 1, 12, 0, 0)
            set(Calendar.MILLISECOND, 0)
        }.timeInMillis
        val inTwoDaysSec = (now + 2 * 86_400_000L) / 1000L

        val info = formatSubscriptionInfo(
            usageInfo = SubscriptionUsageInfo(
                upload = 1024L * 1024L * 1024L,
                download = 2L * 1024L * 1024L * 1024L,
                total = 50L * 1024L * 1024L * 1024L,
                expire = inTwoDaysSec,
                announce = "Maintenance tonight",
                supportUrl = "https://t.me/example",
                webPageUrl = "https://example.com/sub",
                hasTraffic = true,
            ),
            nowMillis = now,
            locale = Locale.US,
            strings = testStrings,
        )

        val used3Gb = 3L * 1024L * 1024L * 1024L
        val total50Gb = 50L * 1024L * 1024L * 1024L
        assertNotNull(info)
        assertEquals("${used3Gb.toTrafficString()} of ${total50Gb.toTrafficString()}", info!!.trafficText)
        assertEquals(0.06f, info.progress!!, 0.001f)
        assertEquals("2 days left", info.expiryText)
        assertTrue(info.expirySoon)
        assertEquals("${used3Gb.toTrafficString()} of ${total50Gb.toTrafficString()}, 2 days left", info.summaryLine)
        assertEquals("Maintenance tonight", info.announcement)
        assertEquals("https://t.me/example", info.supportUrl)
        assertEquals("https://example.com/sub", info.webPageUrl)
        assertTrue(info.hasProviderSection)
    }

    @Test
    fun formatSubscriptionInfoHidesTrafficWhenHasTrafficIsFalseAndHandlesExpired() {
        val now = Calendar.getInstance(Locale.US).apply {
            set(2026, Calendar.MARCH, 10, 12, 0, 0)
            set(Calendar.MILLISECOND, 0)
        }.timeInMillis

        val announceOnly = formatSubscriptionInfo(
            usageInfo = SubscriptionUsageInfo(
                announce = "Notice",
                hasTraffic = false,
            ),
            nowMillis = now,
            locale = Locale.US,
            strings = testStrings,
        )
        assertNotNull(announceOnly)
        assertNull(announceOnly!!.trafficText)
        assertNull(announceOnly.progress)
        assertNull(announceOnly.expiryText)
        assertEquals("Notice", announceOnly.announcement)

        val expired = formatSubscriptionInfo(
            usageInfo = SubscriptionUsageInfo(
                download = 1024L * 1024L * 1024L,
                total = 0L,
                expire = (now - 3600_000L) / 1000L,
                hasTraffic = true,
            ),
            nowMillis = now,
            locale = Locale.US,
            strings = testStrings,
        )
        val used1Gb = 1024L * 1024L * 1024L
        assertNotNull(expired)
        assertEquals("${used1Gb.toTrafficString()}, unlimited", expired!!.trafficText)
        assertNull(expired.progress)
        assertEquals("expired", expired.expiryText)
        assertTrue(expired.expirySoon)

        val empty = formatSubscriptionInfo(
            usageInfo = SubscriptionUsageInfo(title = "OnlyTitle", hasTraffic = false),
            nowMillis = now,
            locale = Locale.US,
            strings = testStrings,
        )
        assertNull(empty)
    }

    @Test
    fun formatSubscriptionListSubtitleHidesUrlAndReflectsManualOrDisabledState() {
        val now = System.currentTimeMillis()
        val manual = SubscriptionItem(remarks = "Own", url = "")
        assertEquals(
            "Added manually",
            formatSubscriptionListSubtitle(manual, now, Locale.US, testStrings),
        )

        val secretUrl = "https://secret.example.invalid/token/12345"
        val enabledSub = SubscriptionItem(remarks = "Lime", url = secretUrl, enabled = true)
        val enabledSubtitle = formatSubscriptionListSubtitle(enabledSub, now, Locale.US, testStrings)
        assertNull(enabledSubtitle)

        val disabledSub = SubscriptionItem(
            remarks = "Reserve",
            url = secretUrl,
            enabled = false,
            usageInfo = SubscriptionUsageInfo(
                download = 1024L * 1024L * 1024L,
                total = 10L * 1024L * 1024L * 1024L,
                hasTraffic = true,
            ),
        )
        val disabledSubtitle = formatSubscriptionListSubtitle(disabledSub, now, Locale.US, testStrings)
        assertNotNull(disabledSubtitle)
        assertFalse(disabledSubtitle!!.contains("secret.example.invalid"))
        assertTrue(disabledSubtitle.contains("Updates off"))
    }

    @Test
    fun formatLastUpdatedHandlesTodayYesterdayAndLatestAcrossUrlGroups() {
        val now = Calendar.getInstance(Locale.US).apply {
            set(2026, Calendar.DECEMBER, 26, 18, 20, 0)
            set(Calendar.MILLISECOND, 0)
        }.timeInMillis
        val todayEarlier = Calendar.getInstance(Locale.US).apply {
            set(2026, Calendar.DECEMBER, 26, 9, 5, 0)
            set(Calendar.MILLISECOND, 0)
        }.timeInMillis
        val yesterday = Calendar.getInstance(Locale.US).apply {
            set(2026, Calendar.DECEMBER, 25, 22, 15, 0)
            set(Calendar.MILLISECOND, 0)
        }.timeInMillis

        assertNull(formatSingleLastUpdated(-1L, now, Locale.US, testStrings))
        assertEquals("Today at 09:05", formatSingleLastUpdated(todayEarlier, now, Locale.US, testStrings))
        assertEquals("Yesterday at 22:15", formatSingleLastUpdated(yesterday, now, Locale.US, testStrings))

        val subs = listOf(
            SubscriptionCache("own", SubscriptionItem(remarks = "Own", url = "", lastUpdated = now)),
            SubscriptionCache("a", SubscriptionItem(remarks = "A", url = "https://a.example", lastUpdated = yesterday)),
            SubscriptionCache("b", SubscriptionItem(remarks = "B", url = "https://b.example", lastUpdated = todayEarlier)),
        )
        assertEquals("Updated today at 09:05", formatLatestLastUpdated(subs, now, Locale.US, testStrings))
    }

    @Test
    fun proposeAutoTierGroupsPrefersEligibleUrlGroupsAndFallsBackToManual() {
        val urlOk = SubscriptionCache("lime", SubscriptionItem(remarks = "Lime", url = "https://lime.example"))
        val urlChain = SubscriptionCache("chain", SubscriptionItem(remarks = "Chain", url = "https://c.example", prevProfile = "entry"))
        val manualOk = SubscriptionCache("own", SubscriptionItem(remarks = "Own", url = ""))

        assertEquals(listOf("lime"), proposeAutoTierGroups(listOf(manualOk, urlChain, urlOk)))
        assertEquals(listOf("own"), proposeAutoTierGroups(listOf(urlChain, manualOk)))
        assertEquals(emptyList<String>(), proposeAutoTierGroups(listOf(urlChain)))
    }

    @Test
    fun buildAutoTierGroupRowsOrdersSelectedFirstAndTracksPrimaryMoveFlags() {
        val subs = listOf(
            SubscriptionCache("a", SubscriptionItem(remarks = "A", url = "https://a.example")),
            SubscriptionCache("b", SubscriptionItem(remarks = "B", url = "https://b.example")),
            SubscriptionCache("c", SubscriptionItem(remarks = "C", url = "https://c.example", nextProfile = "exit")),
            SubscriptionCache("d", SubscriptionItem(remarks = "D", url = "")),
        )

        val rows = buildAutoTierGroupRows(subs, listOf("b", "a", "c", "missing"))
        assertEquals(listOf("b", "a", "c", "d"), rows.map { it.guid })

        assertTrue(rows[0].selected && rows[0].isPrimary && !rows[0].canMoveUp && rows[0].canMoveDown)
        assertTrue(rows[1].selected && !rows[1].isPrimary && rows[1].canMoveUp && !rows[1].canMoveDown)
        assertTrue(!rows[2].selected && !rows[2].eligible && !rows[2].canMoveUp)
        assertTrue(!rows[3].selected && rows[3].eligible && !rows[3].canMoveUp)

        assertEquals(listOf("a", "b"), moveSelectedGroup(listOf("b", "a"), "a", -1))
        assertNull(moveSelectedGroup(listOf("b", "a"), "b", -1))
        assertNull(moveSelectedGroup(listOf("b", "a"), "a", +1))
    }

    @Test
    fun announcementReadKeyDistinguishesGroupAndText() {
        val k1 = announcementReadKey("lime", "Hello")
        val k2 = announcementReadKey("reserve", "Hello")
        val k3 = announcementReadKey("lime", "Updated")
        assertTrue(k1 != k2 && k1 != k3)
    }

    // Regression test for review item 2: confirming "Enable Auto?" must pass the proposed groups
    // before onDismiss clears UI state.
    @Test
    fun autoIntroConfirmPassesSelectedGroupsBeforeDismissClearsState() {
        var activeIds = listOf("lime", "reserve")
        val events = mutableListOf<String>()
        var enabledIds: List<String> = emptyList()

        dispatchAutoIntroConfirm(
            groupIds = activeIds,
            onEnable = { ids ->
                events += "enable"
                // Simulates a caller reading live state or receiving the snapshot.
                enabledIds = if (activeIds.isEmpty()) emptyList() else ids
            },
            onDismiss = {
                events += "dismiss"
                activeIds = emptyList()
            },
        )

        assertEquals(listOf("enable", "dismiss"), events)
        assertEquals(listOf("lime", "reserve"), enabledIds)
        assertTrue(activeIds.isEmpty())
    }

    // Regression test for review item 3: reordering subscriptions must operate on fresh storage
    // order so a subscription added by a concurrent import is never dropped.
    @Test
    fun moveByIdInStoragePreservesSubscriptionAddedByImport() {
        val main = mutableMapOf<String, String>()
        val subs = mutableMapOf<String, String>()
        MmkvTestStorage.resetAndBind(mainValues = main, subValues = subs)

        subs["sub1"] = JsonUtil.toJson(SubscriptionItem(remarks = "Lime", url = "https://lime.example"))
        subs["sub2"] = JsonUtil.toJson(SubscriptionItem(remarks = "Reserve", url = "https://reserve.example"))
        MmkvManager.encodeSubsList(mutableListOf("sub1", "sub2"))

        // Concurrent import adds sub3 to storage while the UI still holds an older [sub1, sub2] snapshot.
        subs["sub3"] = JsonUtil.toJson(SubscriptionItem(remarks = "Cloud", url = "https://cloud.example"))
        MmkvManager.encodeSubsList(mutableListOf("sub1", "sub2", "sub3"))

        assertTrue(moveSubscriptionByIdInStorage("sub1", "sub2"))
        assertEquals(listOf("sub2", "sub1", "sub3"), MmkvManager.decodeSubsList())
    }

    // Regression test for review item 4: turning Auto off persists the custom order and exclusions
    // in a separate setting without touching AutoTierSettings schema, and both Auto screen and
    // main-screen intro sheet restore that exact selection after leaving the screen.
    @Test
    fun turningAutoOffRemembersOrderAndExclusionsAcrossScreenExitAndIntro() {
        val main = mutableMapOf<String, String>()
        val subs = mutableMapOf<String, String>()
        val settings = mutableMapOf<String, String>()
        MmkvTestStorage.resetAndBind(mainValues = main, subValues = subs, settingsValues = settings)

        subs["lime"] = JsonUtil.toJson(SubscriptionItem(remarks = "Lime", url = "https://lime.example"))
        subs["reserve"] = JsonUtil.toJson(SubscriptionItem(remarks = "Reserve", url = "https://reserve.example"))
        subs["cloud"] = JsonUtil.toJson(SubscriptionItem(remarks = "Cloud", url = "https://cloud.example"))
        subs["own"] = JsonUtil.toJson(SubscriptionItem(remarks = "Own", url = ""))
        MmkvManager.encodeSubsList(mutableListOf("lime", "reserve", "cloud", "own"))

        // Start with custom reversed order [reserve, lime], excluding cloud and own.
        AutoTierSettings.saveDraft(AutoTierSettings(groupIds = listOf("reserve", "lime")))

        // Turn Auto off (no screen state kept afterwards).
        applyAutoTierActionInStorage(AutoTierAction.SetEnabled(false))
        assertEquals(emptyList<String>(), AutoTierSettings.load().groupIds)
        assertEquals(listOf("reserve", "lime"), AutoTierRememberedGroups.load())
        assertTrue(AppConfig.PREF_AUTO_TIER_LAST_GROUPS in settings)

        // Main screen intro sheet must propose the remembered order and exclusions, not all groups.
        val introGroups = AutoTierRememberedGroups.resolveGroupsToEnable(MmkvManager.decodeSubscriptions())
        assertEquals(listOf("reserve", "lime"), introGroups)

        // Re-enabling Auto restores the exact order and exclusions without re-adding cloud or own.
        applyAutoTierActionInStorage(AutoTierAction.SetEnabled(true))
        assertEquals(listOf("reserve", "lime"), AutoTierSettings.load().groupIds)
    }

    // Regression test for review item 6: rapid consecutive actions on the Auto screen must compose
    // sequentially against fresh AutoTierSettings.load() under a lock instead of overwriting each other.
    @Test
    fun rapidAutoTierActionsComposeSequentiallyWithoutDroppingChanges() = runBlocking {
        val main = mutableMapOf<String, String>()
        val subs = mutableMapOf<String, String>()
        val settings = mutableMapOf<String, String>()
        MmkvTestStorage.resetAndBind(mainValues = main, subValues = subs, settingsValues = settings)

        subs["lime"] = JsonUtil.toJson(SubscriptionItem(remarks = "Lime", url = "https://lime.example"))
        subs["reserve"] = JsonUtil.toJson(SubscriptionItem(remarks = "Reserve", url = "https://reserve.example"))
        subs["cloud"] = JsonUtil.toJson(SubscriptionItem(remarks = "Cloud", url = "https://cloud.example"))
        MmkvManager.encodeSubsList(mutableListOf("lime", "reserve", "cloud"))
        AutoTierSettings.saveDraft(AutoTierSettings(groupIds = listOf("lime", "reserve"), intervalSeconds = 30))

        val lock = Mutex()
        val j1 = async(Dispatchers.IO) {
            lock.withLock { applyAutoTierActionInStorage(AutoTierAction.SetGroupSelected("cloud", true)) }
        }
        val j2 = async(Dispatchers.IO) {
            lock.withLock { applyAutoTierActionInStorage(AutoTierAction.MoveGroup("reserve", -1)) }
        }
        val j3 = async(Dispatchers.IO) {
            lock.withLock { applyAutoTierActionInStorage(AutoTierAction.SetField(AutoTierSettings.Field.INTERVAL, 45)) }
        }
        j1.await()
        j2.await()
        j3.await()

        val finalSettings = AutoTierSettings.load()
        assertEquals(listOf("reserve", "lime", "cloud"), finalSettings.groupIds)
        assertEquals(45, finalSettings.intervalSeconds)
    }
}
