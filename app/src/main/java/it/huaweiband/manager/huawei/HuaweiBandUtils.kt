package it.huaweiband.manager.huawei

import java.math.BigInteger
import java.util.Locale

data class BandSelectionPlan(
    val lteBandHex: String,
    val mainBandHex: String?,
    val normalizedExpression: String
)

object HuaweiBandUtils {
    private const val AUTO_HEX = "7FFFFFFFFFFFFFFF"
    private const val MAX_BAND = 90

    /**
     * Parses a miononno-style band expression such as "AUTO", "1+3+20", or "1m+3+7".
     * When a band is suffixed with 'm' (main band), [BandSelectionPlan.mainBandHex] is populated
     * so the client can lock the primary band first before applying the full CA set.
     */
    fun parseBandExpression(input: String): BandSelectionPlan {
        val trimmed = input.trim()
        if (trimmed.isEmpty()) {
            throw IllegalArgumentException("Inserisci almeno una banda (es. 1+3+20 o AUTO).")
        }
        if (trimmed.equals("AUTO", ignoreCase = true)) {
            return BandSelectionPlan(
                lteBandHex = AUTO_HEX,
                mainBandHex = null,
                normalizedExpression = "AUTO"
            )
        }

        val tokens = trimmed.split("+").map { it.trim() }.filter { it.isNotEmpty() }
        if (tokens.isEmpty()) {
            throw IllegalArgumentException("Formato bande non valido.")
        }

        var mainBandNumber: Int? = null
        var isAuto = false
        var mask = BigInteger.ZERO
        val uniqueBands = linkedSetOf<Int>()

        for (rawToken in tokens) {
            if (rawToken.equals("AUTO", ignoreCase = true)) {
                isAuto = true
                break
            }
            val hasMainSuffix = rawToken.endsWith("m", ignoreCase = true)
            val numericPart = if (hasMainSuffix) rawToken.dropLast(1).trim() else rawToken
            val bandNum = numericPart.toIntOrNull()
                ?: throw IllegalArgumentException("Banda non valida: '$rawToken'")
            if (bandNum !in 1..MAX_BAND) {
                throw IllegalArgumentException("Banda fuori intervallo (1-$MAX_BAND): B$bandNum")
            }
            if (hasMainSuffix) {
                mainBandNumber = bandNum
            }
            if (uniqueBands.add(bandNum)) {
                mask = mask.or(BigInteger.ONE.shiftLeft(bandNum - 1))
            }
        }

        if (isAuto) {
            return BandSelectionPlan(
                lteBandHex = AUTO_HEX,
                mainBandHex = null,
                normalizedExpression = "AUTO"
            )
        }

        val lteHex = mask.toString(16).uppercase()
        val mainHex = mainBandNumber?.let { BigInteger.ONE.shiftLeft(it - 1).toString(16).uppercase() }
        val normalized = uniqueBands.joinToString("+") { band ->
            if (band == mainBandNumber) "${band}m" else band.toString()
        }

        return BandSelectionPlan(
            lteBandHex = lteHex,
            mainBandHex = mainHex,
            normalizedExpression = normalized
        )
    }

    /**
     * Decodes a hexadecimal LTEBand bitmask into active band numbers (1..90).
     */
    fun decodeLteBands(hexMask: String?): List<Int> {
        val clean = hexMask?.trim()?.removePrefix("0x")?.removePrefix("0X").orEmpty()
        if (clean.isEmpty()) return emptyList()
        val mask = runCatching { BigInteger(clean, 16) }.getOrNull() ?: return emptyList()
        val bands = mutableListOf<Int>()
        for (bit in 0 until MAX_BAND) {
            if (mask.testBit(bit)) {
                bands.add(bit + 1)
            }
        }
        return bands
    }

    fun formatLteBands(bands: List<Int>): String {
        if (bands.isEmpty()) return "--"
        return bands.joinToString("+") { "B$it" }
    }

    /**
     * Extracts text inside <tag>...</tag> from Huawei XML responses.
     */
    fun extractXmlTag(tag: String, xml: String): String? {
        val open = "<$tag>"
        val close = "</$tag>"
        val start = xml.indexOf(open)
        if (start == -1) return null
        val contentStart = start + open.length
        val end = xml.indexOf(close, contentStart)
        if (end == -1) return null
        return xml.substring(contentStart, end).trim()
    }

    /**
     * Converts a Huawei cell_id into the eNB ID, matching miononno v5.0 logic.
     */
    fun computeEnbId(cellId: String?): String? {
        val raw = cellId?.trim().orEmpty()
        if (raw.isEmpty()) return null
        val dashIdx = raw.indexOf('-')
        if (dashIdx > 0) {
            return raw.substring(0, dashIdx).toLongOrNull()?.toString() ?: raw.substring(0, dashIdx)
        }
        val decimalCell = raw.toLongOrNull() ?: return null
        val hex = decimalCell.toString(16)
        if (hex.length <= 2) return "0"
        val enbHex = hex.substring(0, hex.length - 2)
        return enbHex.toLongOrNull(16)?.toString()
    }

    /**
     * Builds the LTE Italy BTS URL, including Italian PLMN normalization from v5.0.min.js.
     */
    fun buildLteItalyUrl(plmn: String?, enbId: String?): String? {
        val rawPlmn = plmn?.trim().orEmpty()
        val rawEnb = enbId?.trim().orEmpty()
        if (rawPlmn.isEmpty() || rawEnb.isEmpty()) return null
        val normalizedPlmn = when {
            rawPlmn == "22201" -> "2221"
            rawPlmn == "22299" -> "22288"
            rawPlmn == "22250" && rawEnb.length == 6 -> "22288"
            else -> rawPlmn
        }
        return "https://lteitaly.it/internal/map.php#bts=$normalizedPlmn.$rawEnb"
    }

    /**
     * Extracts the last csrf_token meta content from /html/home.html, matching v5.0.min.js.
     */
    fun extractCsrfTokenFromHtml(html: String): String? {
        val marker = """name="csrf_token" content=""""
        val idx = html.lastIndexOf(marker)
        if (idx == -1) return null
        val start = idx + marker.length
        val end = html.indexOf('"', start)
        if (end == -1) return null
        return html.substring(start, end).takeIf { it.isNotEmpty() }
    }

    /**
     * Parses numeric value out of strings like "-92dBm", "-8dB", "14dB".
     */
    fun parseNumericMetric(raw: String?): Float? {
        if (raw.isNullOrBlank()) return null
        val match = Regex("""-?\d+(\.\d+)?""").find(raw) ?: return null
        return match.value.toFloatOrNull()
    }

    fun formatDuration(totalSeconds: Long): String {
        val safe = totalSeconds.coerceAtLeast(0L)
        val hours = safe / 3600
        val minutes = (safe % 3600) / 60
        val seconds = safe % 60
        return String.format(Locale.US, "%d:%02d:%02d", hours, minutes, seconds)
    }

    fun formatBitrate(bytesPerSec: Long): String {
        val bitsPerSec = bytesPerSec.coerceAtLeast(0L) * 8.0
        return when {
            bitsPerSec >= 1_000_000.0 -> String.format(Locale.US, "%.2f Mbps", bitsPerSec / 1_000_000.0)
            bitsPerSec >= 1_000.0 -> String.format(Locale.US, "%.0f Kbps", bitsPerSec / 1_000.0)
            else -> String.format(Locale.US, "%.0f bps", bitsPerSec)
        }
    }

    fun formatBytes(bytes: Long): String {
        val safe = bytes.coerceAtLeast(0L).toDouble()
        val kb = 1024.0
        val mb = kb * 1024.0
        val gb = mb * 1024.0
        return when {
            safe >= gb -> String.format(Locale.US, "%.2f GB", safe / gb)
            safe >= mb -> String.format(Locale.US, "%.1f MB", safe / mb)
            else -> String.format(Locale.US, "%.0f KB", safe / kb)
        }
    }

    fun mapConnectionStatus(code: String?): String = when (code?.trim()) {
        "900" -> "Connessione..."
        "901" -> "Connesso"
        "902" -> "Offline"
        "903" -> "Disconnesso"
        "905" -> "Nessun servizio"
        "906" -> "Errore"
        else -> code?.takeIf { it.isNotBlank() } ?: "--"
    }

    fun parseNetworkModesFromList(xml: String?): List<NetworkModeOption> {
        if (xml.isNullOrBlank()) return defaultNetworkModes(include5G = false)
        val accessMatches = Regex("""<Access>([^<]+)</Access>""").findAll(xml)
            .map { it.groupValues[1].trim() }
            .distinct()
            .toList()
        if (accessMatches.isEmpty()) return defaultNetworkModes(include5G = false)

        return accessMatches.map { code ->
            NetworkModeOption(code = code, label = networkModeLabel(code))
        }
    }

    fun defaultNetworkModes(include5G: Boolean): List<NetworkModeOption> {
        val base = mutableListOf(
            NetworkModeOption("00", "Auto"),
            NetworkModeOption("03", "Solo 4G"),
            NetworkModeOption("0302", "4G + 3G"),
            NetworkModeOption("02", "Solo 3G"),
            NetworkModeOption("01", "Solo 2G")
        )
        if (include5G) {
            base.add(1, NetworkModeOption("0803", "5G + 4G"))
            base.add(2, NetworkModeOption("08", "Solo 5G"))
        }
        return base
    }

    fun networkModeLabel(code: String): String = when (code.trim()) {
        "00" -> "Auto"
        "01" -> "Solo 2G"
        "02" -> "Solo 3G"
        "03" -> "Solo 4G"
        "0302" -> "4G + 3G"
        "030201" -> "4G/3G/2G"
        "08" -> "Solo 5G"
        "0803" -> "5G + 4G"
        "080302" -> "5G/4G/3G"
        else -> "Modo $code"
    }
}
