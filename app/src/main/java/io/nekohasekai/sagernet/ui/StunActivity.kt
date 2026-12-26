package io.nekohasekai.sagernet.ui

import android.os.Bundle
import androidx.appcompat.app.AlertDialog
import androidx.core.view.isVisible
import androidx.lifecycle.lifecycleScope
import io.nekohasekai.sagernet.R
import io.nekohasekai.sagernet.databinding.LayoutStunBinding
import io.nekohasekai.sagernet.ktx.readableMessage
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import libcore.Libcore

internal enum class StunStatus {
    SUCCESS,
    PARTIAL,
    FAILURE,
}

internal data class StunOutcome(
    val status: StunStatus,
    val text: String,
)

internal fun classifyStunResult(
    success: Boolean,
    discoverSuccess: Boolean,
    behaviorSuccess: Boolean,
    text: String,
    partialHeader: String,
): StunOutcome {
    val trimmed = text.trim()
    return when {
        success -> StunOutcome(StunStatus.SUCCESS, trimmed)
        discoverSuccess || behaviorSuccess -> {
            val combined = if (trimmed.isEmpty()) partialHeader else "$partialHeader\n\n$trimmed"
            StunOutcome(StunStatus.PARTIAL, combined)
        }
        else -> StunOutcome(StunStatus.FAILURE, trimmed)
    }
}

class StunActivity : ThemedActivity() {

    private lateinit var binding: LayoutStunBinding

    internal var stunExecutor: (String) -> StunOutcome = { server ->
        val raw = Libcore.stunTest(server)
        if (raw == null) {
            StunOutcome(StunStatus.FAILURE, "STUN test returned no result")
        } else {
            classifyStunResult(
                success = raw.success,
                discoverSuccess = raw.discoverSuccess,
                behaviorSuccess = raw.behaviorSuccess,
                text = raw.text.orEmpty(),
                partialHeader = getString(R.string.stun_partial_failure),
            )
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        binding = LayoutStunBinding.inflate(layoutInflater)
        setContentView(binding.root)
        setSupportActionBar(findViewById(R.id.toolbar))
        supportActionBar?.apply {
            setTitle(R.string.stun_test)
            setDisplayHomeAsUpEnabled(true)
            setHomeAsUpIndicator(R.drawable.baseline_arrow_back_24)
        }
        binding.stunTest.setOnClickListener {
            doTest()
        }
    }

    fun doTest() {
        if (!binding.stunTest.isEnabled) return
        binding.stunTest.isEnabled = false
        binding.waitLayout.isVisible = true
        val server = binding.natStunServer.text.toString()

        lifecycleScope.launch {
            try {
                val outcome = withContext(Dispatchers.Default) {
                    stunExecutor(server)
                }
                if (isFinishing || isDestroyed) return@launch
                binding.natResult.text = outcome.text
                if (outcome.status == StunStatus.FAILURE) {
                    showErrorDialog(outcome.text.ifBlank { getString(R.string.error_title) })
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                if (isFinishing || isDestroyed) return@launch
                val message = e.readableMessage
                binding.natResult.text = message
                showErrorDialog(message)
            } finally {
                if (!isFinishing && !isDestroyed) {
                    binding.waitLayout.isVisible = false
                    binding.stunTest.isEnabled = true
                }
            }
        }
    }

    private fun showErrorDialog(message: String) {
        AlertDialog.Builder(this)
            .setTitle(R.string.error_title)
            .setMessage(message)
            .setPositiveButton(android.R.string.ok, null)
            .runCatching { show() }
    }

}
