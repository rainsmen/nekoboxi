package io.nekohasekai.sagernet.ui

import android.os.Bundle
import android.os.Looper
import android.view.View
import androidx.appcompat.app.AlertDialog
import io.nekohasekai.sagernet.R
import io.nekohasekai.sagernet.SagerNet
import io.nekohasekai.sagernet.fmt.FixtureProcess
import io.nekohasekai.sagernet.fmt.QuietSagerNet
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowDialog
import java.time.Duration

@RunWith(RobolectricTestRunner::class)
@Config(application = SagerNet::class, sdk = [29], shadows = [QuietSagerNet::class, FixtureProcess::class])
class StunActivityTest {

    private fun await(check: () -> Boolean) {
        val deadline = System.nanoTime() + 10_000_000_000L
        while (System.nanoTime() < deadline) {
            Shadows.shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(50))
            if (check()) return
            Thread.sleep(10)
        }
        assertTrue("STUN UI did not settle", check())
    }

    @Test fun classifyStunResultCoversAllFourOutcomes() {
        val partialHeader = "Partial STUN result"

        val invalid = classifyStunResult(false, false, false, "STUN server address is empty", partialHeader)
        assertEquals(StunStatus.FAILURE, invalid.status)
        assertEquals("STUN server address is empty", invalid.text)

        val unreachable = classifyStunResult(
            false,
            false,
            false,
            "NAT Type: UDP is blocked\nBehaviorTest Error: NAT blocked.",
            partialHeader,
        )
        assertEquals(StunStatus.FAILURE, unreachable.status)
        assertTrue(unreachable.text.contains("UDP is blocked"))

        val partial = classifyStunResult(
            false,
            true,
            false,
            "NAT Type: Full cone NAT\nBehaviorTest Error: timeout",
            partialHeader,
        )
        assertEquals(StunStatus.PARTIAL, partial.status)
        assertTrue(partial.text.startsWith(partialHeader))
        assertTrue(partial.text.contains("Full cone NAT"))

        val full = classifyStunResult(
            true,
            true,
            true,
            "NAT Type: Full cone NAT\nMapping Behavior: EndpointIndependent",
            partialHeader,
        )
        assertEquals(StunStatus.SUCCESS, full.status)
        assertEquals("NAT Type: Full cone NAT\nMapping Behavior: EndpointIndependent", full.text)
    }

    @Test fun failureOutcomeShowsErrorDialogWithoutFinishingActivity() {
        ShadowDialog.reset()
        val controller = Robolectric.buildActivity(StunActivity::class.java).create(Bundle()).start().resume()
        try {
            val activity = controller.get()
            activity.stunExecutor = {
                StunOutcome(StunStatus.FAILURE, "Discover Error: invalid address")
            }
            val button = activity.findViewById<View>(R.id.stunTest)
            val waitLayout = activity.findViewById<View>(R.id.wait_layout)
            val resultView = activity.findViewById<android.widget.TextView>(R.id.nat_result)

            button.performClick()
            await { button.isEnabled && waitLayout.visibility == View.GONE }

            assertFalse(activity.isFinishing)
            assertEquals("Discover Error: invalid address", resultView.text.toString())
            val dialog = ShadowDialog.getLatestDialog() as? AlertDialog
            assertNotNull(dialog)
            assertTrue(dialog!!.isShowing)
            dialog.dismiss()
        } finally {
            controller.pause().stop().destroy()
        }
    }

    @Test fun partialAndSuccessOutcomesRenderResultWithoutErrorDialog() {
        ShadowDialog.reset()
        val controller = Robolectric.buildActivity(StunActivity::class.java).create(Bundle()).start().resume()
        try {
            val activity = controller.get()
            val button = activity.findViewById<View>(R.id.stunTest)
            val waitLayout = activity.findViewById<View>(R.id.wait_layout)
            val resultView = activity.findViewById<android.widget.TextView>(R.id.nat_result)

            val partialHeader = activity.getString(R.string.stun_partial_failure)
            activity.stunExecutor = {
                classifyStunResult(
                    success = false,
                    discoverSuccess = true,
                    behaviorSuccess = false,
                    text = "NAT Type: Full cone NAT\nBehaviorTest Error: timeout",
                    partialHeader = partialHeader,
                )
            }
            button.performClick()
            await { button.isEnabled && waitLayout.visibility == View.GONE && resultView.text.isNotEmpty() }

            assertFalse(activity.isFinishing)
            assertTrue(resultView.text.toString().contains(partialHeader))
            assertTrue(resultView.text.toString().contains("Full cone NAT"))
            assertNull(ShadowDialog.getLatestDialog())

            activity.stunExecutor = {
                classifyStunResult(
                    success = true,
                    discoverSuccess = true,
                    behaviorSuccess = true,
                    text = "NAT Type: Full cone NAT\nMapping Behavior: EndpointIndependent",
                    partialHeader = partialHeader,
                )
            }
            button.performClick()
            await { button.isEnabled && resultView.text.toString().contains("EndpointIndependent") }

            assertFalse(activity.isFinishing)
            assertEquals("NAT Type: Full cone NAT\nMapping Behavior: EndpointIndependent", resultView.text.toString())
            assertNull(ShadowDialog.getLatestDialog())
        } finally {
            controller.pause().stop().destroy()
        }
    }
}
