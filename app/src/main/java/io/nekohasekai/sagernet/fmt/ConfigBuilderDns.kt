package io.nekohasekai.sagernet.fmt

import io.nekohasekai.sagernet.IPv6Mode
import io.nekohasekai.sagernet.database.DataStore
import io.nekohasekai.sagernet.ktx.isIpAddress
import moe.matsuri.nb4a.SingBoxOptions.DNSOptions
import moe.matsuri.nb4a.SingBoxOptions.DNSRule_DefaultOptions
import moe.matsuri.nb4a.SingBoxOptions.DNSServerOptions
import moe.matsuri.nb4a.SingBoxOptions.DomainResolveOptions
import moe.matsuri.nb4a.SingBoxOptions.RuleSet
import moe.matsuri.nb4a.SingBoxOptions.Rule_DefaultOptions
import moe.matsuri.nb4a.SingBoxOptionsUtil
import moe.matsuri.nb4a.generateRuleSet
import moe.matsuri.nb4a.makeSingBoxRule
import moe.matsuri.nb4a.proxy.config.ConfigBean
import moe.matsuri.nb4a.utils.JavaUtil.gson

internal fun genDomainStrategy(ipv6Mode: Int, noAsIs: Boolean): String {
    return when {
        !noAsIs -> ""
        ipv6Mode == IPv6Mode.DISABLE -> "ipv4_only"
        ipv6Mode == IPv6Mode.PREFER -> "prefer_ipv6"
        ipv6Mode == IPv6Mode.ONLY -> "ipv6_only"
        else -> "prefer_ipv4"
    }
}

internal fun autoDnsDomainStrategy(ipv6Mode: Int, configured: String): String? {
    if (configured.isNotEmpty()) {
        return configured
    }
    return when (ipv6Mode) {
        IPv6Mode.DISABLE -> "ipv4_only"
        IPv6Mode.ENABLE -> "prefer_ipv4"
        IPv6Mode.PREFER -> "prefer_ipv6"
        IPv6Mode.ONLY -> "ipv6_only"
        else -> null
    }
}

// sing-box 1.14 deprecates the per-server and per-rule DNS `strategy`.
// ipv4_only / ipv6_only are kept by answering the excluded record type with
// an empty NOERROR response before the query is routed to the server.
internal fun excludedQueryType(
    ipv6Mode: Int,
    server: String,
    strategyLookup: (String) -> String = SingBoxOptionsUtil::domainStrategy,
): String? {
    val strategy = when (server) {
        "dns-fake" -> "ipv4_only"
        else -> autoDnsDomainStrategy(ipv6Mode, strategyLookup(server))
    }
    return when (strategy) {
        "ipv4_only" -> "AAAA"
        "ipv6_only" -> "A"
        else -> null
    }
}

internal fun dnsRouteRules(
    ipv6Mode: Int,
    server: String,
    strategyLookup: (String) -> String = SingBoxOptionsUtil::domainStrategy,
    match: () -> DNSRule_DefaultOptions,
): List<DNSRule_DefaultOptions> {
    val route = match().apply { this.server = server }
    val excluded = excludedQueryType(ipv6Mode, server, strategyLookup) ?: return listOf(route)
    return listOf(
        match().apply {
            query_type = listOf(excluded)
            action = "predefined"
            rcode = "NOERROR"
            // route-only options are rejected on predefined rules
            disable_cache = null
        },
        route,
    )
}

internal fun configureSingBoxDns(
    dns: DNSOptions,
    route: moe.matsuri.nb4a.SingBoxOptions.RouteOptions,
    forTest: Boolean,
    ipv6Mode: Int,
    directDNS: List<String>,
    remoteDns: List<String>,
    enableDnsRouting: Boolean,
    useFakeDns: Boolean,
    bypassDNSBeans: Set<AbstractBean>,
    domainListDNSDirectForce: MutableList<String>,
    userDNSRuleList: List<DNSRule_DefaultOptions>,
) {
    // Bypass Lookup for the first profile
    bypassDNSBeans.forEach {
        var serverAddr = it.serverAddress

        if (it is ConfigBean) {
            var config = mutableMapOf<String, Any>()
            config = gson.fromJson(it.config, config.javaClass)
            config["server"]?.apply {
                serverAddr = toString()
            }
        }

        if (!serverAddr.isIpAddress()) {
            domainListDNSDirectForce.add("full:$serverAddr")
        }
    }

    remoteDns.forEach { address ->
        DnsServerParser.hostOf(address)?.takeIf { !it.isIpAddress() }?.let {
            domainListDNSDirectForce.add("full:$it")
        }
    }

    // Typed DNS servers (the legacy `address` format was removed in sing-box 1.14).
    // A typed server without `detour` dials directly, so only dns-remote sets one.
    dns.servers.add(DNSServerOptions().apply {
        type = "local"
        tag = "dns-local"
    })

    directDNS.firstOrNull().let {
        dns.servers.add(
            DnsServerParser.parse(
                it ?: throw Exception("No direct DNS, check your settings!"),
                "dns-direct",
            ).apply {
                if (DnsServerParser.isRemote(this)) {
                    domain_resolver = DomainResolveOptions().apply { server = "dns-local" }
                }
            }
        )
    }

    remoteDns.firstOrNull().let {
        // Always use direct DNS for urlTest
        if (!forTest) dns.servers.add(
            DnsServerParser.parse(
                it ?: throw Exception("No remote DNS, check your settings!"),
                "dns-remote",
            ).apply {
                if (DnsServerParser.isRemote(this)) {
                    detour = TAG_PROXY
                    domain_resolver = DomainResolveOptions().apply { server = "dns-direct" }
                }
            }
        )
    }

    // Server addresses of outbounds resolve through direct DNS (replaces the
    // deprecated `outbound: any` DNS rule and per-outbound `domain_strategy`).
    route.default_domain_resolver = DomainResolveOptions().apply {
        server = "dns-direct"
        strategy = SingBoxOptionsUtil.domainStrategy("server").takeIf { !forTest && it.isNotEmpty() }
    }

    dns.final_ = if (forTest) "dns-direct" else "dns-remote"

    // dns object user rules
    if (enableDnsRouting) {
        // A protocol=dns-only rule intentionally matches every DNS query.
        dns.rules.addAll(userDNSRuleList)
    }

    if (forTest) {
        dns.rules = listOf()
        return
    }

    if (DataStore.bypassLanInCore) {
        route.rules.add(Rule_DefaultOptions().apply {
            outbound = TAG_BYPASS
            ip_is_private = true
        })
    }
    // block mcast
    route.rules.add(Rule_DefaultOptions().apply {
        ip_cidr = listOf("224.0.0.0/3", "ff00::/8")
        action = "reject"
    })
    // FakeDNS obj
    if (useFakeDns) {
        dns.servers.add(DNSServerOptions().apply {
            type = "fakeip"
            tag = "dns-fake"
            inet4_range = "198.18.0.0/15"
            inet6_range = "fc00::/18"
        })
        // fakeip only answers A/AAAA; other query types (HTTPS-RR type 65 used
        // by Chrome for HTTP3/ECH) must fall through to the real resolver
        // (dns.final = dns-remote), otherwise the whole response fails.
        dns.rules.addAll(dnsRouteRules(ipv6Mode, "dns-fake") {
            DNSRule_DefaultOptions().apply {
                inbound = listOf("tun-in")
                query_type = listOf("A", "AAAA")
                disable_cache = true
            }
        })
    }
    // force bypass (always top DNS rule)
    if (domainListDNSDirectForce.isNotEmpty()) {
        dns.rules.addAll(0, dnsRouteRules(ipv6Mode, "dns-direct") {
            DNSRule_DefaultOptions().apply {
                makeSingBoxRule(domainListDNSDirectForce.toHashSet().toList())
            }
        })
    }
    // ipv4_only / ipv6_only for queries that fall through to dns.final
    excludedQueryType(ipv6Mode, "dns-remote")?.let { excluded ->
        dns.rules.add(DNSRule_DefaultOptions().apply {
            query_type = listOf(excluded)
            action = "predefined"
            rcode = "NOERROR"
        })
    }
    // Smart DNS (sing-box 1.14 evaluate/match_response): for queries that reach
    // here, ask dns-direct and keep a China answer; otherwise dns.final (remote).
    if (DataStore.dnsSmartCn && !useFakeDns && enableDnsRouting) {
        dns.rules.add(DNSRule_DefaultOptions().apply {
            query_type = listOf("A", "AAAA")
            action = "evaluate"
            server = "dns-direct"
        })
        dns.rules.add(DNSRule_DefaultOptions().apply {
            query_type = listOf("A", "AAAA")
            rule_set = listOf("geoip:cn")
            action = "respond"
            _hack_config_map["match_response"] = true
        })
        if (route.rule_set.none { it.tag == "geoip:cn" }) {
            route.rule_set = route.rule_set + mutableListOf<RuleSet>().apply {
                generateRuleSet(listOf("geoip:cn"), this)
            }
        }
    }
}
