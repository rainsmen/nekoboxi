package io.nekohasekai.sagernet.fmt

import io.nekohasekai.sagernet.Key
import io.nekohasekai.sagernet.NaiveCorePriority
import io.nekohasekai.sagernet.SagerNet
import io.nekohasekai.sagernet.database.DataStore
import io.nekohasekai.sagernet.database.ProxyEntity
import io.nekohasekai.sagernet.database.ProxyGroup
import io.nekohasekai.sagernet.database.SagerDatabase
import io.nekohasekai.sagernet.fmt.internal.ChainBean
import io.nekohasekai.sagernet.fmt.naive.NaiveBean
import io.nekohasekai.sagernet.fmt.naive.buildNaiveConfig
import io.nekohasekai.sagernet.fmt.naive.buildSingBoxOutboundNaiveBean
import io.nekohasekai.sagernet.fmt.naive.shouldUseNativeNaive
import io.nekohasekai.sagernet.fmt.naive.toUri
import io.nekohasekai.sagernet.fmt.socks.SOCKSBean
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.SQLiteMode
import java.net.ServerSocket

@RunWith(RobolectricTestRunner::class)
@Config(application = SagerNet::class, sdk = [29], shadows = [QuietSagerNet::class, FixtureProcess::class])
@SQLiteMode(SQLiteMode.Mode.NATIVE)
class NaiveMappingTest {
    @Test fun headerValidationPreservesDuplicatesAndNeverPrintsInvalidValues() {
        val parsed = io.nekohasekai.sagernet.fmt.naive.parseNaiveHeaders("X-Test: one:two\r\nX-Test: three\n")
        assertEquals(listOf("X-Test" to "one:two", "X-Test" to "three"), parsed)
        for (bad in listOf("secret.example", "Bad Name: secret", "X: secret\rbroken", "X: secret\u0000")) {
            val error = assertThrows(io.nekohasekai.sagernet.database.DataValidationException::class.java) {
                io.nekohasekai.sagernet.fmt.naive.parseNaiveHeaders(bad)
            }
            assertFalse(error.message.orEmpty().contains("secret"))
        }
    }

    @Test fun legacyMissingColonLinesBuildPluginConfigWithoutRewritingTheSavedBean() {
        DataStore.logLevel = 0
        val bean = NaiveBean().apply {
            initializeDefaultValues(); serverAddress = "proxy.example"; serverPort = 443
            finalAddress = "127.0.0.1"; finalPort = 45678
            extraHeaders = "legacy.example\nX-Test: a+b%0A\r\nX-Test: keep:colon"
        }
        val saved = bean.extraHeaders
        var warnings = emptyList<Int>()
        val config = JSONObject(bean.buildNaiveConfig(45679) { warnings = it })
        assertEquals(listOf(1), warnings)
        assertEquals("X-Test: a+b%0A\r\nX-Test: keep:colon", config.getString("extra-headers"))
        assertEquals(saved, bean.extraHeaders)
        assertEquals("", bean.sni)
        bean.extraHeaders = "legacy.example"
        assertFalse(JSONObject(bean.buildNaiveConfig(45679)).has("extra-headers"))
        assertThrows(io.nekohasekai.sagernet.database.DataValidationException::class.java) {
            io.nekohasekai.sagernet.fmt.naive.parseNaiveHeaders(bean.extraHeaders)
        }
    }

    @Test fun standardLinksDecodeHeaderValuesExactlyOnce() {
        val original = NaiveBean().apply {
            initializeDefaultValues(); serverAddress = "proxy.example"; serverPort = 443
            finalAddress = serverAddress; finalPort = serverPort
            extraHeaders = "X-Test: a+b%0A%25\nX-Second: colon:value"
        }
        val parsed = io.nekohasekai.sagernet.fmt.naive.parseNaive(original.toUri())
        assertEquals(original.extraHeaders, parsed.extraHeaders)
        assertEquals(2, io.nekohasekai.sagernet.fmt.naive.parseNaiveHeaders(parsed.extraHeaders).size)
    }

    @Test fun legacyCompatibilityStillRejectsControlsAndMalformedNamedHeaders() {
        for (header in listOf("legacy.example\r", "Bad Name: value", "X-Test: value\u0000", "\u000b")) {
            assertThrows(io.nekohasekai.sagernet.database.DataValidationException::class.java) {
                io.nekohasekai.sagernet.fmt.naive.readNaiveHeaders(header, allowLegacyLines = true)
            }
        }
    }

    @Test fun invalidUriDoesNotIncludeCredentialsInTheError() {
        val error = assertThrows(IllegalStateException::class.java) {
            io.nekohasekai.sagernet.fmt.naive.parseNaive("naive+https://secret-user:secret-password@[]")
        }
        assertFalse(error.message.orEmpty().contains("secret"))
    }

    @Test fun everyUpstreamUsesTheLocalMappingWhileKeepingItsTlsIdentity() {
        DataStore.logLevel = 0
        for ((host, sni, normalized) in listOf(
            Triple("proxy.example", "", "proxy.example"),
            Triple("192.0.2.10", "", "192.0.2.10"),
            Triple("2001:0db8:0000:0000:0000:0000:0000:0010", "", "2001:db8::10"),
            Triple("192.0.2.10", "proxy.example", "proxy.example"),
            Triple("2001:db8::10", "proxy.example", "proxy.example"))) {
            val bean = NaiveBean().apply {
                initializeDefaultValues(); proto = "https"; serverAddress = host; serverPort = 443
                this.sni = sni; finalAddress = "127.0.0.1"; finalPort = 45678
            }
            val config = JSONObject(bean.buildNaiveConfig(45679))
            assertEquals("MAP $normalized 127.0.0.1", config.getString("host-resolver-rules"))
            val urlHost = if (':' in normalized) "[$normalized]" else normalized
            assertTrue(config.getString("proxy").startsWith("https://$urlHost:45678"))
            assertEquals("127.0.0.1", bean.finalAddress)
            assertEquals(45678, bean.finalPort)
        }
    }

    @Test fun naiveCorePriorityRespectsChoiceAndFallbacks() {
        assertTrue(shouldUseNativeNaive(NaiveCorePriority.SING_BOX_FIRST, { true }, { true }))
        assertTrue(shouldUseNativeNaive(NaiveCorePriority.SING_BOX_FIRST, { true }, { false }))
        assertFalse(shouldUseNativeNaive(NaiveCorePriority.SING_BOX_FIRST, { false }, { true }))
        assertFalse(shouldUseNativeNaive(NaiveCorePriority.SING_BOX_FIRST, { false }, { false }))

        assertFalse(shouldUseNativeNaive(NaiveCorePriority.EXTERNAL_FIRST, { true }, { true }))
        assertFalse(shouldUseNativeNaive(NaiveCorePriority.EXTERNAL_FIRST, { false }, { true }))
        assertTrue(shouldUseNativeNaive(NaiveCorePriority.EXTERNAL_FIRST, { true }, { false }))
        assertFalse(shouldUseNativeNaive(NaiveCorePriority.EXTERNAL_FIRST, { false }, { false }))
    }

    @Test fun buildSingBoxOutboundNaiveBeanIncludesQuicUotAndHeaders() {
        val bean = NaiveBean().apply {
            initializeDefaultValues()
            proto = "quic"
            serverAddress = "edge.example"
            serverPort = 8443
            username = "u"
            password = "p"
            sni = "sni.example"
            certificates = "-----BEGIN CERTIFICATE-----\nAAA\n-----END CERTIFICATE-----"
            extraHeaders = "legacy-line\nX-One: v1\nX-One: v2"
            insecureConcurrency = 2
            sUoT = true
        }
        val map = buildSingBoxOutboundNaiveBean(bean).asMap()
        assertEquals("naive", map["type"])
        assertEquals("edge.example", map["server"])
        assertEquals(8443L, map["server_port"])
        assertEquals(true, map["quic"])
        assertFalse(map.containsKey("stream_receive_window"))
        assertEquals(2L, map["insecure_concurrency"])
        val uot = map["udp_over_tcp"] as Map<*, *>
        assertEquals(true, uot["enabled"])
        val headers = map["extra_headers"] as Map<*, *>
        assertEquals(listOf("v1", "v2"), headers["X-One"])
        val tls = map["tls"] as Map<*, *>
        assertEquals(true, tls["enabled"])
        assertEquals("sni.example", tls["server_name"])
        assertTrue((tls["certificate"] as String).contains("BEGIN CERTIFICATE"))
    }

    @Test fun buildSingBoxOutboundNaiveBeanLimitsHttp2ReceiveWindow() {
        val bean = NaiveBean().apply {
            initializeDefaultValues()
            proto = "https"
            serverAddress = "edge.example"
            serverPort = 443
        }
        val map = buildSingBoxOutboundNaiveBean(bean).asMap()
        assertEquals("naive", map["type"])
        assertFalse(map.containsKey("quic"))
        assertEquals("16m", map["stream_receive_window"])
    }

    private fun prepareExportDatabase() {
        DataStore.serviceMode = Key.MODE_PROXY
        DataStore.rulesFirstCreate = true
        DataStore.enableClashAPI = false
        DataStore.allowAccess = false
        DataStore.enableFakeDns = false
        DataStore.naiveCorePriority = NaiveCorePriority.EXTERNAL_FIRST
        DataStore.mixedPort = ServerSocket(0).use { it.localPort }
        val db = SagerDatabase.instance
        db.clearAllTables()
        db.groupDao().insert(listOf(ProxyGroup(id = 1, name = "export")))
    }

    private fun parseExportSections(exported: String): List<JSONObject> =
        exported.split("\n\n")
            .map { it.trim() }
            .filter { it.startsWith("{") }
            .map { JSONObject(it) }

    @Test fun exportConfigIncludesExternalNaivePluginConfigForSingleChainAndCert() {
        prepareExportDatabase()
        val pem = "-----BEGIN CERTIFICATE-----\nMIIBTESTCERT\n-----END CERTIFICATE-----"
        val naiveEntity = ProxyEntity(id = 10, groupId = 1).apply {
            putBean(NaiveBean().apply {
                initializeDefaultValues()
                name = "naive-ext"
                serverAddress = "edge.example"
                serverPort = 443
                sni = "sni.example"
                username = "u"
                password = "p"
                certificates = pem
            })
        }
        val hopEntity = ProxyEntity(id = 11, groupId = 1).apply {
            putBean(SOCKSBean().apply {
                initializeDefaultValues()
                name = "front-socks"
                serverAddress = "198.51.100.10"
                serverPort = 1080
            })
        }
        val chainEntity = ProxyEntity(id = 12, groupId = 1).apply {
            putBean(ChainBean().apply {
                initializeDefaultValues()
                name = "naive-chain"
                proxies = listOf(11L, 10L)
            })
        }
        SagerDatabase.proxyDao.insert(listOf(naiveEntity, hopEntity, chainEntity))
        assertTrue(naiveEntity.needExternal())

        val (singleText, singleName) = naiveEntity.exportConfig()
        assertEquals("profiles.txt", singleName)
        val singleSections = parseExportSections(singleText)
        assertEquals(2, singleSections.size)
        val singleBox = singleSections[0]
        val singleNaive = singleSections[1]
        val socksOut = (0 until singleBox.getJSONArray("outbounds").length())
            .map { singleBox.getJSONArray("outbounds").getJSONObject(it) }
            .single { it.optString("type") == "socks" }
        val localPort = socksOut.getInt("server_port")
        val mappingIn = (0 until singleBox.getJSONArray("inbounds").length())
            .map { singleBox.getJSONArray("inbounds").getJSONObject(it) }
            .single { it.optString("type") == "direct" }
        val mappingPort = mappingIn.getInt("listen_port")
        assertEquals("socks://127.0.0.1:$localPort", singleNaive.getString("listen"))
        assertEquals("MAP sni.example 127.0.0.1", singleNaive.getString("host-resolver-rules"))
        assertTrue(singleNaive.getString("proxy").contains("sni.example:$mappingPort"))
        assertTrue(singleText.contains("SSL_CERT_FILE"))
        assertTrue(singleText.contains(pem))

        val (chainText, chainName) = chainEntity.exportConfig()
        assertEquals("profiles.txt", chainName)
        val chainSections = parseExportSections(chainText)
        assertEquals(2, chainSections.size)
        val chainNaive = chainSections[1]
        assertTrue(chainNaive.getString("listen").startsWith("socks://127.0.0.1:"))
        assertEquals("MAP sni.example 127.0.0.1", chainNaive.getString("host-resolver-rules"))
    }
}
