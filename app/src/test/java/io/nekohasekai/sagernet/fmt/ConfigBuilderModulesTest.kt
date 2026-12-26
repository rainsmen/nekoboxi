package io.nekohasekai.sagernet.fmt

import io.nekohasekai.sagernet.IPv6Mode
import io.nekohasekai.sagernet.SagerNet
import io.nekohasekai.sagernet.database.DataValidationException
import io.nekohasekai.sagernet.database.ProxyEntity
import io.nekohasekai.sagernet.database.ProxyGroup
import io.nekohasekai.sagernet.fmt.internal.ChainBean
import io.nekohasekai.sagernet.fmt.socks.SOCKSBean
import moe.matsuri.nb4a.SingBoxOptions.DNSRule_DefaultOptions
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(application = SagerNet::class, sdk = [29], shadows = [QuietSagerNet::class, FixtureProcess::class])
class ConfigBuilderModulesTest {

    private fun socksEntity(id: Long, groupId: Long = 1L): ProxyEntity {
        return ProxyEntity(id = id, groupId = groupId).apply {
            putBean(SOCKSBean().apply {
                initializeDefaultValues()
                name = "node-$id"
            })
        }
    }

    private fun chainEntity(id: Long, vararg proxies: Long, groupId: Long = 1L): ProxyEntity {
        return ProxyEntity(id = id, groupId = groupId).apply {
            putBean(ChainBean().apply {
                initializeDefaultValues()
                name = "chain-$id"
                this.proxies = proxies.toList()
            })
        }
    }

    @Test fun dnsDomainStrategyAndExcludedQueryTypeRespectAllIPv6Modes() {
        assertEquals("", genDomainStrategy(IPv6Mode.DISABLE, noAsIs = false))
        assertEquals("ipv4_only", genDomainStrategy(IPv6Mode.DISABLE, noAsIs = true))
        assertEquals("prefer_ipv4", genDomainStrategy(IPv6Mode.ENABLE, noAsIs = true))
        assertEquals("prefer_ipv6", genDomainStrategy(IPv6Mode.PREFER, noAsIs = true))
        assertEquals("ipv6_only", genDomainStrategy(IPv6Mode.ONLY, noAsIs = true))

        assertEquals("ipv4_only", autoDnsDomainStrategy(IPv6Mode.DISABLE, ""))
        assertEquals("prefer_ipv4", autoDnsDomainStrategy(IPv6Mode.ENABLE, ""))
        assertEquals("prefer_ipv6", autoDnsDomainStrategy(IPv6Mode.PREFER, ""))
        assertEquals("ipv6_only", autoDnsDomainStrategy(IPv6Mode.ONLY, ""))
        assertEquals("ipv6_only", autoDnsDomainStrategy(IPv6Mode.DISABLE, "ipv6_only"))

        assertEquals("AAAA", excludedQueryType(IPv6Mode.PREFER, "dns-fake"))
        assertEquals("AAAA", excludedQueryType(IPv6Mode.DISABLE, "dns-remote") { "" })
        assertNull(excludedQueryType(IPv6Mode.ENABLE, "dns-remote") { "" })
        assertNull(excludedQueryType(IPv6Mode.PREFER, "dns-remote") { "" })
        assertEquals("A", excludedQueryType(IPv6Mode.ONLY, "dns-remote") { "" })
        assertEquals("AAAA", excludedQueryType(IPv6Mode.ONLY, "dns-remote") { "ipv4_only" })

        val rules = dnsRouteRules(IPv6Mode.ONLY, "dns-remote", { "" }) {
            DNSRule_DefaultOptions().apply { disable_cache = true }
        }
        assertEquals(2, rules.size)
        assertEquals(listOf("A"), rules[0].query_type)
        assertEquals("predefined", rules[0].action)
        assertEquals("NOERROR", rules[0].rcode)
        assertNull(rules[0].disable_cache)
        assertEquals("dns-remote", rules[1].server)
        assertEquals(true, rules[1].disable_cache)
    }

    @Test fun chainBudgetResolverHandlesHopsFrontLandingCyclesEmptyAndBudget() {
        val entities = linkedMapOf(
            1L to socksEntity(1L),
            2L to socksEntity(2L),
            3L to socksEntity(3L),
            4L to socksEntity(4L),
            10L to chainEntity(10L, 1L, 2L),
            11L to chainEntity(11L),
        )
        val group = ProxyGroup(id = 1L, name = "g", frontProxy = 3L, landingProxy = 4L)
        val resolver = ChainBudgetResolver(
            groupLookup = { if (it == 1L) group else null },
            proxyLookup = { entities[it] },
            batchLookup = { ids -> ids.mapNotNull { entities[it] } },
        )

        val resolved = resolver.resolveChain(entities[10L]!!)
        assertEquals(listOf(4L, 2L, 1L, 3L), resolved.map { it.id })

        val emptyError = assertThrows(DataValidationException::class.java) {
            resolver.resolveChainInternal(entities[11L]!!)
        }
        assertEquals(DataValidationException.Reason.EMPTY_CHAIN, emptyError.reason)

        val cyclicA = chainEntity(20L, 21L)
        val cyclicB = chainEntity(21L, 20L)
        val cyclicMap = mapOf(20L to cyclicA, 21L to cyclicB)
        val cyclicResolver = ChainBudgetResolver(
            groupLookup = { null },
            proxyLookup = { cyclicMap[it] },
            batchLookup = { ids -> ids.mapNotNull { cyclicMap[it] } },
        )
        assertThrows(IllegalArgumentException::class.java) {
            cyclicResolver.resolveChainInternal(cyclicA)
        }

        val budgetedMap = mapOf(1L to socksEntity(1L), 10L to chainEntity(10L, 1L, 1L))
        val tightResolver = ChainBudgetResolver(
            maxExpansion = 3,
            groupLookup = { null },
            proxyLookup = { budgetedMap[it] },
            batchLookup = { ids -> ids.mapNotNull { budgetedMap[it] } },
        )
        assertEquals(2, tightResolver.resolveChainInternal(budgetedMap[10L]!!).size)
        val exhausted = assertThrows(DataValidationException::class.java) {
            tightResolver.resolveChainInternal(budgetedMap[10L]!!)
        }
        assertEquals(DataValidationException.Reason.CHAIN_TOO_LARGE, exhausted.reason)
    }
}
