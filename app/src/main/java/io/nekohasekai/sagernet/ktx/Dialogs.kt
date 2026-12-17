package io.nekohasekai.sagernet.ktx

import android.app.Activity
import android.content.Context
import android.content.ContextWrapper
import android.widget.Toast
import androidx.appcompat.app.AlertDialog
import androidx.fragment.app.Fragment
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import io.nekohasekai.sagernet.R
import io.nekohasekai.sagernet.SagerNet

tailrec fun Context.findActivity(): Activity? = when (this) {
    is Activity -> this
    is ContextWrapper -> baseContext?.findActivity()
    else -> null
}

fun Context.alert(text: String, copyable: Boolean = false): AlertDialog {
    return MaterialAlertDialogBuilder(this).setTitle(R.string.error_title)
        .setMessage(text)
        .setPositiveButton(android.R.string.ok, null)
        .apply {
            if (copyable) {
                setNeutralButton(R.string.action_copy) { _, _ ->
                    if (SagerNet.trySetPrimaryClip(text)) {
                        Toast.makeText(this@alert, R.string.copy_success, Toast.LENGTH_SHORT).show()
                    }
                }
            }
        }
        .create()
}

fun Fragment.alert(text: String, copyable: Boolean = false) = requireContext().alert(text, copyable)

fun AlertDialog.tryToShow() {
    try {
        val activity = context.findActivity()
        if (activity != null && !activity.isFinishing && !activity.isDestroyed) {
            show()
        } else {
            Logs.w("AlertDialog.tryToShow skipped: host activity unavailable")
        }
    } catch (e: Exception) {
        Logs.e(e)
    }
}
