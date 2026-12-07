package it.huaweiband.manager.data

import android.content.Context
import it.huaweiband.manager.huawei.AppBackupConfig
import it.huaweiband.manager.huawei.BandPreset
import it.huaweiband.manager.huawei.RouterProfile

class RouterPreferences(context: Context) {
    private val prefs = context.getSharedPreferences("huawei_band_prefs", Context.MODE_PRIVATE)

    fun isSetupCompleted(): Boolean =
        prefs.getBoolean(KEY_SETUP_COMPLETED, false) ||
            prefs.contains(KEY_ROUTERS_JSON) ||
            prefs.contains(KEY_BASE_URL)

    fun setSetupCompleted(completed: Boolean) {
        prefs.edit().putBoolean(KEY_SETUP_COMPLETED, completed).apply()
    }

    fun loadRouters(): List<RouterProfile> {
        val json = prefs.getString(KEY_ROUTERS_JSON, null)
        if (!json.isNullOrBlank()) {
            val decoded = runCatching { ConfigBackupCodec.decode(json).routers }.getOrNull()
            if (!decoded.isNullOrEmpty()) return decoded
        }

        // Migrate legacy single-router preferences seamlessly.
        val legacy = RouterProfile(
            id = "default",
            nickname = "Router Principale",
            baseUrl = prefs.getString(KEY_BASE_URL, "http://192.168.8.1") ?: "http://192.168.8.1",
            username = prefs.getString(KEY_USERNAME, "admin") ?: "admin",
            password = prefs.getString(KEY_PASSWORD, "") ?: "",
            rememberPassword = prefs.getBoolean(KEY_REMEMBER_PWD, true)
        )
        return listOf(legacy)
    }

    fun loadActiveRouterId(routers: List<RouterProfile>): String {
        val saved = prefs.getString(KEY_ACTIVE_ROUTER_ID, null)
        return routers.firstOrNull { it.id == saved }?.id
            ?: routers.firstOrNull()?.id
            ?: "default"
    }

    fun saveRouters(routers: List<RouterProfile>, activeRouterId: String) {
        val sanitized = routers.map { r ->
            if (r.rememberPassword) r else r.copy(password = "")
        }
        val json = ConfigBackupCodec.encode(
            AppBackupConfig(
                activeRouterId = activeRouterId,
                routers = sanitized,
                presets = emptyList()
            ),
            includePasswords = true
        )
        prefs.edit()
            .putString(KEY_ROUTERS_JSON, json)
            .putString(KEY_ACTIVE_ROUTER_ID, activeRouterId)
            .putBoolean(KEY_SETUP_COMPLETED, true)
            .apply()
    }

    fun loadPresets(): List<BandPreset> {
        val raw = prefs.getString(KEY_PRESETS, null) ?: return DEFAULT_PRESETS
        val parsed = raw.split("\n").mapNotNull { line ->
            val parts = line.split("|")
            if (parts.size < 4) null
            else BandPreset(
                id = parts[0],
                name = parts[1],
                expression = parts[2],
                force4G = parts[3].toBooleanStrictOrNull() ?: false
            )
        }
        return parsed.ifEmpty { DEFAULT_PRESETS }
    }

    fun savePresets(presets: List<BandPreset>) {
        val serialized = presets.joinToString("\n") { p ->
            val cleanName = p.name.replace("|", " ").replace("\n", " ")
            "${p.id}|$cleanName|${p.expression}|${p.force4G}"
        }
        prefs.edit().putString(KEY_PRESETS, serialized).apply()
    }

    fun exportBackupJson(includePasswords: Boolean = true): String {
        val routers = loadRouters()
        val activeId = loadActiveRouterId(routers)
        val presets = loadPresets()
        return ConfigBackupCodec.encode(
            AppBackupConfig(
                activeRouterId = activeId,
                routers = routers,
                presets = presets
            ),
            includePasswords = includePasswords
        )
    }

    fun importBackupJson(json: String): AppBackupConfig {
        val decoded = ConfigBackupCodec.decode(json)
        val routersToSave = decoded.routers.ifEmpty { loadRouters() }
        val activeId = decoded.activeRouterId.takeIf { id -> routersToSave.any { it.id == id } }
            ?: routersToSave.first().id
        val presetsToSave = decoded.presets.ifEmpty { loadPresets() }

        saveRouters(routersToSave, activeId)
        savePresets(presetsToSave)
        return AppBackupConfig(
            activeRouterId = activeId,
            routers = routersToSave,
            presets = presetsToSave
        )
    }

    companion object {
        private const val KEY_BASE_URL = "base_url"
        private const val KEY_USERNAME = "username"
        private const val KEY_PASSWORD = "password"
        private const val KEY_REMEMBER_PWD = "remember_pwd"
        private const val KEY_ROUTERS_JSON = "routers_json"
        private const val KEY_ACTIVE_ROUTER_ID = "active_router_id"
        private const val KEY_PRESETS = "presets"
        private const val KEY_SETUP_COMPLETED = "setup_completed"

        val DEFAULT_PRESETS = listOf(
            BandPreset("auto", "AUTO (Tutte)", "AUTO", force4G = false),
            BandPreset("ca_all", "B1+B3+B7+B20", "1+3+7+20", force4G = false),
            BandPreset("fast_137", "B3m+B1+B7", "3m+1+7", force4G = false),
            BandPreset("only_b20", "Solo B20 (Copertura)", "20", force4G = true)
        )
    }
}
