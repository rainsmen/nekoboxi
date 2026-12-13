package io.nekohasekai.sagernet.ui

import android.annotation.SuppressLint
import android.os.Bundle
import android.text.InputType
import android.view.MenuItem
import android.view.View
import android.webkit.*
import android.widget.EditText
import androidx.appcompat.widget.Toolbar
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import io.nekohasekai.sagernet.BuildConfig
import io.nekohasekai.sagernet.R
import io.nekohasekai.sagernet.database.DataStore
import io.nekohasekai.sagernet.databinding.LayoutWebviewBinding
import io.nekohasekai.sagernet.ktx.snackbar
import moe.matsuri.nb4a.utils.WebViewUtil
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull

// Fragment必须有一个无参public的构造函数，否则在数据恢复的时候，会报crash

class WebviewFragment : ToolbarFragment(R.layout.layout_webview), Toolbar.OnMenuItemClickListener {

    lateinit var mWebView: WebView

    private fun resolveDashboardUrl(rawUrl: String): String? {
        val parsed = rawUrl.trim().toHttpUrlOrNull() ?: return null
        if (parsed.scheme != "http" && parsed.scheme != "https") return null
        if ((parsed.host == "127.0.0.1" || parsed.host == "localhost") &&
            parsed.port == 9090 &&
            parsed.queryParameter("secret").isNullOrBlank()
        ) {
            val secret = DataStore.clashApiSecret.takeIf { it.isNotBlank() }
                ?: DataStore.getOrCreateClashApiSecret()
            return parsed.newBuilder().addQueryParameter("secret", secret).build().toString()
        }
        return parsed.toString()
    }

    private fun loadSafeUrl(rawUrl: String) {
        val safeUrl = resolveDashboardUrl(rawUrl)
        if (safeUrl == null) {
            snackbar(R.string.url_invalid).show()
            return
        }
        mWebView.loadUrl(safeUrl)
    }

    @SuppressLint("SetJavaScriptEnabled")
    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        super.onViewCreated(view, savedInstanceState)

        // layout
        toolbar.setTitle(R.string.menu_dashboard)
        toolbar.inflateMenu(R.menu.yacd_menu)
        toolbar.setOnMenuItemClickListener(this)

        val binding = LayoutWebviewBinding.bind(view)

        // webview
        WebView.setWebContentsDebuggingEnabled(BuildConfig.DEBUG)
        mWebView = binding.webview
        mWebView.settings.domStorageEnabled = true
        mWebView.settings.javaScriptEnabled = true
        mWebView.webViewClient = object : WebViewClient() {
            override fun shouldOverrideUrlLoading(view: WebView?, request: WebResourceRequest?): Boolean {
                val scheme = request?.url?.scheme?.lowercase()
                return scheme != "http" && scheme != "https"
            }

            override fun onReceivedError(
                view: WebView?, request: WebResourceRequest?, error: WebResourceError?
            ) {
                WebViewUtil.onReceivedError(view, request, error)
            }
        }
        loadSafeUrl(DataStore.yacdURL)
    }

    @SuppressLint("CheckResult")
    override fun onMenuItemClick(item: MenuItem): Boolean {
        when (item.itemId) {
            R.id.action_set_url -> {
                val view = EditText(context).apply {
                    inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_URI
                    setText(DataStore.yacdURL)
                }
                MaterialAlertDialogBuilder(requireContext()).setTitle(R.string.set_panel_url)
                    .setView(view)
                    .setPositiveButton(android.R.string.ok) { _, _ ->
                        val nextUrl = view.text.toString().trim()
                        if (resolveDashboardUrl(nextUrl) == null) {
                            snackbar(R.string.url_invalid).show()
                        } else {
                            DataStore.yacdURL = nextUrl
                            loadSafeUrl(nextUrl)
                        }
                    }
                    .setNegativeButton(android.R.string.cancel, null)
                    .show()
            }
            R.id.close -> {
                if (::mWebView.isInitialized) {
                    mWebView.onPause()
                    mWebView.removeAllViews()
                    mWebView.destroy()
                }
            }
        }
        return true
    }

    override fun onDestroyView() {
        if (::mWebView.isInitialized) {
            mWebView.onPause()
            mWebView.removeAllViews()
            mWebView.destroy()
        }
        super.onDestroyView()
    }
}
