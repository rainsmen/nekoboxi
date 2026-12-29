package io.nekohasekai.sagernet.group

import io.nekohasekai.sagernet.IPv6Mode
import io.nekohasekai.sagernet.SagerNet
import io.nekohasekai.sagernet.database.ProxyGroup
import io.nekohasekai.sagernet.database.SubscriptionBean
import io.nekohasekai.sagernet.fmt.AbstractBean
import io.nekohasekai.sagernet.fmt.FixtureProcess
import io.nekohasekai.sagernet.fmt.QuietSagerNet
import io.nekohasekai.sagernet.fmt.trojan.TrojanBean
import io.nekohasekai.sagernet.fmt.v2ray.VMessBean
import io.nekohasekai.sagernet.fmt.tuic.*
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.net.InetAddress

@RunWith(RobolectricTestRunner::class)
@Config(application = SagerNet::class, sdk = [29], shadows = [QuietSagerNet::class, FixtureProcess::class, io.nekohasekai.sagernet.bg.QuietNativeLog::class])
class GroupUpdaterAddressSelectionTest {

    private class TestUpdater : GroupUpdater() {
        override suspend fun doUpdate(
            proxyGroup: ProxyGroup,
            subscription: SubscriptionBean,
            userInterface: io.nekohasekai.sagernet.database.GroupManager.Interface?,
            byUser: Boolean,
        ) = Unit

        fun rewrite(bean: AbstractBean, addresses: List<InetAddress>, ipv6Mode: Int) {
            rewriteAddress(bean, addresses, ipv6Mode)
        }
    }

    private val ipv4 = InetAddress.getByAddress("node.example", byteArrayOf(203.toByte(), 0, 113, 5))
    private val ipv6 = InetAddress.getByAddress(
        "node.example",
        byteArrayOf(0x20, 0x01, 0x0d, 0xb8.toByte(), 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 1),
    )

    @Test fun selectResolvedAddressRespectsAllIPv6ModesRegardlessOfInputOrder() {
        for (input in listOf(listOf(ipv4, ipv6), listOf(ipv6, ipv4))) {
            assertEquals(ipv4, GroupUpdater.selectResolvedAddress(input, IPv6Mode.DISABLE))
            assertEquals(ipv4, GroupUpdater.selectResolvedAddress(input, IPv6Mode.ENABLE))
            assertEquals(ipv6, GroupUpdater.selectResolvedAddress(input, IPv6Mode.PREFER))
            assertEquals(ipv6, GroupUpdater.selectResolvedAddress(input, IPv6Mode.ONLY))
        }
    }

    @Test fun singleFamilyFallbackAndStrictFilteringBehaveAsSpecified() {
        assertNull(GroupUpdater.selectResolvedAddress(listOf(ipv4), IPv6Mode.ONLY))
        assertEquals(ipv4, GroupUpdater.selectResolvedAddress(listOf(ipv4), IPv6Mode.PREFER))

        assertNull(GroupUpdater.selectResolvedAddress(listOf(ipv6), IPv6Mode.DISABLE))
        assertEquals(ipv6, GroupUpdater.selectResolvedAddress(listOf(ipv6), IPv6Mode.ENABLE))
    }

    @Test fun rewriteAddressBackfillsSniAndLeavesBeanUntouchedWhenFilteredOut() {
        val updater = TestUpdater()

        val preferV6Bean = TrojanBean().apply {
            initializeDefaultValues()
            serverAddress = "edge.example"
            sni = ""
        }
        updater.rewrite(preferV6Bean, listOf(ipv4, ipv6), IPv6Mode.PREFER)
        assertEquals(ipv6.hostAddress, preferV6Bean.serverAddress)
        assertEquals("edge.example", preferV6Bean.sni)

        val enableV4Bean = VMessBean().apply {
            initializeDefaultValues()
            serverAddress = "edge.example"
            security = "tls"
            sni = ""
        }
        updater.rewrite(enableV4Bean, listOf(ipv6, ipv4), IPv6Mode.ENABLE)
        assertEquals(ipv4.hostAddress, enableV4Bean.serverAddress)
        assertEquals("edge.example", enableV4Bean.sni)

        val onlyV6WithV4Only = TrojanBean().apply {
            initializeDefaultValues()
            serverAddress = "edge.example"
            sni = ""
        }
        updater.rewrite(onlyV6WithV4Only, listOf(ipv4), IPv6Mode.ONLY)
        assertEquals("edge.example", onlyV6WithV4Only.serverAddress)
        assertEquals("", onlyV6WithV4Only.sni)
    }

    @Test fun tuicKeepsCertificateNameAcrossAddressRewrites() = runBlocking {
        val updater = TestUpdater()
        val id = "00000000-0000-4000-8000-000000000001"
        val link = parseTuic("tuic://$id:password@edge.example:443").apply { initializeDefaultValues() }
        val clash = RawUpdater.parseRaw("""
            proxies:
              - {name: example, type: tuic, server: edge.example, port: 443, uuid: "$id", password: password}
        """.trimIndent())!!.single() as TuicBean
        for ((bean, address) in listOf(link to ipv4, clash to ipv6)) {
            updater.rewrite(bean, listOf(address), IPv6Mode.ENABLE)
            val outbound = buildSingBoxOutboundTuicBean(bean, false)
            assertEquals(address.hostAddress, outbound.server)
            assertEquals("edge.example", outbound.tls!!.server_name)
        }
        val explicit = parseTuic("tuic://$id:p@edge.example:443?sni=cert.example&disable_sni=1")
            .apply { initializeDefaultValues() }
        updater.rewrite(explicit, listOf(ipv4), IPv6Mode.ONLY)
        assertEquals("edge.example", explicit.serverAddress)
        updater.rewrite(explicit, listOf(ipv4), IPv6Mode.DISABLE)
        assertEquals("cert.example", explicit.sni)
        assertTrue(explicit.disableSNI)
    }

    @Test fun onlyPendingLookupsCountAndConcurrentCompletionsAreAtomic() {
        fun node(address: String) = TrojanBean().apply { initializeDefaultValues(); serverAddress = address }
        val skipped = List(8) { node("192.0.2.$it") } +
            io.nekohasekai.sagernet.fmt.naive.NaiveBean().apply { initializeDefaultValues(); serverAddress = "skip.example" }
        assertTrue(GroupUpdater.lookupCandidates(skipped).isEmpty())
        val pending = GroupUpdater.lookupCandidates(skipped + listOf(node("a.example"), node("b.example")))
        assertEquals(listOf("a.example", "b.example"), pending.map { it.serverAddress })
        val counter = GroupUpdater.Progress(10000)
        List(5) { kotlin.concurrent.thread { repeat(2000) { counter.advance() } } }.forEach { it.join() }
        assertEquals(counter.max, counter.progress)
    }
}
