package it.huaweiband.manager.data

import it.huaweiband.manager.huawei.AppBackupConfig
import it.huaweiband.manager.huawei.BandPreset
import it.huaweiband.manager.huawei.RouterProfile

/**
 * Pure-Kotlin JSON serializer/parser for app backups (routers + presets).
 */
object ConfigBackupCodec {

    fun encode(backup: AppBackupConfig, includePasswords: Boolean = true): String {
        val sb = StringBuilder()
        sb.append("{\n")
        sb.append("  \"version\": 1,\n")
        sb.append("  \"activeRouterId\": ").append(quote(backup.activeRouterId)).append(",\n")
        sb.append("  \"routers\": [\n")
        backup.routers.forEachIndexed { idx, r ->
            sb.append("    {\n")
            sb.append("      \"id\": ").append(quote(r.id)).append(",\n")
            sb.append("      \"nickname\": ").append(quote(r.nickname)).append(",\n")
            sb.append("      \"baseUrl\": ").append(quote(r.baseUrl)).append(",\n")
            sb.append("      \"username\": ").append(quote(r.username)).append(",\n")
            val pwd = if (includePasswords && r.rememberPassword) r.password else ""
            sb.append("      \"password\": ").append(quote(pwd)).append(",\n")
            sb.append("      \"rememberPassword\": ").append(r.rememberPassword).append("\n")
            sb.append("    }").append(if (idx < backup.routers.lastIndex) "," else "").append("\n")
        }
        sb.append("  ],\n")
        sb.append("  \"presets\": [\n")
        backup.presets.forEachIndexed { idx, p ->
            sb.append("    {\n")
            sb.append("      \"id\": ").append(quote(p.id)).append(",\n")
            sb.append("      \"name\": ").append(quote(p.name)).append(",\n")
            sb.append("      \"expression\": ").append(quote(p.expression)).append(",\n")
            sb.append("      \"force4G\": ").append(p.force4G).append("\n")
            sb.append("    }").append(if (idx < backup.presets.lastIndex) "," else "").append("\n")
        }
        sb.append("  ]\n")
        sb.append("}")
        return sb.toString()
    }

    fun decode(json: String): AppBackupConfig {
        val root = JsonParser(json).parseObject()
        val activeId = (root["activeRouterId"] as? String).orEmpty()

        val routersRaw = (root["routers"] as? List<*>) ?: emptyList<Any?>()
        val routers = routersRaw.mapNotNull { item ->
            val obj = item as? Map<*, *> ?: return@mapNotNull null
            val id = (obj["id"] as? String)?.takeIf { it.isNotBlank() } ?: return@mapNotNull null
            RouterProfile(
                id = id,
                nickname = (obj["nickname"] as? String)?.takeIf { it.isNotBlank() } ?: "Router",
                baseUrl = (obj["baseUrl"] as? String)?.takeIf { it.isNotBlank() } ?: "http://192.168.8.1",
                username = (obj["username"] as? String)?.takeIf { it.isNotBlank() } ?: "admin",
                password = (obj["password"] as? String) ?: "",
                rememberPassword = (obj["rememberPassword"] as? Boolean) ?: true
            )
        }

        val presetsRaw = (root["presets"] as? List<*>) ?: emptyList<Any?>()
        val presets = presetsRaw.mapNotNull { item ->
            val obj = item as? Map<*, *> ?: return@mapNotNull null
            val name = (obj["name"] as? String)?.takeIf { it.isNotBlank() } ?: return@mapNotNull null
            val expr = (obj["expression"] as? String)?.takeIf { it.isNotBlank() } ?: return@mapNotNull null
            BandPreset(
                id = (obj["id"] as? String)?.takeIf { it.isNotBlank() } ?: "preset_${name.hashCode()}",
                name = name,
                expression = expr,
                force4G = (obj["force4G"] as? Boolean) ?: false
            )
        }

        if (routers.isEmpty() && presets.isEmpty()) {
            throw IllegalArgumentException("File di configurazione non valido o vuoto.")
        }

        val resolvedActiveId = routers.firstOrNull { it.id == activeId }?.id
            ?: routers.firstOrNull()?.id
            ?: ""

        return AppBackupConfig(
            activeRouterId = resolvedActiveId,
            routers = routers,
            presets = presets
        )
    }

    private fun quote(value: String): String {
        val sb = StringBuilder(value.length + 2)
        sb.append('"')
        for (ch in value) {
            when (ch) {
                '"' -> sb.append("\\\"")
                '\\' -> sb.append("\\\\")
                '\n' -> sb.append("\\n")
                '\r' -> sb.append("\\r")
                '\t' -> sb.append("\\t")
                else -> {
                    if (ch.code < 0x20) {
                        sb.append(String.format("\\u%04x", ch.code))
                    } else {
                        sb.append(ch)
                    }
                }
            }
        }
        sb.append('"')
        return sb.toString()
    }

    private class JsonParser(private val src: String) {
        private var pos = 0

        fun parseObject(): Map<String, Any?> {
            skipWs()
            expect('{')
            val map = linkedMapOf<String, Any?>()
            skipWs()
            if (peek() == '}') {
                pos++
                return map
            }
            while (true) {
                skipWs()
                val key = parseString()
                skipWs()
                expect(':')
                skipWs()
                map[key] = parseValue()
                skipWs()
                when (peek()) {
                    ',' -> pos++
                    '}' -> {
                        pos++
                        return map
                    }
                    else -> throw IllegalArgumentException("JSON non valido alla posizione $pos")
                }
            }
        }

        private fun parseArray(): List<Any?> {
            expect('[')
            val list = mutableListOf<Any?>()
            skipWs()
            if (peek() == ']') {
                pos++
                return list
            }
            while (true) {
                skipWs()
                list.add(parseValue())
                skipWs()
                when (peek()) {
                    ',' -> pos++
                    ']' -> {
                        pos++
                        return list
                    }
                    else -> throw IllegalArgumentException("JSON non valido alla posizione $pos")
                }
            }
        }

        private fun parseValue(): Any? {
            skipWs()
            return when (peek()) {
                '{' -> parseObject()
                '[' -> parseArray()
                '"' -> parseString()
                't', 'f' -> parseBoolean()
                'n' -> parseNull()
                '-', in '0'..'9' -> parseNumber()
                else -> throw IllegalArgumentException("Valore JSON inatteso alla posizione $pos")
            }
        }

        private fun parseString(): String {
            expect('"')
            val sb = StringBuilder()
            while (pos < src.length) {
                val ch = src[pos++]
                when (ch) {
                    '"' -> return sb.toString()
                    '\\' -> {
                        if (pos >= src.length) throw IllegalArgumentException("Escape JSON troncato")
                        when (val esc = src[pos++]) {
                            '"', '\\', '/' -> sb.append(esc)
                            'b' -> sb.append('\b')
                            'f' -> sb.append('\u000C')
                            'n' -> sb.append('\n')
                            'r' -> sb.append('\r')
                            't' -> sb.append('\t')
                            'u' -> {
                                if (pos + 4 > src.length) throw IllegalArgumentException("Unicode escape troncato")
                                val hex = src.substring(pos, pos + 4)
                                sb.append(hex.toInt(16).toChar())
                                pos += 4
                            }
                            else -> throw IllegalArgumentException("Escape JSON sconosciuto: \\$esc")
                        }
                    }
                    else -> sb.append(ch)
                }
            }
            throw IllegalArgumentException("Stringa JSON non chiusa")
        }

        private fun parseBoolean(): Boolean {
            return if (src.startsWith("true", pos)) {
                pos += 4
                true
            } else if (src.startsWith("false", pos)) {
                pos += 5
                false
            } else {
                throw IllegalArgumentException("Booleano JSON non valido")
            }
        }

        private fun parseNull(): Any? {
            if (src.startsWith("null", pos)) {
                pos += 4
                return null
            }
            throw IllegalArgumentException("Null JSON non valido")
        }

        private fun parseNumber(): Number {
            val start = pos
            if (peek() == '-') pos++
            while (pos < src.length && (src[pos].isDigit() || src[pos] == '.' || src[pos] == 'e' || src[pos] == 'E' || src[pos] == '+' || src[pos] == '-')) {
                pos++
            }
            val token = src.substring(start, pos)
            return token.toLongOrNull() ?: token.toDoubleOrNull()
                ?: throw IllegalArgumentException("Numero JSON non valido: $token")
        }

        private fun skipWs() {
            while (pos < src.length && src[pos].isWhitespace()) pos++
        }

        private fun peek(): Char = if (pos < src.length) src[pos] else '\u0000'

        private fun expect(expected: Char) {
            if (pos >= src.length || src[pos] != expected) {
                throw IllegalArgumentException("Atteso '$expected' alla posizione $pos")
            }
            pos++
        }
    }
}
