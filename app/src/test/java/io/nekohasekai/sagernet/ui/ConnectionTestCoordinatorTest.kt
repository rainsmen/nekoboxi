package io.nekohasekai.sagernet.ui

import android.content.ComponentName
import android.os.Bundle
import android.os.Looper
import androidx.appcompat.app.AlertDialog
import androidx.room.MultiInstanceInvalidationService
import io.nekohasekai.sagernet.Key
import io.nekohasekai.sagernet.R
import io.nekohasekai.sagernet.SagerNet
import io.nekohasekai.sagernet.bg.ProxyService
import io.nekohasekai.sagernet.bg.QuietNativeLog
import io.nekohasekai.sagernet.bg.VpnService
import io.nekohasekai.sagernet.database.DataStore
import io.nekohasekai.sagernet.database.ProxyEntity
import io.nekohasekai.sagernet.database.ProxyGroup
import io.nekohasekai.sagernet.database.SagerDatabase
import io.nekohasekai.sagernet.fmt.FixtureProcess
import io.nekohasekai.sagernet.fmt.QuietSagerNet
import io.nekohasekai.sagernet.fmt.socks.SOCKSBean
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows
import org.robolectric.annotation.Config
import org.robolectric.annotation.SQLiteMode
import org.robolectric.shadows.ShadowDialog
import java.net.ServerSocket
import java.time.Duration
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger

@RunWith(RobolectricTestRunner::class)
@Config(application = SagerNet::class, sdk = [29], shadows = [QuietSagerNet::class, FixtureProcess::class, QuietNativeLog::class])
@SQLiteMode(SQLiteMode.Mode.NATIVE)
class ConnectionTestCoordinatorTest {

    private fun await(check: () -> Boolean) {
        val deadline = System.nanoTime() + 10_000_000_000L
        while (System.nanoTime() < deadline) {
            Shadows.shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(50))
            if (check()) return
            Thread.sleep(10)
        }
        assertTrue("condition did not settle", check())
    }

    @Before fun setup() {
        val app = RuntimeEnvironment.getApplication()
        val shadowApp = Shadows.shadowOf(app)
        shadowApp.declareComponentUnbindable(
            ComponentName(app, MultiInstanceInvalidationService::class.java)
        )
        shadowApp.declareComponentUnbindable(ComponentName(app, ProxyService::class.java))
        shadowApp.declareComponentUnbindable(ComponentName(app, VpnService::class.java))
        DataStore.runningTest = false
        SagerNet.underlyingNetwork = null
    }

    @After fun cleanup() {
        DataStore.runningTest = false
        SagerNet.underlyingNetwork = null
        ShadowDialog.reset()
    }

    @Test fun nullUnderlyingNetworkFailsGracefullyAndReleasesRunningTest() {
        val domainProfile = ProxyEntity(id = 1, groupId = 1).apply {
            putBean(SOCKSBean().apply {
                initializeDefaultValues()
                serverAddress = "unreachable.example"
                serverPort = 1080
            })
        }
        val scope = CoroutineScope(SupervisorJob())
        val finished = CountDownLatch(1)
        var persisted: List<ProxyEntity> = emptyList()

        val job = ConnectionTestCoordinator.runBatch(
            scope = scope,
            concurrency = 2,
            loadProfiles = { listOf(domainProfile) },
            testProfile = { ConnectionTestCoordinator.tcpPingProfile(it, networkProvider = { null }) },
            onPersist = { persisted = it },
            onFinished = { finished.countDown() },
        )
        assertNotNull(job)
        await { finished.count == 0L }

        assertEquals(2, domainProfile.status)
        assertEquals(RuntimeEnvironment.getApplication().getString(R.string.connection_test_fail), domainProfile.error)
        assertEquals(1, persisted.size)
        assertFalse(DataStore.runningTest)

        // A subsequent run can start immediately and succeed against a local socket.
        ServerSocket(0).use { server ->
            val ipProfile = ProxyEntity(id = 2, groupId = 1).apply {
                putBean(SOCKSBean().apply {
                    initializeDefaultValues()
                    serverAddress = "127.0.0.1"
                    serverPort = server.localPort
                })
            }
            val finished2 = CountDownLatch(1)
            val job2 = ConnectionTestCoordinator.runBatch(
                scope = scope,
                concurrency = 1,
                loadProfiles = { listOf(ipProfile) },
                testProfile = { ConnectionTestCoordinator.tcpPingProfile(it) },
                onFinished = { finished2.countDown() },
            )
            assertNotNull(job2)
            await { finished2.count == 0L }
            assertEquals(1, ipProfile.status)
            assertFalse(DataStore.runningTest)
        }
        scope.cancel()
    }

    @Test fun unexpectedExceptionInLoaderReleasesRunningTest() {
        val scope = CoroutineScope(SupervisorJob())
        val finished = CountDownLatch(1)
        val job = ConnectionTestCoordinator.runBatch(
            scope = scope,
            concurrency = 1,
            loadProfiles = { error("boom during load") },
            testProfile = {},
            onFinished = { finished.countDown() },
        )
        assertNotNull(job)
        await { finished.count == 0L }
        assertFalse(DataStore.runningTest)

        val secondFinished = CountDownLatch(1)
        val secondJob = ConnectionTestCoordinator.runBatch(
            scope = scope,
            concurrency = 1,
            loadProfiles = { emptyList() },
            testProfile = {},
            onFinished = { secondFinished.countDown() },
        )
        assertNotNull(secondJob)
        await { secondFinished.count == 0L }
        assertFalse(DataStore.runningTest)
        scope.cancel()
    }

    @Test fun cancellingScopeReleasesRunningTestAndPersistsCompletedResults() = runBlocking {
        val p1 = ProxyEntity(id = 1, groupId = 1).apply { putBean(SOCKSBean().apply { initializeDefaultValues() }) }
        val p2 = ProxyEntity(id = 2, groupId = 1).apply { putBean(SOCKSBean().apply { initializeDefaultValues() }) }
        val enteredSecond = CountDownLatch(1)
        val blockSecond = CompletableDeferred<Unit>()
        val persistedCount = AtomicInteger(0)
        val finished = CountDownLatch(1)
        val scope1 = CoroutineScope(SupervisorJob())

        val job1 = ConnectionTestCoordinator.runBatch(
            scope = scope1,
            concurrency = 1,
            loadProfiles = { listOf(p1, p2) },
            testProfile = { entity ->
                if (entity.id == 1L) {
                    entity.status = 1
                    entity.ping = 42
                } else {
                    enteredSecond.countDown()
                    blockSecond.await()
                }
            },
            onPersist = { persistedCount.set(it.size) },
            onFinished = { finished.countDown() },
        )
        assertNotNull(job1)
        assertTrue(enteredSecond.await(5, TimeUnit.SECONDS))
        assertTrue(DataStore.runningTest)

        scope1.cancel()
        await { finished.count == 0L }

        assertEquals(1, persistedCount.get())
        assertFalse(DataStore.runningTest)

        val scope2 = CoroutineScope(SupervisorJob())
        val finished2 = CountDownLatch(1)
        val job2 = ConnectionTestCoordinator.runBatch(
            scope = scope2,
            concurrency = 1,
            loadProfiles = { emptyList() },
            testProfile = {},
            onFinished = { finished2.countDown() },
        )
        assertNotNull(job2)
        await { finished2.count == 0L }
        assertFalse(DataStore.runningTest)
        scope2.cancel()
    }

    @Test fun destroyingConfigurationFragmentCancelsTestAndDismissesDialog() {
        val app = RuntimeEnvironment.getApplication()
        val shadowApp = Shadows.shadowOf(app)
        shadowApp.declareComponentUnbindable(
            ComponentName(app, MultiInstanceInvalidationService::class.java)
        )
        shadowApp.declareComponentUnbindable(ComponentName(app, ProxyService::class.java))
        shadowApp.declareComponentUnbindable(ComponentName(app, VpnService::class.java))
        DataStore.serviceMode = Key.MODE_PROXY
        DataStore.rulesFirstCreate = true
        val db = SagerDatabase.instance
        db.clearAllTables()
        db.groupDao().insert(listOf(ProxyGroup(id = 1, name = "test-group", ungrouped = true)))
        DataStore.selectedGroup = 1L
        val node = ProxyEntity(id = 1, groupId = 1).apply {
            putBean(SOCKSBean().apply {
                initializeDefaultValues()
                serverAddress = "unreachable.example"
                serverPort = 1080
            })
        }
        db.proxyDao().insert(listOf(node))

        val controller = Robolectric.buildActivity(MainActivity::class.java).create(Bundle()).start().resume()
        try {
            val activity = controller.get()
            activity.displayFragmentWithId(R.id.nav_configuration)
            Shadows.shadowOf(Looper.getMainLooper()).idle()

            val fragment = activity.supportFragmentManager.findFragmentById(R.id.fragment_holder) as ConfigurationFragment
            fragment.pingTest(false)
            val dialog = ShadowDialog.getLatestDialog() as? AlertDialog
            assertNotNull(dialog)
            assertTrue(dialog!!.isShowing)

            controller.pause().stop().destroy()
            Shadows.shadowOf(Looper.getMainLooper()).idle()

            assertFalse(dialog.isShowing)
            await { !DataStore.runningTest }
        } finally {
            runCatching { controller.pause().stop().destroy() }
        }
    }
}
