package io.nekohasekai.sagernet.ui

import android.net.Network
import android.os.SystemClock
import io.nekohasekai.sagernet.R
import io.nekohasekai.sagernet.SagerNet
import io.nekohasekai.sagernet.database.DataStore
import io.nekohasekai.sagernet.database.ProxyEntity
import io.nekohasekai.sagernet.ktx.Logs
import io.nekohasekai.sagernet.ktx.app
import io.nekohasekai.sagernet.ktx.isIpAddress
import io.nekohasekai.sagernet.ktx.readableMessage
import io.nekohasekai.sagernet.ktx.runOnMainDispatcher
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import okhttp3.internal.closeQuietly
import java.net.InetSocketAddress
import java.net.Socket
import java.net.UnknownHostException
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.ConcurrentLinkedQueue
import java.util.concurrent.atomic.AtomicBoolean

internal object ConnectionTestCoordinator {

    private val runningTestLock = Any()
    private var runningTestOwner: Any? = null

    internal fun tryAcquireRunningTest(): Any? = synchronized(runningTestLock) {
        if (DataStore.runningTest) return null
        val token = Any()
        runningTestOwner = token
        DataStore.runningTest = true
        token
    }

    internal fun releaseRunningTest(token: Any) = synchronized(runningTestLock) {
        if (runningTestOwner === token) {
            runningTestOwner = null
            DataStore.runningTest = false
        }
    }

    internal suspend fun tcpPingProfile(
        profile: ProxyEntity,
        networkProvider: () -> Network? = { SagerNet.underlyingNetwork },
        socketFactory: (Network?) -> Socket = { it?.socketFactory?.createSocket() ?: Socket() },
        connectTimeoutMs: Int = 3000,
    ) {
        val bean = profile.requireBean()
        profile.status = 0
        profile.ping = 0
        profile.error = null

        var address = bean.serverAddress
        if (!address.isIpAddress()) {
            val network = networkProvider()
            if (network == null) {
                profile.status = 2
                profile.error = app.getString(R.string.connection_test_fail)
                return
            }
            try {
                network.getAllByName(address).firstOrNull()?.hostAddress?.let {
                    address = it
                }
            } catch (_: UnknownHostException) {
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                profile.status = 2
                profile.error = e.readableMessage.ifBlank {
                    app.getString(R.string.connection_test_unreachable)
                }
                return
            }
        }

        currentCoroutineContext().ensureActive()
        if (!address.isIpAddress()) {
            profile.status = 2
            profile.error = app.getString(R.string.connection_test_domain_not_found)
            return
        }

        val socket = socketFactory(networkProvider())
        try {
            socket.soTimeout = connectTimeoutMs
            socket.bind(InetSocketAddress(0))
            val start = SystemClock.elapsedRealtime()
            socket.connect(InetSocketAddress(address, bean.serverPort), connectTimeoutMs)
            currentCoroutineContext().ensureActive()
            profile.status = 1
            profile.ping = (SystemClock.elapsedRealtime() - start).toInt()
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            val message = e.readableMessage
            profile.status = 2
            when {
                !message.contains("failed:") -> {
                    profile.error = app.getString(R.string.connection_test_timeout)
                }
                message.contains("ECONNREFUSED") -> {
                    profile.error = app.getString(R.string.connection_test_refused)
                }
                message.contains("ENETUNREACH") -> {
                    profile.error = app.getString(R.string.connection_test_unreachable)
                }
                else -> {
                    profile.status = 3
                    profile.error = message
                }
            }
        } finally {
            socket.closeQuietly()
        }
    }

    internal fun runBatch(
        scope: CoroutineScope,
        concurrency: Int,
        loadProfiles: suspend () -> List<ProxyEntity>,
        testProfile: suspend (ProxyEntity) -> Unit,
        onTotalKnown: (Int) -> Unit = {},
        onProgress: (ProxyEntity) -> Unit = {},
        onPersist: suspend (List<ProxyEntity>) -> Unit = {},
        onFinished: () -> Unit = {},
    ): Job? {
        val token = tryAcquireRunningTest() ?: return null
        val results: MutableSet<ProxyEntity> = ConcurrentHashMap.newKeySet()
        val finishedOnce = AtomicBoolean(false)

        val job = scope.launch(Dispatchers.Default) {
            try {
                val profilesList = loadProfiles()
                onTotalKnown(profilesList.size)
                if (profilesList.isNotEmpty()) {
                    val queue = ConcurrentLinkedQueue(profilesList)
                    val workerCount = concurrency.coerceIn(1, profilesList.size)
                    coroutineScope {
                        repeat(workerCount) {
                            launch(Dispatchers.IO) {
                                while (isActive) {
                                    val profile = queue.poll() ?: break
                                    try {
                                        testProfile(profile)
                                    } catch (e: CancellationException) {
                                        throw e
                                    } catch (e: Exception) {
                                        Logs.w(e)
                                        profile.status = 3
                                        profile.error = e.readableMessage
                                    }
                                    results.add(profile)
                                    if (isActive) {
                                        onProgress(profile)
                                    }
                                }
                            }
                        }
                    }
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Logs.w(e)
            } finally {
                withContext(NonCancellable) {
                    try {
                        if (results.isNotEmpty()) {
                            runCatching { onPersist(results.toList()) }.onFailure(Logs::w)
                        }
                    } finally {
                        releaseRunningTest(token)
                        runCatching {
                            withContext(Dispatchers.Main.immediate) {
                                if (finishedOnce.compareAndSet(false, true)) {
                                    onFinished()
                                }
                            }
                        }.onFailure(Logs::w)
                    }
                }
            }
        }

        job.invokeOnCompletion {
            releaseRunningTest(token)
            if (finishedOnce.compareAndSet(false, true)) {
                runOnMainDispatcher { onFinished() }
            }
        }

        return job
    }
}
