package io.nekohasekai.sagernet.group

import io.nekohasekai.sagernet.*
import io.nekohasekai.sagernet.database.DataStore
import io.nekohasekai.sagernet.database.GroupManager
import io.nekohasekai.sagernet.database.ProxyGroup
import io.nekohasekai.sagernet.database.SubscriptionBean
import io.nekohasekai.sagernet.fmt.AbstractBean
import io.nekohasekai.sagernet.fmt.tuic.TuicBean
import io.nekohasekai.sagernet.fmt.http.HttpBean
import io.nekohasekai.sagernet.fmt.hysteria.HysteriaBean
import io.nekohasekai.sagernet.fmt.naive.NaiveBean
import io.nekohasekai.sagernet.fmt.trojan.TrojanBean
import io.nekohasekai.sagernet.fmt.trojan_go.TrojanGoBean
import io.nekohasekai.sagernet.fmt.v2ray.StandardV2RayBean
import io.nekohasekai.sagernet.fmt.v2ray.isTLS
import io.nekohasekai.sagernet.ktx.*
import kotlinx.coroutines.*
import java.net.Inet4Address
import java.net.Inet6Address
import java.net.InetAddress
import java.util.*
import java.util.concurrent.atomic.AtomicInteger

@Suppress("EXPERIMENTAL_API_USAGE")
abstract class GroupUpdater {

    enum class Outcome { UPDATED, SKIPPED, RETRYABLE_FAILURE, CONTENT_FAILURE }

    abstract suspend fun doUpdate(
        proxyGroup: ProxyGroup,
        subscription: SubscriptionBean,
        userInterface: GroupManager.Interface?,
        byUser: Boolean
    )

    class Progress(val max: Int) {
        private val completed = AtomicInteger()
        val progress: Int get() = completed.get()
        fun advance() { completed.incrementAndGet() }
    }

    protected suspend fun forceResolve(profiles: List<AbstractBean>, groupId: Long?) {
        val ipv6Mode = DataStore.ipv6Mode
        val pending = lookupCandidates(profiles)
        if (pending.isEmpty()) return
        val progress = Progress(pending.size)
        if (groupId != null) {
            GroupUpdater.progress[groupId] = progress
            GroupManager.postReload(groupId)
        }
        newFixedThreadPoolContext(5, "DNS Lookup").use { lookupPool ->
            coroutineScope {
                for (profile in pending) {
                    launch(lookupPool) {
                        try {
                            val network = SagerNet.underlyingNetwork
                            val results = if (network != null && DataStore.enableFakeDns &&
                                DataStore.serviceState.started && DataStore.serviceMode == Key.MODE_VPN) {
                                network.getAllByName(profile.serverAddress).filterNotNull()
                            } else {
                                InetAddress.getAllByName(profile.serverAddress).filterNotNull()
                            }
                            ensureActive()
                            check(results.isNotEmpty()) { "empty response" }
                            rewriteAddress(profile, results, ipv6Mode)
                        } catch (error: CancellationException) {
                            throw error
                        } catch (error: Exception) {
                            Logs.d("Lookup ${profile.serverAddress} failed: ${error.readableMessage}", error)
                        }
                        if (groupId != null) {
                            progress.advance()
                            GroupManager.postReload(groupId)
                        }
                    }
                }
            }
        }
    }

    protected fun rewriteAddress(
        bean: AbstractBean, addresses: List<InetAddress>, ipv6First: Boolean
    ) {
        rewriteAddress(bean, addresses, if (ipv6First) IPv6Mode.PREFER else IPv6Mode.ENABLE)
    }

    protected fun rewriteAddress(
        bean: AbstractBean, addresses: List<InetAddress>, ipv6Mode: Int
    ) {
        val address = selectResolvedAddress(addresses, ipv6Mode)?.hostAddress ?: return

        with(bean) {
            when (this) {
                is HttpBean -> {
                    if (isTLS() && sni.isBlank()) sni = bean.serverAddress
                }
                is StandardV2RayBean -> {
                    when (security) {
                        "tls" -> if (sni.isBlank()) sni = bean.serverAddress
                    }
                }
                is TuicBean -> if (sni.isNullOrBlank()) sni = serverAddress
                is TrojanBean -> {
                    if (sni.isBlank()) sni = bean.serverAddress
                }
                is TrojanGoBean -> {
                    if (sni.isBlank()) sni = bean.serverAddress
                }
                is HysteriaBean -> {
                    if (sni.isBlank()) sni = bean.serverAddress
                }
            }

            bean.serverAddress = address
        }
    }

    companion object {

        internal fun lookupCandidates(profiles: List<AbstractBean>) =
            profiles.filterNot { it is NaiveBean || it.serverAddress.isIpAddress() }

        val updating = Collections.synchronizedSet<Long>(mutableSetOf())
        val progress = Collections.synchronizedMap<Long, Progress>(mutableMapOf())

        fun startUpdate(proxyGroup: ProxyGroup, byUser: Boolean) {
            runOnDefaultDispatcher {
                executeUpdate(proxyGroup, byUser)
            }
        }

        suspend fun executeUpdate(proxyGroup: ProxyGroup, byUser: Boolean): Boolean =
            executeUpdateResult(proxyGroup, byUser) == Outcome.UPDATED

        internal suspend fun executeUpdateResult(proxyGroup: ProxyGroup, byUser: Boolean,
            perform: (suspend (ProxyGroup, SubscriptionBean, GroupManager.Interface?, Boolean) -> Unit)? = null): Outcome {
            // A duplicate caller never owns the marker and must not clear the active update.
            if (!updating.add(proxyGroup.id)) return Outcome.SKIPPED
            var request = proxyGroup
            var generation: String? = null
            try {
                GroupManager.postReload(proxyGroup.id)
                generation = io.nekohasekai.sagernet.database.backup.BackupRestore.generation(
                    io.nekohasekai.sagernet.database.preference.PublicDatabase.instance)
                val snapshot = io.nekohasekai.sagernet.database.SagerDatabase.groupDao.getById(proxyGroup.id)
                    ?: throw io.nekohasekai.sagernet.database.DataValidationException(
                        io.nekohasekai.sagernet.database.DataValidationException.Reason.GROUP_REMOVED)
                request = snapshot
                val subscription = snapshot.subscription ?: return Outcome.SKIPPED
                val connected = DataStore.serviceState.connected
                val userInterface = GroupManager.userInterface
                if (byUser && (subscription.link.startsWith("http://") || subscription.updateWhenConnectedOnly) && !connected) {
                    if (userInterface == null || !userInterface.confirm(app.getString(R.string.update_subscription_warning)))
                        return Outcome.SKIPPED
                }
                if (perform == null) RawUpdater.update(snapshot, subscription, userInterface, byUser,
                    expectedGeneration = requireNotNull(generation))
                else perform(snapshot, subscription, userInterface, byUser)
                return Outcome.UPDATED
            } catch (error: CancellationException) {
                throw error
            } catch (error: Exception) {
                Logs.w(error)
                try {
                    if (generation != null) SubscriptionUpdate.recordFailure(
                        io.nekohasekai.sagernet.database.SagerDatabase.instance, request, error.readableMessage,
                        generation, io.nekohasekai.sagernet.database.preference.PublicDatabase.instance)
                } catch (storageError: Exception) { Logs.w(storageError) }
                GroupManager.userInterface?.onUpdateFailure(proxyGroup, error)
                return if (error is RawUpdater.DownloadFailure && error.retryable) Outcome.RETRYABLE_FAILURE else Outcome.CONTENT_FAILURE
            } finally {
                withContext(NonCancellable) {
                    try {
                        finishUpdate(proxyGroup)
                    } catch (error: Exception) {
                        Logs.w(error)
                    }
                }
            }
        }

        suspend fun finishUpdate(proxyGroup: ProxyGroup) {
            updating.remove(proxyGroup.id)
            progress.remove(proxyGroup.id)
            GroupManager.postUpdate(proxyGroup.id)
        }

        internal fun selectResolvedAddress(
            addresses: List<InetAddress>, ipv6Mode: Int
        ): InetAddress? = when (ipv6Mode) {
            IPv6Mode.DISABLE -> addresses.firstOrNull { it is Inet4Address }
            IPv6Mode.PREFER -> addresses.firstOrNull { it is Inet6Address }
                ?: addresses.firstOrNull { it is Inet4Address }
                ?: addresses.firstOrNull()
            IPv6Mode.ONLY -> addresses.firstOrNull { it is Inet6Address }
            else -> addresses.firstOrNull { it is Inet4Address }
                ?: addresses.firstOrNull { it is Inet6Address }
                ?: addresses.firstOrNull()
        }

    }

}