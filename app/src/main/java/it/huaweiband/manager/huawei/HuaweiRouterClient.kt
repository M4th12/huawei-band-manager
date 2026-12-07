package it.huaweiband.manager.huawei

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import okhttp3.Cookie
import okhttp3.CookieJar
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import java.io.IOException
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit

class InMemoryCookieJar : CookieJar {
    private val store = ConcurrentHashMap<String, MutableList<Cookie>>()

    override fun saveFromResponse(url: HttpUrl, cookies: List<Cookie>) {
        val list = store.getOrPut(url.host) { mutableListOf() }
        synchronized(list) {
            for (cookie in cookies) {
                list.removeAll { it.name == cookie.name }
                list.add(cookie)
            }
        }
    }

    override fun loadForRequest(url: HttpUrl): List<Cookie> {
        val list = store[url.host] ?: return emptyList()
        synchronized(list) {
            return list.toList()
        }
    }

    fun ensureCookie(url: HttpUrl, name: String, value: String) {
        val list = store.getOrPut(url.host) { mutableListOf() }
        synchronized(list) {
            list.removeAll { it.name == name }
            list.add(
                Cookie.Builder()
                    .name(name)
                    .value(value)
                    .domain(url.host)
                    .path("/")
                    .build()
            )
        }
    }

    fun isEmpty(): Boolean = store.isEmpty()

    fun clear() {
        store.clear()
    }
}

class HuaweiRouterClient {
    private val cookieJar = InMemoryCookieJar()
    private val client = OkHttpClient.Builder()
        .cookieJar(cookieJar)
        .connectTimeout(6, TimeUnit.SECONDS)
        .readTimeout(8, TimeUnit.SECONDS)
        .writeTimeout(8, TimeUnit.SECONDS)
        .build()

    private val authMutex = Mutex()
    private val xmlMediaType = "application/x-www-form-urlencoded; charset=UTF-8".toMediaType()
    private val jsonXmlMediaType = "application/json; charset=UTF-8".toMediaType()

    @Volatile
    private var config = RouterConfig()

    @Volatile
    private var latestToken: String? = null

    @Volatile
    private var cachedNetworkModes: List<NetworkModeOption>? = null

    @Volatile
    private var lastKnownLteBandMask: String = "7FFFFFFFFFFFFFFF"

    fun updateConfig(newConfig: RouterConfig) {
        val normalizedUrl = normalizeBaseUrl(newConfig.baseUrl)
        val updated = newConfig.copy(baseUrl = normalizedUrl)
        if (updated.baseUrl != config.baseUrl || updated.username != config.username || updated.password != config.password) {
            cookieJar.clear()
            latestToken = null
            cachedNetworkModes = null
        }
        config = updated
    }

    fun resetSession() {
        cookieJar.clear()
        latestToken = null
        client.connectionPool.evictAll()
    }

    fun evictIdleConnections() {
        client.connectionPool.evictAll()
    }

    suspend fun testConnectionAndLogin(): Result<Unit> = withContext(Dispatchers.IO) {
        runCatching {
            resetSession()
            ensureAuthenticated(forceLogin = true)
        }
    }

    suspend fun fetchSnapshot(): Result<SignalSnapshot> = withContext(Dispatchers.IO) {
        runCatching {
            ensureAuthenticated(forceLogin = false)
            val signalXml = getWithSessionRetry("/api/device/signal")
            val netModeXml = runCatching { getWithSessionRetry("/api/net/net-mode") }.getOrNull()
            val statusXml = runCatching { getWithSessionRetry("/api/monitoring/status") }.getOrNull()
            val antennaXml = runCatching { getWithSessionRetry("/api/device/antenna_type") }.getOrNull()
            val trafficXml = runCatching { getWithSessionRetry("/api/monitoring/traffic-statistics") }.getOrNull()
            val plmnXml = runCatching { getWithSessionRetry("/api/net/current-plmn") }.getOrNull()

            if (cachedNetworkModes == null) {
                val modeListXml = runCatching { getWithSessionRetry("/api/net/net-mode-list") }.getOrNull()
                if (modeListXml != null) {
                    cachedNetworkModes = HuaweiBandUtils.parseNetworkModesFromList(modeListXml)
                }
            }

            val cellId = HuaweiBandUtils.extractXmlTag("cell_id", signalXml).orEmpty()
            val plmn = HuaweiBandUtils.extractXmlTag("plmn", signalXml).orEmpty()
            val enbId = HuaweiBandUtils.computeEnbId(cellId)
            val lteItalyUrl = HuaweiBandUtils.buildLteItalyUrl(plmn, enbId)

            val lteBandMask = netModeXml?.let { HuaweiBandUtils.extractXmlTag("LTEBand", it) }.orEmpty()
            if (lteBandMask.isNotEmpty()) {
                lastKnownLteBandMask = lteBandMask
            }
            val networkMode = netModeXml?.let { HuaweiBandUtils.extractXmlTag("NetworkMode", it) } ?: "00"
            val allowedBands = HuaweiBandUtils.decodeLteBands(lteBandMask)

            val currentNetworkEx = statusXml?.let { HuaweiBandUtils.extractXmlTag("CurrentNetworkTypeEx", it) }
            val is4GPlus = currentNetworkEx == "1011"
            val connStatusCode = statusXml?.let { HuaweiBandUtils.extractXmlTag("ConnectionStatus", it) }

            val ant1 = antennaXml?.let { HuaweiBandUtils.extractXmlTag("antenna1type", it) }
            val ant2 = antennaXml?.let { HuaweiBandUtils.extractXmlTag("antenna2type", it) }

            val nrRsrpVal = HuaweiBandUtils.extractXmlTag("nrrsrp", signalXml)?.takeIf { it.isNotEmpty() }
            val pciVal = (HuaweiBandUtils.extractXmlTag("pci", signalXml)
                ?: HuaweiBandUtils.extractXmlTag("sc", signalXml))?.takeIf { it.isNotEmpty() }
            val operatorVal = (plmnXml?.let { HuaweiBandUtils.extractXmlTag("FullName", it) }
                ?.takeIf { it.isNotEmpty() }
                ?: plmnXml?.let { HuaweiBandUtils.extractXmlTag("ShortName", it) }?.takeIf { it.isNotEmpty() })

            val availableModes = cachedNetworkModes
                ?: HuaweiBandUtils.defaultNetworkModes(include5G = nrRsrpVal != null)

            SignalSnapshot(
                rsrp = HuaweiBandUtils.extractXmlTag("rsrp", signalXml) ?: "--",
                rsrq = HuaweiBandUtils.extractXmlTag("rsrq", signalXml) ?: "--",
                sinr = HuaweiBandUtils.extractXmlTag("sinr", signalXml) ?: "--",
                rssi = HuaweiBandUtils.extractXmlTag("rssi", signalXml) ?: "--",
                nrRsrp = nrRsrpVal,
                nrRsrq = HuaweiBandUtils.extractXmlTag("nrrsrq", signalXml)?.takeIf { it.isNotEmpty() },
                nrSinr = HuaweiBandUtils.extractXmlTag("nrsinr", signalXml)?.takeIf { it.isNotEmpty() },
                band = HuaweiBandUtils.extractXmlTag("band", signalXml) ?: "--",
                dlBandwidth = HuaweiBandUtils.extractXmlTag("dlbandwidth", signalXml) ?: "--",
                ulBandwidth = HuaweiBandUtils.extractXmlTag("ulbandwidth", signalXml) ?: "--",
                pci = pciVal,
                dlFrequency = HuaweiBandUtils.extractXmlTag("dlfrequency", signalXml)?.takeIf { it.isNotEmpty() },
                ulFrequency = HuaweiBandUtils.extractXmlTag("ulfrequency", signalXml)?.takeIf { it.isNotEmpty() },
                txPower = HuaweiBandUtils.extractXmlTag("txpower", signalXml)?.takeIf { it.isNotEmpty() },
                cellId = cellId.ifEmpty { "--" },
                enbId = enbId,
                plmn = plmn,
                operatorName = operatorVal,
                connectionStatus = HuaweiBandUtils.mapConnectionStatus(connStatusCode),
                lteItalyUrl = lteItalyUrl,
                is4GPlus = is4GPlus,
                antenna1 = when (ant1) {
                    "1" -> "EXT"
                    "0" -> "INT"
                    else -> "--"
                },
                antenna2 = when (ant2) {
                    "1" -> "EXT"
                    "0" -> "INT"
                    else -> "--"
                },
                allowedBands = allowedBands,
                rawLteBandMask = lteBandMask,
                networkMode = networkMode,
                supportedNetworkModes = availableModes,
                connectTimeSeconds = trafficXml?.let { HuaweiBandUtils.extractXmlTag("CurrentConnectTime", it) }?.toLongOrNull(),
                dlRateBytesPerSec = trafficXml?.let { HuaweiBandUtils.extractXmlTag("CurrentDownloadRate", it) }?.toLongOrNull(),
                ulRateBytesPerSec = trafficXml?.let { HuaweiBandUtils.extractXmlTag("CurrentUploadRate", it) }?.toLongOrNull(),
                sessionDlBytes = trafficXml?.let { HuaweiBandUtils.extractXmlTag("CurrentDownload", it) }?.toLongOrNull(),
                sessionUlBytes = trafficXml?.let { HuaweiBandUtils.extractXmlTag("CurrentUpload", it) }?.toLongOrNull(),
                totalDlBytes = trafficXml?.let { HuaweiBandUtils.extractXmlTag("TotalDownload", it) }?.toLongOrNull(),
                totalUlBytes = trafficXml?.let { HuaweiBandUtils.extractXmlTag("TotalUpload", it) }?.toLongOrNull()
            )
        }
    }

    suspend fun applyBandSelection(
        expression: String,
        force4G: Boolean,
        onProgress: ((String) -> Unit)? = null
    ): Result<BandSelectionPlan> = withContext(Dispatchers.IO) {
        runCatching {
            val plan = HuaweiBandUtils.parseBandExpression(expression)
            val nwMode = if (force4G) "03" else "00"

            ensureAuthenticated(forceLogin = false)

            if (plan.mainBandHex != null) {
                onProgress?.invoke("Blocco banda principale...")
                postNetMode(nwMode, plan.mainBandHex)
                onProgress?.invoke("Attesa aggregazione (2s)...")
                delay(2000L)
            }

            onProgress?.invoke("Applicazione bande (${plan.normalizedExpression})...")
            postNetMode(nwMode, plan.lteBandHex)
            lastKnownLteBandMask = plan.lteBandHex
            plan
        }
    }

    suspend fun setNetworkMode(modeCode: String): Result<String> = withContext(Dispatchers.IO) {
        runCatching {
            ensureAuthenticated(forceLogin = false)
            val currentMask = lastKnownLteBandMask.ifBlank { "7FFFFFFFFFFFFFFF" }
            postNetMode(modeCode.trim(), currentMask)
            modeCode.trim()
        }
    }

    suspend fun rebootRouter(): Result<Unit> = withContext(Dispatchers.IO) {
        runCatching {
            ensureAuthenticated(forceLogin = false)
            val body = """<?xml version="1.0" encoding="UTF-8"?><request><Control>1</Control></request>"""
            postWithSessionRetry("/api/device/control", body)
            resetSession()
        }
    }

    private suspend fun postNetMode(networkMode: String, lteBandHex: String) {
        val body =
            """<?xml version="1.0" encoding="UTF-8"?><request><NetworkMode>$networkMode</NetworkMode><NetworkBand>3FFFFFFF</NetworkBand><LTEBand>$lteBandHex</LTEBand></request>"""
        postWithSessionRetry("/api/net/net-mode", body)
    }

    private suspend fun getWithSessionRetry(path: String): String {
        val response = executeGet(path)
        val errCode = extractErrorCode(response)
        if (errCode != null) {
            if (isSessionError(errCode)) {
                ensureAuthenticated(forceLogin = true)
                val retry = executeGet(path)
                val retryErr = extractErrorCode(retry)
                if (retryErr != null) {
                    throw HuaweiApiException(retryErr, mapErrorMessage(retryErr, retry))
                }
                return retry
            }
            throw HuaweiApiException(errCode, mapErrorMessage(errCode, response))
        }
        return response
    }

    private suspend fun postWithSessionRetry(path: String, xmlBody: String): String {
        var token = fetchFreshToken()
        var response = executePost(path, xmlBody, token)
        val errCode = extractErrorCode(response)
        if (errCode != null) {
            if (isSessionError(errCode)) {
                ensureAuthenticated(forceLogin = true)
                token = fetchFreshToken()
                response = executePost(path, xmlBody, token)
                val retryErr = extractErrorCode(response)
                if (retryErr != null) {
                    throw HuaweiApiException(retryErr, mapErrorMessage(retryErr, response))
                }
                return response
            }
            throw HuaweiApiException(errCode, mapErrorMessage(errCode, response))
        }
        return response
    }

    private suspend fun ensureAuthenticated(forceLogin: Boolean) = authMutex.withLock {
        if (forceLogin) {
            cookieJar.clear()
            latestToken = null
        }

        // Match HuaweiManager login.js Main1(): hit /html/home.html first so the router initializes SessionID cookies.
        if (cookieJar.isEmpty()) {
            runCatching { executeGet("/html/home.html") }
        }

        val stateXml = fetchStateLoginWithRetry()
        val state = HuaweiBandUtils.extractXmlTag("State", stateXml)

        // State == "0" means logged in (or router has auth disabled).
        if (!forceLogin && state == "0") {
            return@withLock
        }

        if (state == "0" && config.password.isEmpty()) {
            return@withLock
        }

        if (config.password.isEmpty()) {
            throw HuaweiApiException(
                "AUTH_REQUIRED",
                "Login richiesto dal router: inserisci la password nelle impostazioni."
            )
        }

        val passwordType = HuaweiBandUtils.extractXmlTag("password_type", stateXml)
        val externPasswordType = HuaweiBandUtils.extractXmlTag("extern_password_type", stateXml)
        val stateUser = HuaweiBandUtils.extractXmlTag("Username", stateXml)
        val effectiveUser = config.username.ifBlank { "admin" }

        // Match HuaweiManager login.js getTok(): fetch SesTokInfo right AFTER state-login and BEFORE login POST.
        val sesTokTrace = StringBuilder()
        val activeToken = refreshSesTokInfo(sesTokTrace) ?: fetchFreshToken(sesTokTrace)
        val diagPrefix =
            "state=$state, pwdType=${passwordType ?: "null"}, extType=${externPasswordType ?: "null"}, stateUser=${stateUser.orEmpty()}, user=$effectiveUser, tokLen=${activeToken.length}, $sesTokTrace"

        if (externPasswordType == "1") {
            runCatching {
                performScramLogin(effectiveUser, config.password, activeToken)
            }.onFailure { err ->
                val code = (err as? HuaweiApiException)?.code
                throw HuaweiApiException(code, "${err.message} [$diagPrefix, method=SCRAM]")
            }
            return@withLock
        }

        val loginXml = buildStandardLoginXml(effectiveUser, config.password, passwordType, activeToken)
        val methodLabel = if (passwordType == "4") "TYPE4" else "BASE64"
        val loginOutcome = runCatching { executePost("/api/user/login", loginXml, activeToken) }

        if (loginOutcome.isSuccess) {
            val loginResp = loginOutcome.getOrThrow()
            val errCode = extractErrorCode(loginResp)
            if (errCode == null) {
                // Refresh paired SesInfo/TokInfo after successful login (matches login.js lines 159-165).
                refreshSesTokInfo()
                return@withLock
            }
            // Only fall back to SCRAM when the router explicitly says /api/user/login isn't supported (100002).
            if (errCode == "100002") {
                val freshTok = refreshSesTokInfo() ?: fetchFreshToken()
                runCatching {
                    performScramLogin(effectiveUser, config.password, freshTok)
                }.onFailure { err ->
                    val code = (err as? HuaweiApiException)?.code
                    throw HuaweiApiException(code, "${err.message} [$diagPrefix, method=SCRAM_FALLBACK]")
                }
                return@withLock
            }
            throw HuaweiApiException(errCode, "${mapErrorMessage(errCode, loginResp)} [$diagPrefix, method=$methodLabel]")
        } else {
            // If /api/user/login returned HTTP 404/405, try SCRAM challenge_login.
            val freshTok = refreshSesTokInfo() ?: fetchFreshToken()
            val scramResult = runCatching {
                performScramLogin(effectiveUser, config.password, freshTok)
            }
            if (scramResult.isSuccess) {
                return@withLock
            }
            val orig = loginOutcome.exceptionOrNull()!!
            throw HuaweiApiException(null, "${orig.message} [$diagPrefix, method=${methodLabel}->SCRAM_ERR:${scramResult.exceptionOrNull()?.message}]")
        }
    }

    private fun buildStandardLoginXml(
        username: String,
        password: String,
        passwordType: String?,
        token: String
    ): String {
        return if (passwordType == "4") {
            val encodedPassword = HuaweiCrypto.encodePasswordType4(username, password, token)
            """<?xml version="1.0" encoding="UTF-8"?><request><Username>$username</Username><Password>$encodedPassword</Password><password_type>4</password_type></request>"""
        } else {
            // Match HuaweiManager login.js line 138 when password_type is empty/absent or != 4
            val encodedPassword = HuaweiCrypto.base64(password)
            """<?xml version="1.0" encoding="UTF-8"?><request><Username>$username</Username><Password>$encodedPassword</Password></request>"""
        }
    }

    private fun performScramLogin(username: String, password: String, token: String) {
        val firstNonce = HuaweiCrypto.generateClientNonce()
        val challengeBody =
            """<?xml version="1.0" encoding="UTF-8"?><request><username>$username</username><firstnonce>$firstNonce</firstnonce><mode>1</mode></request>"""
        val challengeResp = executePost("/api/user/challenge_login", challengeBody, token)
        val challengeErr = extractErrorCode(challengeResp)
        if (challengeErr != null) {
            throw HuaweiApiException(challengeErr, mapErrorMessage(challengeErr, challengeResp))
        }

        val salt = HuaweiBandUtils.extractXmlTag("salt", challengeResp)
            ?: throw HuaweiApiException("SCRAM_ERROR", "Risposta challenge_login senza salt.")
        val serverNonce = HuaweiBandUtils.extractXmlTag("servernonce", challengeResp)
            ?: throw HuaweiApiException("SCRAM_ERROR", "Risposta challenge_login senza servernonce.")
        val iterations = HuaweiBandUtils.extractXmlTag("iterations", challengeResp)?.toIntOrNull() ?: 100

        val clientProof = HuaweiCrypto.computeScramClientProof(
            password = password,
            saltHex = salt,
            iterations = iterations,
            firstNonce = firstNonce,
            serverNonce = serverNonce
        )

        val authToken = latestToken ?: token
        val authBody =
            """<?xml version="1.0" encoding="UTF-8"?><request><clientproof>$clientProof</clientproof><finalnonce>$serverNonce</finalnonce></request>"""
        val authResp = executePost("/api/user/authentication_login", authBody, authToken)
        val authErr = extractErrorCode(authResp)
        if (authErr != null) {
            throw HuaweiApiException(authErr, mapErrorMessage(authErr, authResp))
        }
        refreshSesTokInfo()
    }

    private suspend fun fetchStateLoginWithRetry(): String {
        var lastError: Throwable? = null
        val delays = longArrayOf(200L, 450L)
        for (attempt in 0..delays.size) {
            try {
                return executeGet("/api/user/state-login")
            } catch (t: IOException) {
                lastError = t
                if (attempt < delays.size) {
                    client.connectionPool.evictAll()
                    delay(delays[attempt])
                }
            }
        }
        throw lastError ?: IOException("Connessione al router non riuscita.")
    }

    private fun refreshSesTokInfo(trace: StringBuilder? = null): String? {
        val respPair = runCatching { executeGetWithHeaders("/api/webserver/SesTokInfo") }.getOrNull()
        if (respPair != null) {
            val (xml, headers) = respPair
            val setCookieHadSession = headers.values("Set-Cookie").any { it.contains("SessionID=") }
            val sesInfo = HuaweiBandUtils.extractXmlTag("SesInfo", xml)
            val tokInfo = HuaweiBandUtils.extractXmlTag("TokInfo", xml)

            val httpUrl = config.baseUrl.toHttpUrlOrNull()
            if (httpUrl != null && !sesInfo.isNullOrBlank() && !setCookieHadSession) {
                val sessionVal = sesInfo.removePrefix("SessionID=").substringBefore(';').trim()
                if (sessionVal.isNotEmpty()) {
                    cookieJar.ensureCookie(httpUrl, "SessionID", sessionVal)
                }
            }
            trace?.append("sesTok=ok(setCookie=$setCookieHadSession,ses=${!sesInfo.isNullOrBlank()},tok=${!tokInfo.isNullOrBlank()})")

            if (!tokInfo.isNullOrBlank()) {
                latestToken = tokInfo
                return tokInfo
            }
        } else {
            trace?.append("sesTok=fail")
        }

        val tokenXml = runCatching { executeGet("/api/webserver/token") }.getOrNull()
        val fallbackToken = tokenXml?.let { HuaweiBandUtils.extractXmlTag("token", it) }
        if (!fallbackToken.isNullOrBlank()) {
            trace?.append(",webTok=ok")
            latestToken = fallbackToken
            return fallbackToken
        }
        return null
    }

    private fun fetchFreshToken(trace: StringBuilder? = null): String {
        refreshSesTokInfo(trace)?.takeIf { it.isNotEmpty() }?.let { return it }

        // Fallback matching v5.0.min.js: read csrf_token from /html/home.html
        val html = runCatching { executeGet("/html/home.html") }.getOrNull().orEmpty()
        val htmlToken = HuaweiBandUtils.extractCsrfTokenFromHtml(html)
        if (!htmlToken.isNullOrEmpty()) {
            trace?.append(",htmlTok=ok")
            latestToken = htmlToken
            return htmlToken
        }

        return latestToken ?: ""
    }

    private fun executeGet(path: String): String = executeGetWithHeaders(path).first

    private fun executeGetWithHeaders(path: String): Pair<String, okhttp3.Headers> {
        val url = buildUrl(path)
        val request = Request.Builder()
            .url(url)
            .get()
            .header("X-Requested-With", "XMLHttpRequest")
            .header("Content-Type", "application/json; charset=UTF-8")
            .build()

        client.newCall(request).execute().use { resp ->
            captureTokenHeaders(resp.headers)
            if (!resp.isSuccessful) {
                throw IOException("HTTP ${resp.code} su $path")
            }
            return (resp.body?.string().orEmpty()) to resp.headers
        }
    }

    private fun executePost(path: String, xmlBody: String, token: String): String {
        val url = buildUrl(path)
        val mediaType = if (path == "/api/net/net-mode") jsonXmlMediaType else xmlMediaType
        val builder = Request.Builder()
            .url(url)
            .post(xmlBody.toRequestBody(mediaType))
            .header("X-Requested-With", "XMLHttpRequest")

        if (token.isNotEmpty()) {
            builder.header("__RequestVerificationToken", token)
        }

        client.newCall(builder.build()).execute().use { resp ->
            captureTokenHeaders(resp.headers)
            if (!resp.isSuccessful) {
                throw IOException("HTTP ${resp.code} su $path")
            }
            return resp.body?.string().orEmpty()
        }
    }

    private fun captureTokenHeaders(headers: okhttp3.Headers) {
        val rotated = headers["__RequestVerificationTokenone"]
            ?: headers["__RequestVerificationToken"]
        if (!rotated.isNullOrBlank()) {
            latestToken = rotated.substringBefore('#').trim()
        }
    }

    private fun buildUrl(path: String): String {
        val base = config.baseUrl.trimEnd('/')
        val cleanPath = if (path.startsWith("/")) path else "/$path"
        return "$base$cleanPath"
    }

    private fun extractErrorCode(xml: String): String? {
        if (!xml.contains("<error>")) return null
        return HuaweiBandUtils.extractXmlTag("code", xml) ?: "UNKNOWN"
    }

    private fun isSessionError(code: String): Boolean =
        code == "125002" || code == "125003" || code == "100003"

    private fun mapErrorMessage(code: String, rawXml: String): String {
        val rawMsg = HuaweiBandUtils.extractXmlTag("message", rawXml).orEmpty()
        return when (code) {
            "108006" -> "Username o password del router errati (108006)."
            "108007" -> "Troppi tentativi di login falliti: attendi 2 minuti prima di riprovare (108007)."
            "108003" -> "Utente già connesso da un'altra sessione (108003)."
            "125002", "125003" -> "Sessione o token CSRF scaduto ($code). Riprova."
            "100003" -> "Accesso non autorizzato ($code). Verifica le credenziali."
            "100005" -> "Formato richiesta non valido o banda non supportata dal router (100005)."
            else -> "Errore router Huawei ($code)${if (rawMsg.isNotEmpty()) ": $rawMsg" else ""}"
        }
    }

    companion object {
        fun normalizeBaseUrl(raw: String): String {
            val trimmed = raw.trim().trimEnd('/')
            if (trimmed.isEmpty()) return "http://192.168.8.1"
            return if (trimmed.startsWith("http://") || trimmed.startsWith("https://")) {
                trimmed
            } else {
                "http://$trimmed"
            }
        }
    }
}
