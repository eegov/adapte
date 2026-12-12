package com.v2ray.ang.handler

import com.v2ray.ang.dto.entities.SubscriptionItem
import com.v2ray.ang.dto.entities.SubscriptionUsageInfo
import com.v2ray.ang.util.JsonUtil
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.util.Base64

class SubscriptionInfoParserTest {
    private val decode: (String) -> String = { String(Base64.getDecoder().decode(it), Charsets.UTF_8) }

    private fun parse(
        userInfo: String? = null,
        title: String? = null,
        support: String? = null,
        web: String? = null,
        announce: String? = null,
        disposition: String? = null,
        body: String? = null,
    ) = SubscriptionInfoParser.parse(userInfo, title, support, web, decode, announce, disposition, body)

    @Test
    fun noHeadersGivesNull() {
        assertNull(parse())
        assertNull(parse(userInfo = "  ", title = "", support = "ftp://x", web = "javascript:alert(1)"))
    }

    @Test
    fun parsesStandardUserInfo() {
        val info = parse(userInfo = "upload=100; download=200; total=1000; expire=1893456000")!!
        assertEquals(100, info.upload)
        assertEquals(200, info.download)
        assertEquals(300, info.used)
        assertEquals(1000, info.total)
        assertEquals(1893456000, info.expire)
    }

    @Test
    fun toleratesCaseSpacesFloatsAndUnknownKeys() {
        val info = parse(userInfo = "Upload=1.5e3;DOWNLOAD = 10 ;foo=bar;total=-5;expire=")!!
        assertEquals(1500, info.upload)
        assertEquals(10, info.download)
        assertEquals(0, info.total)
        assertEquals(0, info.expire)
    }

    @Test
    fun expireInMillisecondsIsNormalizedToSeconds() {
        assertEquals(1893456000, parse(userInfo = "expire=1893456000000")!!.expire)
    }

    @Test
    fun garbageUserInfoWithoutOtherHeadersGivesNull() {
        assertNull(parse(userInfo = "hello world"))
    }

    @Test
    fun decodesBase64PlainAndPercentEncodedTitles() {
        val b64 = Base64.getEncoder().encodeToString("اشتراک من".toByteArray())
        assertEquals("اشتراک من", parse(title = "base64:$b64")!!.title)
        assertEquals("My Plan", parse(title = "My Plan")!!.title)
        assertEquals("My Plan", parse(title = "My%20Plan")!!.title)
    }

    @Test
    fun onlyHttpHttpsAndTgLinksAreAccepted() {
        assertEquals("https://t.me/support", parse(support = " https://t.me/support ")!!.supportUrl)
        assertEquals("tg://resolve?domain=x", parse(support = "tg://resolve?domain=x")!!.supportUrl)
        assertNull(SubscriptionInfoParser.sanitizeLink("javascript:alert(1)"))
        assertNull(SubscriptionInfoParser.sanitizeLink("intent://x#Intent;end"))
        assertNull(SubscriptionInfoParser.sanitizeLink("file:///etc/passwd"))
        assertNull(SubscriptionInfoParser.sanitizeLink("https://"))
        assertNull(SubscriptionInfoParser.sanitizeLink(null))
    }

    @Test
    fun detectsTelegramLinks() {
        assertTrue(SubscriptionInfoParser.isTelegramLink("https://t.me/abc"))
        assertTrue(SubscriptionInfoParser.isTelegramLink("tg://resolve?domain=abc"))
        assertFalse(SubscriptionInfoParser.isTelegramLink("https://example.com/t.me"))
        assertFalse(SubscriptionInfoParser.isTelegramLink(null))
    }

    @Test
    fun webPageFallsBackToSubscriptionUrl() {
        val base = SubscriptionUsageInfo(total = 1)
        assertEquals("https://p.example/sub/abc", SubscriptionInfoParser.withWebPageFallback(base, "https://p.example/sub/abc").webPageUrl)
        val own = base.copy(webPageUrl = "https://p.example/info")
        assertEquals("https://p.example/info", SubscriptionInfoParser.withWebPageFallback(own, "https://p.example/sub/abc").webPageUrl)
        assertNull(SubscriptionInfoParser.withWebPageFallback(base, "not a url").webPageUrl)
    }

    @Test
    fun parsesAnnounceHeaderInPlainBase64UrlAndPercentWithPlus() {
        val plain = parse(announce = "Maintenance\r\nsoon")!!
        assertEquals("Maintenance\nsoon", plain.announce)
        assertFalse(plain.showTraffic)

        val b64Url = Base64.getUrlEncoder().withoutPadding().encodeToString("Лимит скоро вырастет".toByteArray())
        assertEquals("Лимит скоро вырастет", parse(announce = "base64:$b64Url")!!.announce)

        assertEquals("VPN+ Notice", parse(announce = "VPN+%20Notice")!!.announce)

        val longText = "x".repeat(1200)
        assertEquals(1000, parse(announce = longText)!!.announce!!.length)
    }

    @Test
    fun parsesContentDispositionNameAndRespectsProfileTitlePriority() {
        assertEquals(
            "Quattro LTE",
            parse(disposition = "attachment; filename*=UTF-8''Quattro%20LTE.yaml")!!.title
        )
        assertEquals(
            "My;Plan",
            parse(disposition = "attachment; filename=\"dir/My;Plan.txt\"")!!.title
        )
        assertNull(parse(disposition = "attachment; filename=\"subscription.yaml\""))
        assertNull(parse(disposition = "attachment; filename=\"config.json\""))
        assertNull(parse(disposition = "attachment; filename=\"${"a".repeat(65)}.yaml\""))
        assertEquals(
            "Header Title",
            parse(title = "Header Title", disposition = "attachment; filename=\"File Name.yaml\"")!!.title
        )
    }

    @Test
    fun parsesLeadingBodyCommentsPlainAndBase64WithHeaderPrecedence() {
        val plainBody = """
            #profile-title: base64:${Base64.getEncoder().encodeToString("Провайдер Плюс".toByteArray())}
            //announce: Плановые работы ночью
            #subscription-userinfo: upload=10; download=20; total=100; expire=1893456000
            vless://11111111-1111-1111-1111-111111111111@example.com:443#ShouldNotBeParsedAsMeta
            #notice: trailing ignored
        """.trimIndent()

        val fromBody = parse(body = plainBody)!!
        assertEquals("Провайдер Плюс", fromBody.title)
        assertEquals("Плановые работы ночью", fromBody.announce)
        assertEquals(30, fromBody.used)
        assertEquals(100, fromBody.total)
        assertTrue(fromBody.showTraffic)

        val encodedBody = Base64.getEncoder().encodeToString(plainBody.toByteArray())
        val fromB64Body = parse(body = encodedBody)!!
        assertEquals("Провайдер Плюс", fromB64Body.title)
        assertEquals("Плановые работы ночью", fromB64Body.announce)
        assertEquals(100, fromB64Body.total)

        val headerWins = parse(title = "HTTP Title", announce = "HTTP Notice", body = plainBody)!!
        assertEquals("HTTP Title", headerWins.title)
        assertEquals("HTTP Notice", headerWins.announce)

        val configsOnly = "vless://11111111-1111-1111-1111-111111111111@example.com:443#profile-title:Fake"
        assertNull(parse(body = configsOnly))
    }

    @Test
    fun resolvesAndPreservesManualVersusAutoSubscriptionRemarks() {
        assertEquals("example.com" to true, SubscriptionInfoParser.resolveImportedRemarks("https://example.com/sub"))
        assertEquals("Home+Sub" to false, SubscriptionInfoParser.resolveImportedRemarks("https://example.com/sub#Home%2BSub"))

        assertEquals("Provider" to true, SubscriptionInfoParser.applyProviderTitle("example.com", true, "Provider"))
        assertEquals("Provider" to true, SubscriptionInfoParser.applyProviderTitle("import sub", false, "Provider"))
        assertEquals("My Custom" to false, SubscriptionInfoParser.applyProviderTitle("My Custom", false, "Provider"))
        assertEquals("AutoName" to true, SubscriptionInfoParser.applyProviderTitle("AutoName", true, null))

        assertNull(SubscriptionInfoParser.resolveEditedRemarks("", "", false))
        assertNull(SubscriptionInfoParser.resolveEditedRemarks("", "", true))
        assertEquals("example.com" to true, SubscriptionInfoParser.resolveEditedRemarks("   ", "https://example.com/sub", false))
        assertEquals("Provider" to true, SubscriptionInfoParser.resolveEditedRemarks("Manual", "https://example.com/sub", true, "Provider"))
        assertEquals("AutoName" to true, SubscriptionInfoParser.resolveEditedRemarks("AutoName", "https://example.com/sub", true, null))
        assertEquals("example.com" to true, SubscriptionInfoParser.resolveEditedRemarks("", "https://example.com/sub", true, null))
        assertEquals("Renamed" to false, SubscriptionInfoParser.resolveEditedRemarks("Renamed", "https://example.com/sub", false, "Provider"))
    }

    @Test
    fun legacyJsonWithoutNewFieldsDeserializesSafely() {
        val legacySub = JsonUtil.fromJson("""{"remarks":"Old Manual","url":"https://example.com/sub"}""", SubscriptionItem::class.java)!!
        assertFalse(legacySub.autoRemarks)

        val legacyUsage = JsonUtil.fromJson("""{"upload":10,"download":20,"total":100}""", SubscriptionUsageInfo::class.java)!!
        assertNull(legacyUsage.announce)
        assertNull(legacyUsage.hasTraffic)
        assertTrue(legacyUsage.showTraffic)
    }
}
