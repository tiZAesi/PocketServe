package com.tizaesi.landropserver.ui

import android.annotation.SuppressLint
import android.graphics.Bitmap
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.webkit.WebResourceError
import android.webkit.WebResourceRequest
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.TextView
import androidx.appcompat.app.AppCompatActivity
import com.google.android.material.color.MaterialColors
import com.google.android.material.snackbar.Snackbar
import com.tizaesi.landropserver.Accents
import com.tizaesi.landropserver.DshManager
import com.tizaesi.landropserver.Prefs
import com.tizaesi.landropserver.R
import com.tizaesi.landropserver.TermuxBridge
import com.tizaesi.landropserver.server.Terminal
import java.util.concurrent.Executors

/**
 * DSH 模式：AI 页直接内嵌 DeepSeek Harness 的网页版。
 *
 * DSH 装在 Termux 里（需要 Node.js），通过 `dsh web --port <端口>` 起服务；
 * 这里用 WebView 打开 127.0.0.1 上的页面，并注入移动端样式与当前主题色。
 */
class DshScreen(activity: AppCompatActivity) : Screen(activity) {

    private val executor = Executors.newSingleThreadExecutor { runnable ->
        Thread(runnable, "pocketserve-dsh").apply { isDaemon = true }
    }
    private var webView: WebView? = null
    private lateinit var statusText: TextView
    private lateinit var overlay: LinearLayout
    private lateinit var stack: FrameLayout

    override fun create(): View {
        val context = activity
        val root = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            layoutParams = ViewGroup.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT
            )
        }

        // 顶部工具条
        val bar = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(Ui.dp(context, 12), Ui.dp(context, 4), Ui.dp(context, 12), Ui.dp(context, 6))
        }
        statusText = Ui.mono(context, DshManager.webUrl(), 11f).apply {
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
            maxLines = 1
            ellipsize = android.text.TextUtils.TruncateAt.MIDDLE
        }
        bar.addView(statusText)
        bar.addView(smallButton(activity.getString(R.string.dsh_retry)) { reload() })
        bar.addView(smallButton(activity.getString(R.string.dsh_install)) { installDsh() })
        bar.addView(smallButton(activity.getString(R.string.dsh_switch_builtin)) {
            Prefs.agentMode = "builtin"
            (activity as? com.tizaesi.landropserver.MainActivity)?.reloadAiTab()
        })
        root.addView(bar)

        // 页面 + 兜底提示
        stack = FrameLayout(context).apply {
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f
            )
        }
        webView = buildWebView()
        stack.addView(webView, FrameLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT
        ))
        overlay = buildOverlay()
        stack.addView(overlay, FrameLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT
        ))
        root.addView(stack)

        load()
        return root
    }

    @SuppressLint("SetJavaScriptEnabled")
    private fun buildWebView(): WebView = WebView(activity).apply {
        settings.javaScriptEnabled = true
        settings.domStorageEnabled = true
        settings.databaseEnabled = true
        settings.loadWithOverviewMode = true
        settings.useWideViewPort = true
        settings.builtInZoomControls = false
        settings.allowFileAccess = false
        settings.mediaPlaybackRequiresUserGesture = false
        if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.LOLLIPOP) {
            settings.mixedContentMode = android.webkit.WebSettings.MIXED_CONTENT_ALWAYS_ALLOW
        }
        setBackgroundColor(
            MaterialColors.getColor(this, com.google.android.material.R.attr.colorSurface)
        )
        webViewClient = object : WebViewClient() {
            override fun onPageStarted(view: WebView?, url: String?, favicon: Bitmap?) {
                statusText.text = url ?: DshManager.webUrl()
            }

            override fun onPageFinished(view: WebView?, url: String?) {
                this@DshScreen.overlay.visibility = View.GONE
                injectMobileStyle(view)
            }

            override fun onReceivedError(
                view: WebView?,
                request: WebResourceRequest?,
                error: WebResourceError?
            ) {
                if (request?.isForMainFrame == true) {
                    this@DshScreen.overlay.visibility = View.VISIBLE
                }
            }
        }
    }

    /** 把桌面布局压成手机布局，并把强调色换成应用当前主题色。 */
    private fun injectMobileStyle(view: WebView?) {
        val accent = Accents.hex(Prefs.accent)
        val dark = (activity.resources.configuration.uiMode and
            android.content.res.Configuration.UI_MODE_NIGHT_MASK) ==
            android.content.res.Configuration.UI_MODE_NIGHT_YES
        val css = """
            (function(){
              var style = document.getElementById('pocketserve-mobile');
              if (!style) {
                style = document.createElement('style');
                style.id = 'pocketserve-mobile';
                document.head.appendChild(style);
              }
              style.textContent = `
                :root { --ps-accent: $accent; }
                html { -webkit-text-size-adjust: 100%; }
                body { max-width: 100vw; overflow-x: hidden; }
                @media (max-width: 760px) {
                  [class*="sidebar"], [data-sidebar] { display: none !important; }
                  [class*="composer"], textarea { font-size: 16px !important; }
                  button, [role="button"] { min-height: 44px; min-width: 44px; }
                  pre, table { overflow-x: auto; }
                  main, [class*="content"] { padding-left: 12px !important; padding-right: 12px !important; }
                }
              `;
              var meta = document.querySelector('meta[name=viewport]');
              if (!meta) {
                meta = document.createElement('meta');
                meta.name = 'viewport';
                document.head.appendChild(meta);
              }
              meta.content = 'width=device-width, initial-scale=1, viewport-fit=cover';
              document.documentElement.style.setProperty('--dsw-alias-brand-primary', '$accent');
              document.documentElement.dataset.psTheme = '${if (dark) "dark" else "light"}';
            })();
        """.trimIndent()
        view?.evaluateJavascript(css, null)
    }

    private fun buildOverlay(): LinearLayout {
        val context = activity
        val box = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER
            setPadding(Ui.dp(context, 24), Ui.dp(context, 24), Ui.dp(context, 24), Ui.dp(context, 24))
            setBackgroundColor(
                MaterialColors.getColor(this, com.google.android.material.R.attr.colorSurface)
            )
            visibility = View.GONE
        }
        box.addView(Ui.title(context, context.getString(R.string.dsh_offline)).apply {
            textSize = 16f
            gravity = Gravity.CENTER
        })
        box.addView(Ui.body(context, context.getString(R.string.dsh_offline_hint)).apply {
            textSize = 12.5f
            gravity = Gravity.CENTER
            setPadding(0, Ui.dp(context, 8), 0, 0)
        })
        box.addView(Ui.tonalButton(context, context.getString(R.string.dsh_install)).apply {
            setOnClickListener { installDsh() }
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply { topMargin = Ui.dp(context, 14) }
        })
        box.addView(Ui.outlinedButton(context, context.getString(R.string.dsh_start)).apply {
            setOnClickListener { startDsh() }
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply { topMargin = Ui.dp(context, 8) }
        })
        box.addView(Ui.outlinedButton(context, context.getString(R.string.dsh_retry)).apply {
            setOnClickListener { reload() }
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply { topMargin = Ui.dp(context, 8) }
        })
        return box
    }

    private fun smallButton(text: String, onClick: () -> Unit) =
        Ui.outlinedButton(activity, text).apply {
            textSize = 11f
            minHeight = Ui.dp(activity, 30)
            setPadding(Ui.dp(activity, 8), 0, Ui.dp(activity, 8), 0)
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply { marginStart = Ui.dp(activity, 4) }
            setOnClickListener { onClick() }
        }

    private fun load() {
        statusText.text = DshManager.webUrl()
        webView?.loadUrl(DshManager.webUrl())
    }

    private fun reload() {
        overlay.visibility = View.GONE
        load()
    }

    /** 安装：Termux 里跑 npm 安装；没有 Termux 时提示。 */
    private fun installDsh() {
        val context = activity
        if (!DshManager.hasTermux(context) && !DshManager.hasLocalNode()) {
            Snackbar.make(
                activity.window.decorView,
                R.string.dsh_need_termux,
                Snackbar.LENGTH_LONG
            ).setAction(R.string.termux_install) { TermuxBridge.openInstallPage(context) }.show()
            return
        }
        Snackbar.make(activity.window.decorView, R.string.dsh_install, Snackbar.LENGTH_LONG).show()
        val channel = DshManager.install(context)
        if (channel == null) {
            Snackbar.make(activity.window.decorView, R.string.dsh_need_termux, Snackbar.LENGTH_LONG).show()
            return
        }
        // 安装后自动尝试启动（Termux 通道是异步的，这里给一段时间）
        executor.execute {
            if (DshManager.waitUntilReady(25_000)) {
                activity.runOnUiThread { reload() }
            }
        }
    }

    private fun startDsh() {
        val context = activity
        val channel = DshManager.start(context)
        if (channel == null) {
            Snackbar.make(activity.window.decorView, R.string.dsh_need_termux, Snackbar.LENGTH_LONG).show()
            return
        }
        executor.execute {
            val ready = DshManager.waitUntilReady(30_000)
            activity.runOnUiThread {
                if (ready) {
                    overlay.visibility = View.GONE
                    statusText.text = activity.getString(R.string.dsh_running)
                    reload()
                } else {
                    overlay.visibility = View.VISIBLE
                    Snackbar.make(activity.window.decorView, R.string.dsh_offline, Snackbar.LENGTH_LONG).show()
                }
            }
        }
    }

    override fun refresh() {
        if (::statusText.isInitialized) {
            executor.execute {
                val ready = DshManager.probe()
                activity.runOnUiThread {
                    statusText.text = if (ready) {
                        DshManager.webUrl()
                    } else {
                        activity.getString(R.string.dsh_offline) + " · " + DshManager.webUrl()
                    }
                    if (ready) overlay.visibility = View.GONE
                }
            }
        }
    }

    override fun onDestroy() {
        webView?.let {
            (it.parent as? ViewGroup)?.removeView(it)
            it.destroy()
        }
        webView = null
        executor.shutdownNow()
    }
}
