package io.nekohasekai.sagernet.ktx

import android.content.ComponentName
import android.content.DialogInterface
import android.os.Looper
import android.view.ContextThemeWrapper
import androidx.room.MultiInstanceInvalidationService
import io.nekohasekai.sagernet.R
import io.nekohasekai.sagernet.SagerNet
import io.nekohasekai.sagernet.bg.QuietNativeLog
import io.nekohasekai.sagernet.fmt.FixtureProcess
import io.nekohasekai.sagernet.fmt.QuietSagerNet
import io.nekohasekai.sagernet.ui.ThemedActivity
import moe.matsuri.nb4a.Protocols
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows
import org.robolectric.annotation.Config
import org.robolectric.annotation.SQLiteMode

class DialogHostActivity : ThemedActivity()

@RunWith(RobolectricTestRunner::class)
@Config(application = SagerNet::class, sdk = [29], shadows = [QuietSagerNet::class, FixtureProcess::class, QuietNativeLog::class])
@SQLiteMode(SQLiteMode.Mode.NATIVE)
class DialogsAndProtocolsTest {

    @Before
    fun setup() {
        val app = RuntimeEnvironment.getApplication()
        Shadows.shadowOf(app).declareComponentUnbindable(
            ComponentName(app, MultiInstanceInvalidationService::class.java)
        )
    }

    @Test
    fun findActivityUnwrapsNestedContextWrappersAndReturnsNullForApplication() {
        val controller = Robolectric.buildActivity(DialogHostActivity::class.java).setup()
        try {
            val activity = controller.get()
            val wrapped = ContextThemeWrapper(
                ContextThemeWrapper(activity, R.style.Theme_SagerNet),
                R.style.Theme_SagerNet_Dialog,
            )
            assertSame(activity, activity.findActivity())
            assertSame(activity, wrapped.findActivity())
            assertNull(SagerNet.application.findActivity())
        } finally {
            controller.pause().stop().destroy()
        }
    }

    @Test
    fun alertTryToShowDisplaysDialogForActiveActivityAndSupportsCopy() {
        val controller = Robolectric.buildActivity(DialogHostActivity::class.java).setup().visible()
        try {
            val activity = controller.get()
            val message = "failed to create session: EOF"
            val dialog = activity.alert(message, copyable = true)
            dialog.tryToShow()
            assertTrue(dialog.isShowing)

            val copyButton = dialog.getButton(DialogInterface.BUTTON_NEUTRAL)
            assertEquals(activity.getString(R.string.action_copy), copyButton.text.toString())
            copyButton.performClick()
            Shadows.shadowOf(Looper.getMainLooper()).idle()
            assertEquals(message, SagerNet.getClipboardText())
            dialog.dismiss()
            Shadows.shadowOf(Looper.getMainLooper()).idle()

            activity.finish()
            val afterFinish = activity.alert("should not show")
            afterFinish.tryToShow()
            assertFalse(afterFinish.isShowing)
        } finally {
            controller.pause().stop().destroy()
        }
    }

    @Test
    fun cleanUrlTestErrorStripsRedactedAndRawHttpPrefixes() {
        assertEquals(
            "failed to create session: EOF",
            Protocols.cleanUrlTestError("""Get "http://[redacted]": failed to create session: EOF"""),
        )
        assertEquals(
            "failed to create session: EOF",
            Protocols.cleanUrlTestError("Get http://[redacted]: failed to create session: EOF"),
        )
        assertEquals(
            "failed to create session: EOF",
            Protocols.cleanUrlTestError("get http://[redacted]:failed to create session: EOF"),
        )
        assertEquals(
            "connection refused",
            Protocols.cleanUrlTestError("HEAD https://cp.cloudflare.com:443/generate_204: connection refused"),
        )
        assertEquals(
            "reality verification failed",
            Protocols.cleanUrlTestError("  reality verification failed  "),
        )
        assertEquals(
            "Get \"http://[redacted]\":",
            Protocols.cleanUrlTestError("Get \"http://[redacted]\":"),
        )
    }

    @Test
    fun genFriendlyMsgMapsCommonNetworkAndProtocolErrors() {
        assertEquals(
            app.getString(R.string.connection_test_timeout),
            Protocols.genFriendlyMsg("""Get "http://[redacted]": context deadline exceeded"""),
        )
        assertEquals(
            app.getString(R.string.connection_test_refused),
            Protocols.genFriendlyMsg("dial tcp 1.2.3.4:443: connect: connection refused"),
        )
        assertEquals(
            app.getString(R.string.connection_test_closed),
            Protocols.genFriendlyMsg("io: read/write on closed pipe"),
        )
        assertEquals(
            app.getString(R.string.connection_test_reality_failed),
            Protocols.genFriendlyMsg("""Get "http://[redacted]": reality verification failed"""),
        )
        assertEquals(
            app.getString(R.string.connection_test_tls_failed),
            Protocols.genFriendlyMsg("tls: first record does not look like a TLS handshake"),
        )
        assertEquals(
            app.getString(R.string.connection_test_domain_not_found),
            Protocols.genFriendlyMsg("lookup invalid.example: no such host"),
        )
        assertEquals(
            app.getString(R.string.connection_test_canceled),
            Protocols.genFriendlyMsg("failed to create session: context canceled"),
        )
        assertEquals(
            app.getString(R.string.connection_test_eof),
            Protocols.genFriendlyMsg("""Get "http://[redacted]": failed to create session: EOF"""),
        )
        assertEquals(
            "custom core error",
            Protocols.genFriendlyMsg("""Get "http://[redacted]": custom core error"""),
        )
    }
}
