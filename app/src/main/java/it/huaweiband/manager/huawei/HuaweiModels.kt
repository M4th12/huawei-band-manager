package it.huaweiband.manager.huawei

data class RouterConfig(
    val baseUrl: String = "http://192.168.8.1",
    val username: String = "admin",
    val password: String = "",
    val rememberPassword: Boolean = true
)

data class RouterProfile(
    val id: String = "default",
    val nickname: String = "Router Principale",
    val baseUrl: String = "http://192.168.8.1",
    val username: String = "admin",
    val password: String = "",
    val rememberPassword: Boolean = true
) {
    fun toConfig(): RouterConfig = RouterConfig(
        baseUrl = baseUrl,
        username = username,
        password = password,
        rememberPassword = rememberPassword
    )
}

data class AppBackupConfig(
    val activeRouterId: String,
    val routers: List<RouterProfile>,
    val presets: List<BandPreset>
)

data class NetworkModeOption(
    val code: String,
    val label: String
)

data class SignalSnapshot(
    val rsrp: String = "--",
    val rsrq: String = "--",
    val sinr: String = "--",
    val rssi: String = "--",
    val nrRsrp: String? = null,
    val nrRsrq: String? = null,
    val nrSinr: String? = null,
    val band: String = "--",
    val dlBandwidth: String = "--",
    val ulBandwidth: String = "--",
    val pci: String? = null,
    val dlFrequency: String? = null,
    val ulFrequency: String? = null,
    val txPower: String? = null,
    val cellId: String = "--",
    val enbId: String? = null,
    val plmn: String = "",
    val operatorName: String? = null,
    val connectionStatus: String = "--",
    val lteItalyUrl: String? = null,
    val is4GPlus: Boolean = false,
    val antenna1: String = "--",
    val antenna2: String = "--",
    val allowedBands: List<Int> = emptyList(),
    val rawLteBandMask: String = "",
    val networkMode: String = "00",
    val supportedNetworkModes: List<NetworkModeOption> = emptyList(),
    val connectTimeSeconds: Long? = null,
    val dlRateBytesPerSec: Long? = null,
    val ulRateBytesPerSec: Long? = null,
    val sessionDlBytes: Long? = null,
    val sessionUlBytes: Long? = null,
    val totalDlBytes: Long? = null,
    val totalUlBytes: Long? = null,
    val updatedAtMillis: Long = System.currentTimeMillis()
)

data class BandPreset(
    val id: String,
    val name: String,
    val expression: String,
    val force4G: Boolean = false
)

class HuaweiApiException(
    val code: String? = null,
    message: String
) : Exception(message)
