package io.nekohasekai.sagernet.fmt.naive

import io.nekohasekai.sagernet.NaiveCorePriority
import io.nekohasekai.sagernet.database.DataStore
import io.nekohasekai.sagernet.fmt.LOCALHOST
import io.nekohasekai.sagernet.ktx.*
import io.nekohasekai.sagernet.plugin.PluginManager
import moe.matsuri.nb4a.SingBoxOptions
import moe.matsuri.nb4a.plugin.Plugins
import moe.matsuri.nb4a.utils.JavaUtil
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import org.json.JSONObject

data class NaiveHeaders(val fields: List<Pair<String, String>>, val ignoredLines: List<Int>)

/** Old NaiveProxy releases ignored missing-colon lines; preserve that narrow runtime
 * compatibility without guessing Host/SNI, mutating stored data or logging values. */
fun readNaiveHeaders(value: String?, allowLegacyLines: Boolean = false): NaiveHeaders {
    val token = Regex("[!#$%&'*+.^_`|~0-9A-Za-z-]+")
    val ignored = mutableListOf<Int>()
    val fields = value.orEmpty().replace("\r\n", "\n").split('\n').mapIndexedNotNull { index, line ->
        val controls = line.any { it == '\r' || (it.code < 32 && it != '\t') || it.code == 127 }
        if (!controls && line.isBlank()) return@mapIndexedNotNull null
        val separator = line.indexOf(':')
        if (!controls && separator < 0 && allowLegacyLines) {
            ignored.add(index + 1)
            return@mapIndexedNotNull null
        }
        if (controls || separator <= 0 || !token.matches(line.substring(0, separator))) {
            throw io.nekohasekai.sagernet.database.DataValidationException(
                io.nekohasekai.sagernet.database.DataValidationException.Reason.NAIVE_HEADER, index + 1)
        }
        line.substring(0, separator) to line.substring(separator + 1).trim(' ', '\t')
    }
    return NaiveHeaders(fields, ignored)
}

fun parseNaiveHeaders(value: String?): List<Pair<String, String>> = readNaiveHeaders(value).fields

fun parseNaive(link: String): NaiveBean {
    val proto = link.substringAfter("+").substringBefore(":")
    val url = ("https://" + link.substringAfter("://")).toHttpUrlOrNull()
        ?: error("Invalid Naive link")
    return NaiveBean().also {
        it.proto = proto
    }.apply {
        serverAddress = url.host
        serverPort = url.port
        username = url.username
        password = url.password
        sni = url.queryParameter("sni")
        certificates = url.queryParameter("cert")
        extraHeaders = url.queryParameter("extra-headers")?.replace("\r\n", "\n")
        insecureConcurrency = url.queryParameter("insecure-concurrency")?.toIntOrNull()
        name = url.fragment
        initializeDefaultValues()
        readNaiveHeaders(extraHeaders, allowLegacyLines = true)
    }
}

fun NaiveBean.toUri(proxyOnly: Boolean = false): String {
    val builder = linkBuilder().host(finalAddress).port(finalPort)
    if (username.isNotBlank()) {
        builder.username(username)
        if (password.isNotBlank()) {
            builder.password(password)
        }
    }
    if (!proxyOnly) {
        if (sni.isNotBlank()) {
            builder.addQueryParameter("sni", sni)
        }
        if (certificates.isNotBlank()) {
            builder.addQueryParameter("cert", certificates)
        }
        if (extraHeaders.isNotBlank()) {
            builder.addQueryParameter("extra-headers", extraHeaders)
        }
        if (name.isNotBlank()) {
            builder.encodedFragment(name.urlSafe())
        }
        if (insecureConcurrency > 0) {
            builder.addQueryParameter("insecure-concurrency", "$insecureConcurrency")
        }
    }
    return builder.toLink(if (proxyOnly) proto else "naive+$proto", false)
}

fun shouldUseNativeNaive(
    priority: Int = DataStore.naiveCorePriority,
    nativeSupported: () -> Boolean = { runCatching { libcore.Libcore.supportsNativeNaive() }.getOrDefault(false) },
    externalAvailable: () -> Boolean = {
        PluginManager.hasInternalPlugin("naive-plugin") || Plugins.getPluginExternal("naive-plugin") != null
    }
): Boolean {
    return when (priority) {
        NaiveCorePriority.EXTERNAL_FIRST -> if (externalAvailable()) false else nativeSupported()
        else -> nativeSupported()
    }
}

internal const val DEFAULT_NATIVE_NAIVE_H2_RECEIVE_WINDOW = "16m"

fun buildSingBoxOutboundNaiveBean(bean: NaiveBean): moe.matsuri.nb4a.SingBoxOptions.SingBoxOption {
    val _hack_config_map = mutableMapOf<String, Any>()
    _hack_config_map["type"] = "naive"
    _hack_config_map["server"] = bean.serverAddress
    _hack_config_map["server_port"] = bean.serverPort
    if (bean.username.isNotBlank()) _hack_config_map["username"] = bean.username
    if (bean.password.isNotBlank()) _hack_config_map["password"] = bean.password
    if (bean.insecureConcurrency > 0) _hack_config_map["insecure_concurrency"] = bean.insecureConcurrency
    if (bean.proto.equals("quic", ignoreCase = true)) {
        _hack_config_map["quic"] = true
    } else {
        // Bound cronet-go's 128 MiB Android HTTP/2 session receive window without affecting QUIC defaults.
        _hack_config_map["stream_receive_window"] = DEFAULT_NATIVE_NAIVE_H2_RECEIVE_WINDOW
    }
    if (bean.sUoT == true) {
        _hack_config_map["udp_over_tcp"] = mapOf("enabled" to true)
    }

    val headers = readNaiveHeaders(bean.extraHeaders, allowLegacyLines = true).fields
    if (headers.isNotEmpty()) _hack_config_map["extra_headers"] =
        headers.groupBy({ it.first }, { it.second })

    val tlsOptions = moe.matsuri.nb4a.SingBoxOptions.OutboundTLSOptions().apply {
        enabled = true
        server_name = bean.sni.ifBlank { bean.serverAddress }
        if (bean.certificates.isNotBlank()) {
            certificate = bean.certificates
        }
    }
    _hack_config_map["tls"] = tlsOptions

    return moe.matsuri.nb4a.SingBoxOptions.CustomSingBoxOption(JavaUtil.gson.toJson(_hack_config_map))
}

// External-plugin config for the bundled naive binary (libnaive.so). The plugin
// listens on a local SOCKS port and dials the upstream via finalAddress/finalPort
// (set to the local mapping inbound by ConfigBuilder); host-resolver-rules keeps the
// real SNI/host for TLS while resolving it to that mapping.
fun NaiveBean.buildNaiveConfig(port: Int, onIgnoredHeaders: (List<Int>) -> Unit = {}): String {
    return JSONObject().also { conf ->
        conf.put("listen", "socks://$LOCALHOST:$port")

        val mappedAddress = finalAddress
        val mappedPort = finalPort
        // Chromium applies MAP before the IP-literal resolver path. Use the same
        // normalized, unbracketed host as the URL (including expanded IPv6 input).
        val upstreamHost = linkBuilder().host(sni.ifBlank { serverAddress }).build().host
        conf.put("host-resolver-rules", "MAP $upstreamHost ${mappedAddress.wrapIPV6Host()}")
        val upstream = clone().apply {
            finalAddress = upstreamHost
            finalPort = mappedPort
        }
        conf.put("proxy", upstream.toUri(true))

        val headers = readNaiveHeaders(extraHeaders, allowLegacyLines = true)
        if (headers.ignoredLines.isNotEmpty()) onIgnoredHeaders(headers.ignoredLines)
        if (headers.fields.isNotEmpty()) conf.put("extra-headers", headers.fields.joinToString("\r\n") { "${it.first}: ${it.second}" })
        if (DataStore.logLevel > 0) {
            conf.put("log", "")
        }
        if (insecureConcurrency > 0) {
            conf.put("insecure-concurrency", insecureConcurrency)
        }
    }.toString()
}
