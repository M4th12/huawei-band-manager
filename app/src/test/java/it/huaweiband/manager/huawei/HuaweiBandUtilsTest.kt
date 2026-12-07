package it.huaweiband.manager.huawei

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class HuaweiBandUtilsTest {

    @Test
    fun parseBandExpression_auto() {
        val plan = HuaweiBandUtils.parseBandExpression("auto")
        assertEquals("7FFFFFFFFFFFFFFF", plan.lteBandHex)
        assertNull(plan.mainBandHex)
        assertEquals("AUTO", plan.normalizedExpression)
    }

    @Test
    fun parseBandExpression_singleAndMultipleBands() {
        // B1 (1) + B3 (4) + B20 (2^(20-1) = 0x80000) -> 0x80005
        val plan = HuaweiBandUtils.parseBandExpression("1+3+20")
        assertEquals("80005", plan.lteBandHex)
        assertNull(plan.mainBandHex)
        assertEquals("1+3+20", plan.normalizedExpression)
    }

    @Test
    fun parseBandExpression_withMainBand() {
        val plan = HuaweiBandUtils.parseBandExpression("3m+1+7")
        // B3 = 4, B1+B3+B7 = 1 + 4 + 64 = 69 = 0x45
        assertEquals("4", plan.mainBandHex)
        assertEquals("45", plan.lteBandHex)
        assertEquals("3m+1+7", plan.normalizedExpression)
    }

    @Test
    fun decodeLteBands_roundTrip() {
        val decoded = HuaweiBandUtils.decodeLteBands("80045") // B1 + B3 + B7 + B20
        assertEquals(listOf(1, 3, 7, 20), decoded)
        assertEquals("B1+B3+B7+B20", HuaweiBandUtils.formatLteBands(decoded))
    }

    @Test
    fun computeEnbId_matchesMiononnoLogic() {
        assertEquals("312345", HuaweiBandUtils.computeEnbId("312345-12"))
        // 0x1A2B3C = 1715004 -> drop last 2 hex chars -> 0x1A2B = 6699
        assertEquals("6699", HuaweiBandUtils.computeEnbId("1715004"))
    }

    @Test
    fun buildLteItalyUrl_normalizesItalianPlmns() {
        assertEquals(
            "https://lteitaly.it/internal/map.php#bts=2221.12345",
            HuaweiBandUtils.buildLteItalyUrl("22201", "12345")
        )
        assertEquals(
            "https://lteitaly.it/internal/map.php#bts=22288.123456",
            HuaweiBandUtils.buildLteItalyUrl("22250", "123456")
        )
    }

    @Test
    fun extractCsrfTokenFromHtml_returnsLastToken() {
        val html = """
            <meta name="csrf_token" content="old_token">
            <meta name="csrf_token" content="fresh_token_123">
        """.trimIndent()
        assertEquals("fresh_token_123", HuaweiBandUtils.extractCsrfTokenFromHtml(html))
    }

    @Test
    fun formatDurationBitrateAndBytes() {
        assertEquals("1:01:05", HuaweiBandUtils.formatDuration(3665))
        assertEquals("12.00 Mbps", HuaweiBandUtils.formatBitrate(1_500_000))
        assertEquals("500 Kbps", HuaweiBandUtils.formatBitrate(62_500))
        assertEquals("2.00 GB", HuaweiBandUtils.formatBytes(2L * 1024L * 1024L * 1024L))
        assertEquals("512.0 MB", HuaweiBandUtils.formatBytes(512L * 1024L * 1024L))
    }

    @Test
    fun parseNetworkModesFromList_parsesAccessCodes() {
        val xml = """
            <response>
                <AccessList>
                    <Access>00</Access>
                    <Access>03</Access>
                    <Access>0302</Access>
                    <Access>02</Access>
                </AccessList>
            </response>
        """.trimIndent()
        val modes = HuaweiBandUtils.parseNetworkModesFromList(xml)
        assertEquals(listOf("00", "03", "0302", "02"), modes.map { it.code })
        assertEquals(listOf("Auto", "Solo 4G", "4G + 3G", "Solo 3G"), modes.map { it.label })
    }
}
