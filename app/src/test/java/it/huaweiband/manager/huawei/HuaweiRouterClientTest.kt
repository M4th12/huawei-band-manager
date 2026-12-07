package it.huaweiband.manager.huawei

import kotlinx.coroutines.test.runTest
import okhttp3.mockwebserver.Dispatcher
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.RecordedRequest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

class HuaweiRouterClientTest {
    private lateinit var server: MockWebServer

    @Before
    fun setUp() {
        server = MockWebServer()
        server.start()
    }

    @After
    fun tearDown() {
        server.shutdown()
    }

    @Test
    fun loginFetchAndApplyBandWithMainBand() = runTest {
        var loggedIn = false
        val postedBodies = mutableListOf<String>()
        val postedTokens = mutableListOf<String?>()

        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                return when (request.path) {
                    "/api/webserver/SesTokInfo" -> MockResponse()
                        .setBody("<response><SesInfo>SessionID=abc123</SesInfo><TokInfo>tok_init</TokInfo></response>")
                    "/api/user/state-login" -> {
                        val state = if (loggedIn) "0" else "-1"
                        MockResponse().setBody("<response><State>$state</State><password_type>4</password_type></response>")
                    }
                    "/api/user/login" -> {
                        loggedIn = true
                        MockResponse()
                            .addHeader("__RequestVerificationToken", "tok_after_login")
                            .setBody("<response>OK</response>")
                    }
                    "/api/device/signal" -> MockResponse().setBody(
                        "<response><rsrp>-92dBm</rsrp><rsrq>-8dB</rsrq><sinr>15dB</sinr><rssi>-65dBm</rssi><band>3</band><dlbandwidth>20MHz</dlbandwidth><ulbandwidth>20MHz</ulbandwidth><cell_id>1715004</cell_id><plmn>22201</plmn></response>"
                    )
                    "/api/net/net-mode" -> {
                        if (request.method == "POST") {
                            postedBodies.add(request.body.readUtf8())
                            postedTokens.add(request.getHeader("__RequestVerificationToken"))
                            MockResponse().setBody("<response>OK</response>")
                        } else {
                            MockResponse().setBody("<response><NetworkMode>00</NetworkMode><LTEBand>80005</LTEBand></response>")
                        }
                    }
                    "/api/monitoring/status" -> MockResponse().setBody("<response><CurrentNetworkTypeEx>1011</CurrentNetworkTypeEx></response>")
                    "/api/device/antenna_type" -> MockResponse().setBody("<response><antenna1type>1</antenna1type><antenna2type>0</antenna2type></response>")
                    else -> MockResponse().setResponseCode(404)
                }
            }
        }

        val client = HuaweiRouterClient()
        client.updateConfig(
            RouterConfig(
                baseUrl = server.url("/").toString(),
                username = "admin",
                password = "secret"
            )
        )

        val snap = client.fetchSnapshot().getOrThrow()
        assertEquals("-92dBm", snap.rsrp)
        assertEquals(true, snap.is4GPlus)
        assertEquals("EXT", snap.antenna1)
        assertEquals("INT", snap.antenna2)
        assertEquals(listOf(1, 3, 20), snap.allowedBands)
        assertEquals("6699", snap.enbId)

        val plan = client.applyBandSelection("3m+1+7", force4G = true).getOrThrow()
        assertEquals("3m+1+7", plan.normalizedExpression)
        assertEquals(2, postedBodies.size)
        assertTrue(postedBodies[0].contains("<NetworkMode>03</NetworkMode>"))
        assertTrue(postedBodies[0].contains("<LTEBand>4</LTEBand>"))
        assertTrue(postedBodies[1].contains("<LTEBand>45</LTEBand>"))
        assertEquals(listOf("tok_init", "tok_init"), postedTokens)
    }

    @Test
    fun fallsBackToScramWhenLoginEndpointRejectsWith100002() = runTest {
        var authenticated = false
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                return when (request.path) {
                    "/api/webserver/SesTokInfo" -> MockResponse()
                        .setBody("<response><SesInfo>SessionID=scram1</SesInfo><TokInfo>tok_s1</TokInfo></response>")
                    "/api/user/state-login" -> {
                        val state = if (authenticated) "0" else "-1"
                        MockResponse().setBody("<response><State>$state</State><password_type>4</password_type></response>")
                    }
                    "/api/user/login" -> MockResponse()
                        .setBody("<error><code>100002</code><message>No support</message></error>")
                    "/api/user/challenge_login" -> MockResponse()
                        .addHeader("__RequestVerificationToken", "tok_s2")
                        .setBody("<response><salt>0102030405060708090a0b0c0d0e0f10</salt><servernonce>servernonce123</servernonce><iterations>100</iterations></response>")
                    "/api/user/authentication_login" -> {
                        val body = request.body.readUtf8()
                        assertTrue(body.contains("<clientproof>"))
                        assertTrue(body.contains("<finalnonce>servernonce123</finalnonce>"))
                        authenticated = true
                        MockResponse().setBody("<response>OK</response>")
                    }
                    else -> MockResponse().setResponseCode(404)
                }
            }
        }

        val client = HuaweiRouterClient()
        client.updateConfig(
            RouterConfig(
                baseUrl = server.url("/").toString(),
                username = "",
                password = "myPassword"
            )
        )

        val result = client.testConnectionAndLogin()
        assertTrue(result.isSuccess)
    }

    @Test
    fun supportsEmptyPasswordTypeWithWebserverTokenAndSyncsSessionId() = runTest {
        var loggedIn = false
        var seenCookieOnLogin: String? = null
        var seenBodyOnLogin: String? = null

        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                return when (request.path) {
                    "/html/home.html" -> MockResponse()
                        .addHeader("Set-Cookie", "SessionID=stale_cookie; Path=/")
                        .setBody("<html></html>")
                    "/api/user/state-login" -> {
                        val state = if (loggedIn) "0" else "-1"
                        MockResponse().setBody("<response><State>$state</State><password_type></password_type></response>")
                    }
                    "/api/webserver/SesTokInfo" -> MockResponse()
                        .setBody("<response><SesInfo>SessionID=fresh_paired_session</SesInfo><TokInfo></TokInfo></response>")
                    "/api/webserver/token" -> MockResponse()
                        .setBody("<response><token>fallback_tok_99</token></response>")
                    "/api/user/login" -> {
                        seenCookieOnLogin = request.getHeader("Cookie")
                        seenBodyOnLogin = request.body.readUtf8()
                        assertEquals("fallback_tok_99", request.getHeader("__RequestVerificationToken"))
                        loggedIn = true
                        MockResponse().setBody("<response>OK</response>")
                    }
                    else -> MockResponse().setResponseCode(404)
                }
            }
        }

        val client = HuaweiRouterClient()
        client.updateConfig(
            RouterConfig(
                baseUrl = server.url("/").toString(),
                username = "admin",
                password = "secret"
            )
        )

        val result = client.testConnectionAndLogin()
        assertTrue(result.isSuccess)
        assertTrue(seenCookieOnLogin?.contains("SessionID=fresh_paired_session") == true)
        assertTrue(seenBodyOnLogin?.contains("<password_type>") == false)
    }

    @Test
    fun doesNotSendBase64LoginWhenStateLoginFailsTransiently() = runTest {
        var loginCalled = false
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                return when (request.path) {
                    "/html/home.html" -> MockResponse().setBody("<html><meta name=\"csrf_token\" content=\"t1\"></html>")
                    "/api/user/state-login" -> MockResponse().setResponseCode(503)
                    "/api/user/login" -> {
                        loginCalled = true
                        MockResponse().setBody("<error><code>108006</code></error>")
                    }
                    else -> MockResponse().setResponseCode(404)
                }
            }
        }

        val client = HuaweiRouterClient()
        client.updateConfig(
            RouterConfig(
                baseUrl = server.url("/").toString(),
                username = "admin",
                password = "secret"
            )
        )

        val result = client.fetchSnapshot()
        assertTrue(result.isFailure)
        assertTrue(!loginCalled)
    }

    @Test
    fun fetchesTrafficPlmnAndSupportsNetworkModeAndReboot() = runTest {
        val postedPaths = mutableListOf<Pair<String, String>>()
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                return when (request.path) {
                    "/api/webserver/SesTokInfo" -> MockResponse()
                        .setBody("<response><SesInfo>SessionID=s1</SesInfo><TokInfo>tok1</TokInfo></response>")
                    "/api/user/state-login" -> MockResponse()
                        .setBody("<response><State>0</State></response>")
                    "/api/device/signal" -> MockResponse().setBody(
                        "<response><rsrp>-85dBm</rsrp><rsrq>-7dB</rsrq><sinr>18dB</sinr><rssi>-61dBm</rssi><band>7</band><pci>212</pci><dlbandwidth>20MHz</dlbandwidth><ulbandwidth>20MHz</ulbandwidth><cell_id>1715004</cell_id><plmn>22288</plmn></response>"
                    )
                    "/api/monitoring/status" -> MockResponse()
                        .setBody("<response><ConnectionStatus>901</ConnectionStatus><CurrentNetworkTypeEx>1011</CurrentNetworkTypeEx></response>")
                    "/api/monitoring/traffic-statistics" -> MockResponse().setBody(
                        "<response><CurrentConnectTime>3665</CurrentConnectTime><CurrentDownloadRate>2500000</CurrentDownloadRate><CurrentUploadRate>500000</CurrentUploadRate><CurrentDownload>104857600</CurrentDownload><CurrentUpload>10485760</CurrentUpload><TotalDownload>2147483648</TotalDownload><TotalUpload>536870912</TotalUpload></response>"
                    )
                    "/api/net/current-plmn" -> MockResponse()
                        .setBody("<response><FullName>WINDTRE</FullName><ShortName>W3</ShortName><Rat>7</Rat></response>")
                    "/api/net/net-mode-list" -> MockResponse()
                        .setBody("<response><AccessList><Access>00</Access><Access>03</Access><Access>02</Access></AccessList></response>")
                    "/api/net/net-mode" -> {
                        if (request.method == "POST") {
                            postedPaths.add("/api/net/net-mode" to request.body.readUtf8())
                            MockResponse().setBody("<response>OK</response>")
                        } else {
                            MockResponse().setBody("<response><NetworkMode>00</NetworkMode><LTEBand>45</LTEBand></response>")
                        }
                    }
                    "/api/device/control" -> {
                        postedPaths.add("/api/device/control" to request.body.readUtf8())
                        MockResponse().setBody("<response>OK</response>")
                    }
                    else -> MockResponse().setResponseCode(404)
                }
            }
        }

        val client = HuaweiRouterClient()
        client.updateConfig(RouterConfig(baseUrl = server.url("/").toString(), password = "secret"))

        val snap = client.fetchSnapshot().getOrThrow()
        assertEquals("WINDTRE", snap.operatorName)
        assertEquals("Connesso", snap.connectionStatus)
        assertEquals("212", snap.pci)
        assertEquals(3665L, snap.connectTimeSeconds)
        assertEquals(2_500_000L, snap.dlRateBytesPerSec)
        assertEquals(listOf("00", "03", "02"), snap.supportedNetworkModes.map { it.code })

        assertTrue(client.setNetworkMode("03").isSuccess)
        assertTrue(client.rebootRouter().isSuccess)
        assertEquals("/api/net/net-mode", postedPaths[0].first)
        assertTrue(postedPaths[0].second.contains("<NetworkMode>03</NetworkMode>"))
        assertTrue(postedPaths[0].second.contains("<LTEBand>45</LTEBand>"))
        assertEquals("/api/device/control", postedPaths[1].first)
        assertTrue(postedPaths[1].second.contains("<Control>1</Control>"))
    }
}
