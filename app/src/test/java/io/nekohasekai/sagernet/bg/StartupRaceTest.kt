package io.nekohasekai.sagernet.bg

import android.app.Service
import android.content.Intent
import android.os.Looper
import io.nekohasekai.sagernet.SagerNet
import io.nekohasekai.sagernet.fmt.*
import kotlinx.coroutines.*
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.*
import org.robolectric.annotation.Config
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

class SlowStartService : Service(), BaseService.Interface {
    override val data = BaseService.Data(this)
    override val tag = "startup test"
    override var wakeLock: android.os.PowerManager.WakeLock? = null
    override var upstreamInterfaceName: String? = null
    override fun acquireWakeLock() = Unit
    override fun createNotification(profileName: String): ServiceNotification = error("unexpected notification")
    override fun onBind(intent: Intent) = data.binder
    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int) = START_NOT_STICKY
    var cleanups = 0
    var starts = 0
    var connected = 0
    override suspend fun killProcesses() { cleanups++ }
    override fun startRunner() { starts++ }
    override suspend fun lateInit() { connected++ }
}

@RunWith(RobolectricTestRunner::class)
@Config(application = SagerNet::class, sdk = [29], shadows = [QuietSagerNet::class, FixtureProcess::class, QuietNativeLog::class])
class StartupRaceTest {
    @Test fun stopDuringNativeStartCannotRepublishConnected() {
        val app = RuntimeEnvironment.getApplication()
        Shadows.shadowOf(app).declareComponentUnbindable(
            android.content.ComponentName(app, androidx.room.MultiInstanceInvalidationService::class.java))
        val controller = Robolectric.buildService(SlowStartService::class.java).create()
        val service = controller.get()
        val data = service.data
        val entered = CountDownLatch(1)
        val release = CountDownLatch(1)
        val main = Shadows.shadowOf(Looper.getMainLooper())
        try {
            data.state = BaseService.State.Connecting
            val task = CoroutineScope(Dispatchers.IO).launch(start = CoroutineStart.LAZY) {
                entered.countDown()
                release.await(5, TimeUnit.SECONDS)
                data.finishStartup(coroutineContext.job)
            }
            data.connectingJob = task
            task.start()
            assertTrue(entered.await(5, TimeUnit.SECONDS))
            service.stopRunner(true)
            service.stopRunner(true)
            assertEquals(BaseService.State.Stopping, data.state)
            release.countDown()
            runBlocking { withTimeout(5000) { task.join() } }
            val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(5)
            while (data.state != BaseService.State.Stopped && System.nanoTime() < deadline) {
                main.idle()
                Thread.sleep(5)
            }
            assertEquals(BaseService.State.Stopped, data.state)
            assertEquals(0, service.connected)
            assertEquals(1, service.cleanups)
            assertEquals(1, service.starts)
            val next = Job()
            data.state = BaseService.State.Connecting
            data.connectingJob = next
            runBlocking {
                data.finishStartup(Job())
                assertEquals(BaseService.State.Connecting, data.state)
                data.finishStartup(next)
            }
            assertEquals(1, service.connected)
            assertEquals(BaseService.State.Connected, data.state)
            next.complete()
        } finally {
            release.countDown()
            data.binder.close()
            controller.destroy()
        }
    }
}
