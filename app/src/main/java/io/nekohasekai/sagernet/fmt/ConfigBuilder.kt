package io.nekohasekai.sagernet.fmt

import io.nekohasekai.sagernet.*
import io.nekohasekai.sagernet.bg.VpnService
import io.nekohasekai.sagernet.database.DataStore
import io.nekohasekai.sagernet.database.ProxyEntity
import io.nekohasekai.sagernet.database.ProfileManager
import io.nekohasekai.sagernet.database.ProxyEntity.Companion.TYPE_CONFIG
import io.nekohasekai.sagernet.database.SagerDatabase
import io.nekohasekai.sagernet.fmt.ConfigBuildResult.IndexEntity
import io.nekohasekai.sagernet.fmt.hysteria.HysteriaBean
import io.nekohasekai.sagernet.fmt.hysteria.buildSingBoxOutboundHysteriaBean
import io.nekohasekai.sagernet.fmt.naive.NaiveBean
import io.nekohasekai.sagernet.fmt.naive.buildSingBoxOutboundNaiveBean
import io.nekohasekai.sagernet.fmt.shadowsocks.ShadowsocksBean
import io.nekohasekai.sagernet.fmt.shadowsocks.buildSingBoxOutboundShadowsocksBean
import io.nekohasekai.sagernet.fmt.socks.SOCKSBean
import io.nekohasekai.sagernet.fmt.socks.buildSingBoxOutboundSocksBean
import io.nekohasekai.sagernet.fmt.ssh.SSHBean
import io.nekohasekai.sagernet.fmt.ssh.buildSingBoxOutboundSSHBean
import io.nekohasekai.sagernet.fmt.tuic.TuicBean
import io.nekohasekai.sagernet.fmt.tuic.buildSingBoxOutboundTuicBean
import io.nekohasekai.sagernet.fmt.v2ray.StandardV2RayBean
import io.nekohasekai.sagernet.fmt.v2ray.buildSingBoxOutboundStandardV2RayBean
import io.nekohasekai.sagernet.fmt.wireguard.WireGuardBean
import io.nekohasekai.sagernet.fmt.wireguard.buildSingBoxEndpointWireguardBean
import io.nekohasekai.sagernet.fmt.tailscale.buildSingBoxEndpointTailscaleBean
import io.nekohasekai.sagernet.fmt.tailscale.TailscaleBean
import io.nekohasekai.sagernet.ktx.Logs
import io.nekohasekai.sagernet.ktx.isIpAddress
import io.nekohasekai.sagernet.ktx.mkPort
import moe.matsuri.nb4a.*
import moe.matsuri.nb4a.SingBoxOptions.*
import moe.matsuri.nb4a.plugin.Plugins
import moe.matsuri.nb4a.proxy.anytls.AnyTLSBean
import moe.matsuri.nb4a.proxy.anytls.buildSingBoxOutboundAnyTLSBean
import moe.matsuri.nb4a.proxy.snell.SnellBean
import moe.matsuri.nb4a.proxy.snell.buildSingBoxOutboundSnellBean
import moe.matsuri.nb4a.proxy.config.ConfigBean
import moe.matsuri.nb4a.proxy.shadowtls.ShadowTLSBean
import moe.matsuri.nb4a.proxy.shadowtls.buildSingBoxOutboundShadowTLSBean
import moe.matsuri.nb4a.utils.JavaUtil.gson
import moe.matsuri.nb4a.utils.Util
import moe.matsuri.nb4a.utils.listByLineOrComma

const val TAG_MIXED = "mixed-in"

const val TAG_PROXY = "proxy"
const val TAG_DIRECT = "direct"
const val TAG_BYPASS = "bypass"
const val TAG_BLOCK = "block"

const val LOCALHOST = "127.0.0.1"

class ConfigBuildResult(
    var config: String,
    var externalIndex: List<IndexEntity>,
    var mainEntId: Long,
    var trafficMap: Map<String, List<ProxyEntity>>,
    var profileTagMap: Map<Long, String>,
    val selectorGroupId: Long,
    val temporaryStateDirectory: java.io.File? = null,
    val temporaryCacheFile: java.io.File? = null,
) {
    data class IndexEntity(var chain: LinkedHashMap<Int, ProxyEntity>)
}

private fun isolateTestState(value: String, testState: java.io.File?): String {
    if (testState == null) return value
    val json = org.json.JSONObject(value)
    json.optJSONArray("endpoints")?.let { endpoints ->
        for (index in 0 until endpoints.length()) {
            val endpoint = endpoints.getJSONObject(index)
            if (endpoint.optString("type") == "tailscale") {
                endpoint.put("state_directory", java.io.File(testState, "endpoint-$index").absolutePath)
                if (endpoint.optBoolean("taildrop")) {
                    endpoint.put(
                        "taildrop_directory",
                        java.io.File(testState, "taildrop-$index").absolutePath,
                    )
                }
            }
        }
    }
    return json.toString()
}

private fun buildInternalSingBoxOutbound(
    proxyEntity: ProxyEntity,
    bean: AbstractBean,
    tagOut: String,
    endpointRole: String,
    tailscaleDirectories: io.nekohasekai.sagernet.fmt.tailscale.TailscaleStateDirectories,
    endpoints: MutableList<Endpoint>,
    outbounds: MutableList<SingBoxOption>,
    chainOutbounds: MutableList<SingBoxOption>,
): Pair<SingBoxOption, SingBoxOption?> {
    var terminalOutbound: SingBoxOption? = null
    val currentOutbound = when (bean) {
        is ConfigBean -> {
            val imported = moe.matsuri.nb4a.proxy.config.OutboundDependencies.build(bean, tagOut)
            imported.forEachIndexed { dependencyIndex, option ->
                if (option is Endpoint && option._hack_config_map["type"] == "tailscale" &&
                    option._hack_config_map["state_directory"].toString().let { it == "null" || it.isBlank() }
                ) {
                    option._hack_config_map["state_directory"] = tailscaleDirectories.allocate(
                        proxyEntity.id,
                        option._hack_config_map["auth_key"]?.toString().orEmpty(),
                        option._hack_config_map["control_url"]?.toString().orEmpty(),
                        "$endpointRole/imported/$dependencyIndex",
                    )
                }
            }
            imported.drop(1).forEach { dependency ->
                if (dependency is Endpoint) endpoints.add(dependency) else outbounds.add(dependency)
            }
            chainOutbounds.addAll(imported.drop(1))
            terminalOutbound = imported.last()
            imported.first()
        }

        is ShadowTLSBean -> buildSingBoxOutboundShadowTLSBean(bean)
        is StandardV2RayBean -> buildSingBoxOutboundStandardV2RayBean(bean)
        is HysteriaBean -> buildSingBoxOutboundHysteriaBean(bean)
        is TuicBean -> buildSingBoxOutboundTuicBean(bean)
        is SOCKSBean -> buildSingBoxOutboundSocksBean(bean)
        is ShadowsocksBean -> buildSingBoxOutboundShadowsocksBean(bean)
        is WireGuardBean -> buildSingBoxEndpointWireguardBean(bean, tagOut)
        is SSHBean -> buildSingBoxOutboundSSHBean(bean)
        is AnyTLSBean -> buildSingBoxOutboundAnyTLSBean(bean)
        is SnellBean -> buildSingBoxOutboundSnellBean(bean)
        is NaiveBean -> buildSingBoxOutboundNaiveBean(bean)
        // Endpoints implement Outbound. Routing through the actual endpoint
        // respects selectors, user rules, exit nodes and outer detour chains.
        is TailscaleBean -> buildSingBoxEndpointTailscaleBean(
            bean,
            tagOut,
            tailscaleDirectories.allocate(proxyEntity.id, bean.authKey, bean.controlUrl, endpointRole),
        )

        else -> throw IllegalStateException("can't reach")
    }
    return currentOutbound to terminalOutbound
}

fun buildConfig(
    proxy: ProxyEntity, forTest: Boolean = false, forExport: Boolean = false
): ConfigBuildResult {
    val testState = if (forTest) java.io.File(io.nekohasekai.sagernet.ktx.app.noBackupFilesDir,
        "tailscale-tests/${java.util.UUID.randomUUID()}") else null
    val testCacheDb = if (forTest) java.io.File(io.nekohasekai.sagernet.ktx.app.noBackupFilesDir,
        "cache-test-${System.nanoTime()}.db") else null

    if (proxy.type == TYPE_CONFIG) {
        val bean = proxy.requireBean() as ConfigBean
        if (bean.type == 0) {
            return ConfigBuildResult(
                isolateTestState(bean.config, testState),
                listOf(),
                proxy.id, //
                mapOf(TAG_PROXY to listOf(proxy)), //
                mapOf(proxy.id to TAG_PROXY), //
                -1L, testState, testCacheDb
            )
        }
    }

    val trafficMap = HashMap<String, List<ProxyEntity>>()
    val tagMap = HashMap<Long, String>()
    val globalOutbounds = HashMap<Long, String>()
    val tailscaleDirectories = io.nekohasekai.sagernet.fmt.tailscale.TailscaleStateDirectories(
        io.nekohasekai.sagernet.database.ProfileMutations.currentGeneration())
    val group = SagerDatabase.groupDao.getById(proxy.groupId)
    val chainResolver = ChainBudgetResolver()

    if (!forTest) ProfileManager.ensureDefaultRules()
    val extraRules = if (forTest) listOf() else SagerDatabase.rulesDao.enabledRules()
    val extraProxies =
        if (forTest) mapOf() else SagerDatabase.proxyDao.getEntities(extraRules.mapNotNull { rule ->
            rule.outbound.takeIf { it > 0 && it != proxy.id }
        }.toHashSet().toList()).associateBy { it.id }
    val buildSelector = !forTest && group?.isSelector == true && !forExport
    val userDNSRuleList = mutableListOf<DNSRule_DefaultOptions>()
    val domainListDNSDirectForce = mutableListOf<String>()
    val bypassDNSBeans = hashSetOf<AbstractBean>()
    val isVPN = DataStore.serviceMode == Key.MODE_VPN
    val bind = if (!forTest && DataStore.allowAccess) "0.0.0.0" else LOCALHOST
    val remoteDns = DataStore.remoteDns.split("\n")
        .mapNotNull { dns -> dns.trim().takeIf { it.isNotBlank() && !it.startsWith("#") } }
    val directDNS = DataStore.directDns.split("\n")
        .mapNotNull { dns -> dns.trim().takeIf { it.isNotBlank() && !it.startsWith("#") } }
    val enableDnsRouting = DataStore.enableDnsRouting
    val useFakeDns = DataStore.enableFakeDns && !forTest
    val needSniff = DataStore.trafficSniffing > 0
    val externalIndexMap = ArrayList<IndexEntity>()
    val ipv6Mode = if (forTest) IPv6Mode.ENABLE else DataStore.ipv6Mode

    return MyOptions().apply {
        experimental = when {
            forTest -> ExperimentalOptions().apply {
                cache_file = CacheFile().apply {
                    enabled = true
                    path = testCacheDb!!.name
                }
            }
            else -> ExperimentalOptions().apply {
                cache_file = CacheFile().apply {
                    enabled = true
                    path = "cache.db"
                    store_fakeip = true
                    store_dns = true
                }
                if (DataStore.enableClashAPI) {
                    clash_api = ClashAPIOptions().apply {
                        external_controller = "127.0.0.1:9090"
                        external_ui = "../files/yacd"
                        secret = DataStore.getOrCreateClashApiSecret()
                    }
                }
            }
        }

        log = LogOptions().apply {
            level = when (DataStore.logLevel) {
                0 -> "panic"
                1 -> "warn"
                2 -> "info"
                3 -> "debug"
                4 -> "trace"
                else -> "info"
            }
        }

        dns = DNSOptions().apply {
            servers = mutableListOf()
            rules = mutableListOf()
            if (!forTest) {
                // Answer repeated queries from the expired cache while refreshing in background.
                optimistic = true
            }
        }

        inbounds = mutableListOf()

        if (!forTest) {
            if (isVPN) inbounds.add(Inbound_TunOptions().apply {
                type = "tun"
                tag = "tun-in"
                stack = when (DataStore.tunImplementation) {
                    TunImplementation.GVISOR -> "gvisor"
                    TunImplementation.SYSTEM -> "system"
                    else -> "mixed"
                }
                endpoint_independent_nat = true
                mtu = DataStore.mtu
                // sing-box 1.12 removed inet4_address/inet6_address; use combined `address`.
                address = when (ipv6Mode) {
                    IPv6Mode.DISABLE -> listOf(VpnService.PRIVATE_VLAN4_CLIENT + "/28")
                    IPv6Mode.ONLY -> listOf(VpnService.PRIVATE_VLAN6_CLIENT + "/126")
                    else -> listOf(
                        VpnService.PRIVATE_VLAN4_CLIENT + "/28",
                        VpnService.PRIVATE_VLAN6_CLIENT + "/126",
                    )
                }
            })
            inbounds.add(Inbound_MixedOptions().apply {
                type = "mixed"
                tag = TAG_MIXED
                listen = bind
                listen_port = DataStore.mixedPort
            })
        }

        endpoints = mutableListOf()
        outbounds = mutableListOf()

        // init routing object
        route = RouteOptions().apply {
            auto_detect_interface = true
            // sing-box 1.13 no longer defaults an empty `final` to the first outbound;
            // it falls back to a synthesized DIRECT outbound. NekoBox relied on the old
            // behaviour, so unmatched traffic silently went direct (most sites unreachable
            // behind the GFW). Pin the default to the proxy explicitly.
            final_ = TAG_PROXY
            rules = mutableListOf()
            rule_set = mutableListOf()

            // sing-box 1.13 removed legacy inbound sniff/domain_strategy fields;
            // they are migrated to route rule actions and must precede routing rules.
            if (!forTest) {
                if (needSniff) rules.add(Rule_DefaultOptions().apply {
                    action = "sniff"
                })
                rules.add(Rule_DefaultOptions().apply { port = listOf(53); action = "hijack-dns" })
                rules.add(Rule_DefaultOptions().apply { protocol = listOf("dns"); action = "hijack-dns" })
                genDomainStrategy(ipv6Mode, DataStore.resolveDestination).takeIf { it.isNotEmpty() }
                    ?.let { st ->
                        rules.add(Rule_DefaultOptions().apply {
                            action = "resolve"
                            strategy = st
                        })
                    }
            }
        }

        // returns outbound tag
        fun buildChain(
            chainId: Long, entity: ProxyEntity
        ): String {
            tagMap[entity.id]?.let { return it }
            val profileList = chainResolver.resolveChain(entity)
            val chainTrafficSet = HashSet<ProxyEntity>().apply {
                plusAssign(profileList)
                add(entity)
            }

            var currentOutbound: SingBoxOption
            lateinit var pastOutbound: SingBoxOption
            lateinit var pastInboundTag: String
            var pastEntity: ProxyEntity? = null
            val externalChainMap = LinkedHashMap<Int, ProxyEntity>()
            externalIndexMap.add(IndexEntity(externalChainMap))
            val chainOutbounds = ArrayList<SingBoxOption>()

            // chainTagOut: v2ray outbound tag for this chain
            var chainTagOut = ""
            val chainTag = "c-$chainId"
            var muxApplied = false

            val defaultServerDomainStrategy = SingBoxOptionsUtil.domainStrategy("server")

            profileList.forEachIndexed { index, proxyEntity ->
                val bean = proxyEntity.requireBean()
                var terminalOutbound: SingBoxOption? = null
                val endpointRole = profileList.drop(index + 1).joinToString(",") { it.id.toString() }

                // tagOut: v2ray outbound tag for a profile
                // profile2 (in) (global)   tag g-(id)
                // profile1                 tag (chainTag)-(id)
                // profile0 (out)           tag (chainTag)-(id) / single: "proxy"
                var tagOut = "$chainTag-$index-${proxyEntity.id}"

                // needGlobal: can only contain one?
                var needGlobal = false

                // first profile set as global
                if (index == profileList.lastIndex) {
                    // Entry tags have their own counters even when they use the same node.
                    needGlobal = index > 0
                    if (needGlobal) tagOut = "g-" + proxyEntity.id
                    bypassDNSBeans += proxyEntity.requireBean()
                }

                // last profile set as "proxy"
                if (chainId == 0L && index == 0) {
                    tagOut = TAG_PROXY
                }

                // Display names are user input, not unique internal outbound identifiers.
                if (buildSelector && index == 0) tagOut = "profile-${entity.id}"


                // Resolve reuse before writing the preceding hop's reference.
                val reusedTag = if (needGlobal) globalOutbounds[proxyEntity.id] else null
                if (reusedTag != null) tagOut = reusedTag
                if (index > 0) {
                    if (pastEntity!!.needExternal()) {
                        route.rules.add(Rule_DefaultOptions().apply {
                            inbound = listOf(pastInboundTag)
                            outbound = tagOut
                        })
                    } else {
                        pastOutbound._hack_config_map["detour"] = tagOut
                    }
                } else {
                    chainTagOut = tagOut
                }
                if (reusedTag != null) return@forEachIndexed
                if (needGlobal) globalOutbounds[proxyEntity.id] = tagOut

                if (proxyEntity.needExternal()) { // externel outbound
                    val localPort = mkPort()
                    externalChainMap[localPort] = proxyEntity
                    currentOutbound = Outbound_SocksOptions().apply {
                        type = "socks"
                        server = LOCALHOST
                        server_port = localPort
                        if (bean is NaiveBean && bean.sUoT != true) {
                            _hack_config_map["network"] = "tcp"
                        }
                    }
                } else {
                    // internal outbound
                    val (builtOutbound, builtTerminal) = buildInternalSingBoxOutbound(
                        proxyEntity = proxyEntity,
                        bean = bean,
                        tagOut = tagOut,
                        endpointRole = endpointRole,
                        tailscaleDirectories = tailscaleDirectories,
                        endpoints = endpoints,
                        outbounds = outbounds,
                        chainOutbounds = chainOutbounds,
                    )
                    currentOutbound = builtOutbound
                    terminalOutbound = builtTerminal

                    // internal mux
                    if (!muxApplied) {
                        val muxObj = proxyEntity.singMux()
                        if (muxObj != null && muxObj.enabled) {
                            muxApplied = true
                            currentOutbound._hack_config_map["multiplex"] = muxObj.asMap()
                        }
                    }
                }

                // internal & external
                currentOutbound.apply {
                    // udp over tcp
                    try {
                        val sUoT = bean.javaClass.getField("sUoT").get(bean)
                        if (sUoT is Boolean && sUoT && !_hack_config_map.containsKey("udp_over_tcp")) {
                            _hack_config_map["udp_over_tcp"] = true
                        }
                    } catch (_: Exception) {
                    }

                    // domain_strategy
                    pastEntity?.requireBean()?.apply {
                        // don't loopback
                        if (defaultServerDomainStrategy != "" && !serverAddress.isIpAddress()) {
                            domainListDNSDirectForce.add("full:$serverAddress")
                        }
                    }
                    _hack_config_map["tag"] = tagOut

                    _hack_custom_config = bean.customOutboundJson
                }

                // External proxy need a dokodemo-door inbound to forward the traffic
                // For external proxy software, their traffic must goes to v2ray-core to use protected fd.
                bean.finalAddress = bean.serverAddress
                bean.finalPort = bean.serverPort
                if (bean.canMapping() && proxyEntity.needExternal()) {
                    // With ss protect, don't use mapping
                    var needExternal = true
                    if (index == profileList.lastIndex) {
                        val pluginId = when (bean) {
                            is HysteriaBean -> if (bean.protocolVersion == 1) "hysteria-plugin" else "hysteria2-plugin"
                            is NaiveBean -> "naive-plugin"
                            else -> ""
                        }
                        // naive (bundled cronet .so) can't protect its own sockets via
                        // protect_path like the matsuri Go plugins do, so it must use the
                        // mapping path (dial 127.0.0.1:mappingPort -> direct inbound ->
                        // box's protected dialer). Otherwise its upstream socket enters the
                        // TUN and loops back through route.final=proxy.
                        if (bean !is NaiveBean && Plugins.isUsingMatsuriExe(pluginId)) {
                            needExternal = false
                        } else if (Plugins.getPluginExternal(pluginId) != null) {
                            throw Exception("You are using an unsupported $pluginId, please download the correct plugin.")
                        }
                    }
                    if (needExternal) {
                        val mappingPort = mkPort()
                        bean.finalAddress = LOCALHOST
                        bean.finalPort = mappingPort

                        inbounds.add(Inbound_DirectOptions().apply {
                            type = "direct"
                            listen = LOCALHOST
                            listen_port = mappingPort
                            tag = "$chainTag-mapping-$index-${proxyEntity.id}"

                            override_address = bean.serverAddress
                            override_port = bean.serverPort

                            pastInboundTag = tag

                            // no chain rule and not outbound, so need to set to direct
                            if (index == profileList.lastIndex) {
                                route.rules.add(Rule_DefaultOptions().apply {
                                    inbound = listOf(tag)
                                    outbound = TAG_DIRECT
                                })
                            }
                        })
                    }
                }

                if (currentOutbound is Endpoint) {
                    endpoints.add(currentOutbound)
                } else {
                    outbounds.add(currentOutbound)
                }
                chainOutbounds.add(currentOutbound)
                pastOutbound = terminalOutbound ?: currentOutbound
                pastEntity = proxyEntity
            }

            trafficMap[chainTagOut] = chainTrafficSet.toList()
            tagMap[entity.id] = chainTagOut
            return chainTagOut
        }

        // build outbounds
        if (buildSelector) {
            val list = group.id.let { SagerDatabase.proxyDao.getByGroup(it) }
            list.forEach {
                tagMap[it.id] = buildChain(it.id, it)
            }
            outbounds.add(0, Outbound_SelectorOptions().apply {
                type = "selector"
                tag = TAG_PROXY
                default_ = tagMap[proxy.id]
                outbounds = tagMap.values.toList()
            })
        } else {
            buildChain(0, proxy)
        }
        // build outbounds from route item
        extraProxies.forEach { (key, p) ->
            tagMap[key] = buildChain(key, p)
        }

        // apply user rules
        for (rule in extraRules) {
            // Match by package name in the core: a rule whose apps are not installed
            // matches nothing, instead of silently dropping the app condition.
            val packageList = rule.packages.toList()
            if (packageList.isNotEmpty() && !isVPN) {
                Logs.w(SagerNet.application.getString(R.string.route_need_vpn, rule.displayName()))
            }
            val ruleSets = mutableListOf<RuleSet>()

            val ruleObj = Rule_DefaultOptions().apply {
                if (packageList.isNotEmpty()) package_name = packageList
                var domainList: List<String>? = null
                if (rule.domains.isNotBlank()) {
                    domainList = rule.domains.listByLineOrComma()
                    makeSingBoxRule(domainList, false)
                }
                if (rule.ip.isNotBlank()) {
                    makeSingBoxRule(rule.ip.listByLineOrComma(), true)
                }

                if (rule_set != null) generateRuleSet(rule_set, ruleSets)

                if (rule.port.isNotBlank()) {
                    port = mutableListOf<Int>()
                    port_range = mutableListOf<String>()
                    rule.port.listByLineOrComma().map {
                        if (it.contains(":")) {
                            port_range.add(it)
                        } else {
                            it.toIntOrNull()?.apply { port.add(this) }
                        }
                    }
                }
                if (rule.sourcePort.isNotBlank()) {
                    source_port = mutableListOf<Int>()
                    source_port_range = mutableListOf<String>()
                    rule.sourcePort.listByLineOrComma().map {
                        if (it.contains(":")) {
                            source_port_range.add(it)
                        } else {
                            it.toIntOrNull()?.apply { source_port.add(this) }
                        }
                    }
                }
                if (rule.network.isNotBlank()) {
                    network = listOf(rule.network)
                }
                if (rule.source.isNotBlank()) {
                    source_ip_cidr = rule.source.listByLineOrComma()
                }
                if (rule.protocol.isNotBlank()) {
                    protocol = rule.protocol.listByLineOrComma()
                }

                fun makeDnsRuleObj(): DNSRule_DefaultOptions {
                    return DNSRule_DefaultOptions().apply {
                        if (packageList.isNotEmpty()) package_name = packageList
                        domainList?.let { makeSingBoxRule(it) }
                        if (rule.source.isNotBlank()) source_ip_cidr = rule.source.listByLineOrComma()
                        if (rule.sourcePort.isNotBlank()) {
                            val ports = rule.sourcePort.listByLineOrComma()
                            source_port = ports.filterNot { ":" in it }.map(String::toInt)
                            source_port_range = ports.filter { ":" in it }
                        }
                        if (rule.network.isNotBlank()) network = listOf(rule.network)
                    }
                }

                if (rule.hasConditions() && rule.ip.isBlank() && rule.port.isBlank() && rule.config.isBlank() &&
                    (rule.protocol.isBlank() || rule.protocol.trim() == "dns")) when (rule.outbound) {
                    -1L -> {
                        userDNSRuleList += dnsRouteRules(ipv6Mode, "dns-direct", match = ::makeDnsRuleObj)
                    }

                    0L -> {
                        // fakeip only answers A/AAAA; other types fall through to dns-remote.
                        if (useFakeDns) userDNSRuleList += dnsRouteRules(ipv6Mode, "dns-fake") {
                            makeDnsRuleObj().apply {
                                inbound = listOf("tun-in")
                                query_type = listOf("A", "AAAA")
                            }
                        }
                        userDNSRuleList += dnsRouteRules(ipv6Mode, "dns-remote", match = ::makeDnsRuleObj)
                    }

                    -2L -> {
                        userDNSRuleList += makeDnsRuleObj().apply {
                            action = "predefined"
                            rcode = "NOERROR"
                        }
                    }
                }

                outbound = when (val outId = rule.outbound) {
                    0L -> TAG_PROXY
                    -1L -> TAG_BYPASS
                    -2L -> TAG_BLOCK
                    else -> if (!buildSelector && outId == proxy.id) TAG_PROXY else tagMap[outId] ?: ""
                }

                _hack_custom_config = rule.config
            }

            if (!ruleObj.checkEmpty()) {
                require(!ruleObj.outbound.isNullOrBlank()) { "${rule.displayName()}: missing outbound" }
                run {
                    // block 改用新的写法
                    if (ruleObj.outbound == TAG_BLOCK) {
                        ruleObj.outbound = null
                        ruleObj.action = "reject"
                    }
                    route.rules.add(ruleObj)
                    route.rule_set.addAll(ruleSets)
                }
            }
        }

        // 对 rule_set tag 去重
        if (route.rule_set != null) {
            route.rule_set = route.rule_set.distinctBy { it.tag }
        }

        for (freedom in arrayOf(TAG_DIRECT, TAG_BYPASS)) outbounds.add(Outbound().apply {
            tag = freedom
            type = "direct"
        })

        configureSingBoxDns(
            dns = dns,
            route = route,
            forTest = forTest,
            ipv6Mode = ipv6Mode,
            directDNS = directDNS,
            remoteDns = remoteDns,
            enableDnsRouting = enableDnsRouting,
            useFakeDns = useFakeDns,
            bypassDNSBeans = bypassDNSBeans,
            domainListDNSDirectForce = domainListDNSDirectForce,
            userDNSRuleList = userDNSRuleList,
        )

        if (!forTest) {
            DataStore.certificates.takeIf { it.isNotBlank() }?.let { pem ->
                certificate = CertificateOptions().apply {
                    store = "system"
                    certificate = listOf(pem)
                }
            }
        }

        if (!forTest) _hack_custom_config = DataStore.globalCustomConfig
    }.let {
        val configMap = it.asMap()
        Util.mergeJSON(configMap, proxy.requireBean().customConfigJson)
        ConfigBuildResult(
            isolateTestState(gson.toJson(configMap), testState),
            externalIndexMap,
            proxy.id,
            trafficMap,
            tagMap,
            if (buildSelector) group.id else -1L,
            testState,
            testCacheDb
        )
    }

}
