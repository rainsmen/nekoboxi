package moe.matsuri.nb4a

import android.content.Context
import io.nekohasekai.sagernet.R
import io.nekohasekai.sagernet.database.ProxyEntity.Companion.TYPE_NEKO
import io.nekohasekai.sagernet.fmt.AbstractBean
import io.nekohasekai.sagernet.ktx.app
import io.nekohasekai.sagernet.ktx.getColorAttr
import moe.matsuri.nb4a.proxy.config.ConfigBean

// Settings for all protocols, built-in or plugin
object Protocols {

    // Deduplication

    class Deduplication(
        val bean: AbstractBean, val type: String
    ) {

        private val identity = io.nekohasekai.sagernet.fmt.KryoConverters.serialize(bean.clone().apply {
            name = ""
            if (this is ConfigBean && this.type == 1) {
                config = moe.matsuri.nb4a.proxy.config.OutboundDependencies.identity(this)
                outboundDependencies = ""
            }
        })

        override fun hashCode(): Int = 31 * type.hashCode() + identity.contentHashCode()

        override fun equals(other: Any?): Boolean = other is Deduplication &&
            type == other.type && identity.contentEquals(other.identity)

    }

    // Display

    fun Context.getProtocolColor(type: Int): Int {
        return when (type) {
            TYPE_NEKO -> getColorAttr(android.R.attr.textColorPrimary)
            else -> getColorAttr(R.attr.accentOrTextSecondary)
        }
    }

    // Test

    private val urlTestErrorPrefix = Regex(
        """^(?i)(?:get|head|post)\s+(?:"[a-z][a-z0-9+.-]*://[^"]*"|[a-z][a-z0-9+.-]*://(?:[^\s:]+|\[[^\]]+\])(?::\d+)?(?:/[^\s:]*)?):\s*"""
    )

    fun cleanUrlTestError(msg: String): String {
        val trimmed = msg.trim()
        val stripped = urlTestErrorPrefix.replaceFirst(trimmed, "").trim()
        return stripped.ifEmpty { trimmed }
    }

    fun genFriendlyMsg(msg: String): String {
        val clean = cleanUrlTestError(msg)
        val msgL = clean.lowercase()
        return when {
            msgL.contains("timeout") || msgL.contains("deadline") -> {
                app.getString(R.string.connection_test_timeout)
            }

            msgL.contains("refused") -> {
                app.getString(R.string.connection_test_refused)
            }

            msgL.contains("closed pipe") -> app.getString(R.string.connection_test_closed)
            msgL.contains("reality verification failed") -> app.getString(R.string.connection_test_reality_failed)
            msgL.contains("tls:") || msgL.contains("x509:") || msgL.contains("handshake") -> {
                app.getString(R.string.connection_test_tls_failed)
            }

            msgL.contains("no such host") -> app.getString(R.string.connection_test_domain_not_found)
            msgL.contains("context canceled") -> app.getString(R.string.connection_test_canceled)
            msgL.contains("eof") || msgL.contains("connection reset") -> {
                app.getString(R.string.connection_test_eof)
            }

            else -> clean
        }
    }

}