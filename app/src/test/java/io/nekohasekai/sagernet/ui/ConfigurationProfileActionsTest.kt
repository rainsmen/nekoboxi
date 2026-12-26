package io.nekohasekai.sagernet.ui

import android.content.ComponentName
import androidx.room.MultiInstanceInvalidationService
import io.nekohasekai.sagernet.R
import io.nekohasekai.sagernet.SagerNet
import io.nekohasekai.sagernet.bg.QuietNativeLog
import io.nekohasekai.sagernet.database.ProxyEntity
import io.nekohasekai.sagernet.database.ProxyGroup
import io.nekohasekai.sagernet.database.SagerDatabase
import io.nekohasekai.sagernet.fmt.FixtureProcess
import io.nekohasekai.sagernet.fmt.QuietSagerNet
import io.nekohasekai.sagernet.fmt.socks.SOCKSBean
import io.nekohasekai.sagernet.ktx.getColorAttr
import io.nekohasekai.sagernet.ktx.getColour
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows
import org.robolectric.annotation.Config
import org.robolectric.annotation.SQLiteMode
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

@RunWith(RobolectricTestRunner::class)
@Config(application = SagerNet::class, sdk = [29], shadows = [QuietSagerNet::class, FixtureProcess::class, QuietNativeLog::class])
@SQLiteMode(SQLiteMode.Mode.NATIVE)
class ConfigurationProfileActionsTest {

    @Before fun setup() {
        val app = RuntimeEnvironment.getApplication()
        Shadows.shadowOf(app).declareComponentUnbindable(
            ComponentName(app, MultiInstanceInvalidationService::class.java)
        )
        SagerDatabase.instance.clearAllTables()
    }

    @Test fun formatTestProfileStatusCoversAllStatuses() {
        val context = RuntimeEnvironment.getApplication()
        val secondary = context.getColorAttr(android.R.attr.textColorSecondary)
        val green = context.getColour(R.color.material_green_500)
        val red = context.getColour(R.color.material_red_500)

        fun entity(status: Int, ping: Int = 0, error: String? = null) = ProxyEntity().apply {
            this.status = status
            this.ping = ping
            this.error = error
        }

        assertEquals("custom" to secondary, formatTestProfileStatus(entity(-1, error = "custom"), context))
        assertEquals(
            context.getString(R.string.connection_test_testing) to secondary,
            formatTestProfileStatus(entity(0), context)
        )
        assertEquals(
            context.getString(R.string.available, 88) to green,
            formatTestProfileStatus(entity(1, ping = 88), context)
        )
        assertEquals("Timeout" to red, formatTestProfileStatus(entity(2, error = "Timeout"), context))

        val unknownErr = formatTestProfileStatus(entity(3, error = "some obscure failure"), context)
        assertEquals(context.getString(R.string.test_incomplete) to red, unknownErr)

        val friendlyErr = formatTestProfileStatus(entity(3, error = "unexpected EOF"), context)
        assertEquals(context.getString(R.string.connection_test_eof) to red, friendlyErr)
    }

    @Test fun collectUnavailableDuplicatesAndFormatPreview() {
        fun socks(id: Long, name: String, host: String, status: Int): ProxyEntity {
            return ProxyEntity(id = id, groupId = 1).apply {
                this.status = status
                putBean(SOCKSBean().apply {
                    initializeDefaultValues()
                    this.name = name
                    this.serverAddress = host
                    this.serverPort = 1080
                })
            }
        }

        val list = listOf(
            socks(1, "untested", "a.example", status = 0),
            socks(2, "ok", "b.example", status = 1),
            socks(3, "failed", "b.example", status = 2),
            socks(4, "incomplete", "c.example", status = 3),
        )
        val unavailable = ConfigurationProfileActions.collectUnavailableProfiles(list)
        assertEquals(listOf(3L, 4L), unavailable.map { it.id })

        val duplicates = ConfigurationProfileActions.collectDuplicateProfiles(list)
        assertEquals(listOf(3L), duplicates.map { it.id })

        val many = (1L..25L).map { socks(it, "node-$it", "h$it.example", status = 2) }
        val preview = ConfigurationProfileActions.formatDuplicatePreview(many, maxItems = 20)
        val lines = preview.lines()
        assertEquals(21, lines.size)
        assertEquals("node-1", lines.first())
        assertEquals("node-20", lines[19])
        assertEquals("......", lines.last())
    }

    @Test fun parseImportedStreamHandlesPlainTextAndZip() = runBlocking {
        val plain = ConfigurationProfileActions.parseImportedStream("nodes.txt") {
            ByteArrayInputStream("socks5://127.0.0.1:1080#plain-node".toByteArray())
        }
        assertEquals(1, plain.size)
        assertEquals("plain-node", plain.single().name)

        val zipBytes = ByteArrayOutputStream().apply {
            ZipOutputStream(this).use { zip ->
                zip.putNextEntry(ZipEntry("dir/"))
                zip.closeEntry()
                zip.putNextEntry(ZipEntry("a.txt"))
                zip.write("socks5://127.0.0.1:1081#zip-a".toByteArray())
                zip.closeEntry()
                zip.putNextEntry(ZipEntry("b.txt"))
                zip.write("socks5://127.0.0.1:1082#zip-b".toByteArray())
                zip.closeEntry()
            }
        }.toByteArray()

        val zipped = ConfigurationProfileActions.parseImportedStream("bundle.zip") {
            ByteArrayInputStream(zipBytes)
        }
        assertEquals(listOf("zip-a", "zip-b"), zipped.map { it.name })
    }

    @Test fun clearGroupTestResultsResetsOnlyNonZeroStatuses() = runBlocking {
        SagerDatabase.groupDao.insert(listOf(ProxyGroup(id = 1, name = "g1")))
        val tested = ProxyEntity(id = 1, groupId = 1, status = 2, ping = 123, error = "err").apply {
            putBean(SOCKSBean().apply { initializeDefaultValues(); name = "n1" })
        }
        val clean = ProxyEntity(id = 2, groupId = 1, status = 0, ping = 0, error = null).apply {
            putBean(SOCKSBean().apply { initializeDefaultValues(); name = "n2" })
        }
        SagerDatabase.proxyDao.insert(listOf(tested, clean))

        val cleared = ConfigurationProfileActions.clearGroupTestResults(1L)
        assertEquals(1, cleared)

        val updated = SagerDatabase.proxyDao.getById(1L)!!
        assertEquals(0, updated.status)
        assertEquals(0, updated.ping)
        assertNull(updated.error)
    }
}
