package io.nekohasekai.sagernet.ui

import android.content.Context
import android.text.SpannableStringBuilder
import android.text.Spanned.SPAN_EXCLUSIVE_EXCLUSIVE
import android.text.style.ForegroundColorSpan
import android.view.LayoutInflater
import androidx.appcompat.app.AlertDialog
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import io.nekohasekai.sagernet.R
import io.nekohasekai.sagernet.database.ProxyEntity
import io.nekohasekai.sagernet.databinding.LayoutProgressListBinding
import io.nekohasekai.sagernet.ktx.app
import io.nekohasekai.sagernet.ktx.getColorAttr
import io.nekohasekai.sagernet.ktx.getColour
import io.nekohasekai.sagernet.ktx.runOnMainDispatcher
import moe.matsuri.nb4a.Protocols
import moe.matsuri.nb4a.Protocols.getProtocolColor
import moe.matsuri.nb4a.ui.ConnectionTestNotification
import java.util.concurrent.atomic.AtomicInteger

internal fun formatTestProfileStatus(profile: ProxyEntity, context: Context): Pair<String, Int> {
    return when (profile.status) {
        -1 -> profile.error.orEmpty() to context.getColorAttr(android.R.attr.textColorSecondary)
        0 -> context.getString(R.string.connection_test_testing) to
            context.getColorAttr(android.R.attr.textColorSecondary)
        1 -> context.getString(R.string.available, profile.ping) to
            context.getColour(R.color.material_green_500)
        2 -> profile.error.orEmpty() to context.getColour(R.color.material_red_500)
        3 -> {
            val err = Protocols.cleanUrlTestError(profile.error ?: "")
            val msg = Protocols.genFriendlyMsg(err)
            val text = if (msg != err) msg else context.getString(R.string.test_incomplete)
            text to context.getColour(R.color.material_red_500)
        }
        else -> "" to context.getColorAttr(android.R.attr.textColorSecondary)
    }
}

internal class ConnectionTestProgressDialog(
    private val context: Context,
    layoutInflater: LayoutInflater,
    private val groupName: String,
    private val isViewActive: () -> Boolean,
    private val onCancel: () -> Unit,
) {
    private val binding = LayoutProgressListBinding.inflate(layoutInflater)
    private val dialogStatus = AtomicInteger(0) // 1: hidden 2: cancelled
    private val finishedN = AtomicInteger(0)

    @Volatile
    var proxyN: Int = 0

    @Volatile
    private var notification: ConnectionTestNotification? = null

    private val dialog: AlertDialog = MaterialAlertDialogBuilder(context)
        .setView(binding.root)
        .setPositiveButton(R.string.minimize) { _, _ -> minimize() }
        .setNegativeButton(android.R.string.cancel) { _, _ -> onCancel() }
        .setCancelable(false)
        .create()

    fun show() {
        dialog.show()
    }

    fun minimize() {
        dialogStatus.set(1)
        notification = ConnectionTestNotification(
            app,
            "[$groupName] ${app.getString(R.string.connection_test)}"
        )
        runCatching { dialog.hide() }
    }

    fun update(profile: ProxyEntity) {
        val progress = finishedN.addAndGet(1)
        val status = dialogStatus.get()
        notification?.updateNotification(
            progress,
            proxyN,
            progress >= proxyN || status == 2
        )
        if (status >= 1) return
        runOnMainDispatcher {
            if (dialogStatus.get() >= 1 || !isViewActive()) return@runOnMainDispatcher
            val (profileStatusText, profileStatusColor) = formatTestProfileStatus(profile, context)
            val text = SpannableStringBuilder().apply {
                append("\n" + profile.displayName())
                append("\n")
                append(
                    profile.displayType(),
                    ForegroundColorSpan(context.getProtocolColor(profile.type)),
                    SPAN_EXCLUSIVE_EXCLUSIVE
                )
                append(" ")
                append(
                    profileStatusText,
                    ForegroundColorSpan(profileStatusColor),
                    SPAN_EXCLUSIVE_EXCLUSIVE
                )
                append("\n")
            }
            binding.nowTesting.text = text
            binding.progress.text = "$progress / $proxyN"
        }
    }

    fun dismissAndClear() {
        dialogStatus.set(2)
        notification?.updateNotification(0, 0, true)
        runCatching { dialog.dismiss() }
    }
}
