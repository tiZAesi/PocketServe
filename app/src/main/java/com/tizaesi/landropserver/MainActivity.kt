package com.tizaesi.landropserver

import android.Manifest
import android.content.pm.PackageManager
import android.os.Build
import android.os.Bundle
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import androidx.activity.OnBackPressedCallback
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import androidx.core.view.ViewCompat
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.updatePadding
import com.google.android.material.appbar.MaterialToolbar
import com.google.android.material.bottomnavigation.BottomNavigationView
import com.google.android.material.snackbar.Snackbar
import com.tizaesi.landropserver.ui.AiScreen
import com.tizaesi.landropserver.ui.DevScreen
import com.tizaesi.landropserver.ui.DshScreen
import com.tizaesi.landropserver.ui.Screen
import com.tizaesi.landropserver.ui.ServerScreen
import com.tizaesi.landropserver.ui.SettingsScreen
import com.tizaesi.landropserver.ui.TerminalScreen

/**
 * 单 Activity + 底栏五页：服务 / 终端 / 开发 / AI / 设置。
 * 页面都用代码构建（见 ui 包），Activity 只负责切换与生命周期。
 */
class MainActivity : AppCompatActivity() {

    private lateinit var container: FrameLayout
    private lateinit var bottomNav: BottomNavigationView
    private lateinit var toolbar: MaterialToolbar
    private lateinit var screens: List<Screen>
    private lateinit var aiDsh: Screen
    private var aiMode: String? = null
    private val views = arrayOfNulls<View>(5)
    private var currentIndex = -1

    private val notificationPermission = registerForActivityResult(
        androidx.activity.result.contract.ActivityResultContracts.RequestPermission()
    ) { granted ->
        if (!granted) {
            Snackbar.make(container, R.string.notify_permission_denied, Snackbar.LENGTH_LONG).show()
        }
    }

    /** 站点上传用的文件选择器回调。 */
    private var zipPickCallback: ((android.net.Uri) -> Unit)? = null

    private val zipPicker = registerForActivityResult(
        androidx.activity.result.contract.ActivityResultContracts.OpenDocument()
    ) { uri ->
        val callback = zipPickCallback
        zipPickCallback = null
        if (uri != null) callback?.invoke(uri)
    }

    private val tabTitles = arrayOf(
        R.string.nav_server, R.string.nav_terminal, R.string.nav_dev, R.string.nav_ai, R.string.nav_settings
    )

    override fun onCreate(savedInstanceState: Bundle?) {
        // 主题色在 setContentView 之前覆盖，代码构建的界面就会用新颜色
        val overlay = Accents.overlayFor(Prefs.accent)
        if (overlay != 0) {
            setTheme(R.style.Theme_LanDrop)
            theme.applyStyle(overlay, true)
        }
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_main)

        toolbar = findViewById(R.id.toolbar)
        container = findViewById(R.id.container)
        bottomNav = findViewById(R.id.bottomNav)

        WindowCompat.setDecorFitsSystemWindows(window, false)
        ViewCompat.setOnApplyWindowInsetsListener(findViewById(R.id.toolbar)) { view, insets ->
            val bars = insets.getInsets(
                WindowInsetsCompat.Type.systemBars() or WindowInsetsCompat.Type.displayCutout()
            )
            view.updatePadding(top = bars.top)
            insets
        }
        ViewCompat.setOnApplyWindowInsetsListener(bottomNav) { view, insets ->
            val bars = insets.getInsets(WindowInsetsCompat.Type.systemBars())
            view.updatePadding(bottom = bars.bottom)
            insets
        }

        screens = listOf(
            ServerScreen(this),
            TerminalScreen(this),
            DevScreen(this),
            AiScreen(this),
            SettingsScreen(this)
        )
        aiDsh = DshScreen(this)

        bottomNav.setOnItemSelectedListener { item ->
            val index = when (item.itemId) {
                R.id.tab_server -> 0
                R.id.tab_terminal -> 1
                R.id.tab_dev -> 2
                R.id.tab_ai -> 3
                R.id.tab_settings -> 4
                else -> -1
            }
            if (index >= 0) show(index)
            true
        }

        onBackPressedDispatcher.addCallback(this, object : OnBackPressedCallback(true) {
            override fun handleOnBackPressed() {
                if (currentIndex != 0) {
                    bottomNav.selectedItemId = R.id.tab_server
                } else {
                    isEnabled = false
                    onBackPressedDispatcher.onBackPressed()
                }
            }
        })

        show(0)
        requestNotificationPermissionIfNeeded()
    }

    override fun onResume() {
        super.onResume()
        ServerManager.onChange = { runOnUiThread { refreshCurrent() } }
        // 让 AI 工具 / MCP 能改主题、切页、弹提示
        AppControl.onReload = { runOnUiThread { recreate() } }
        AppControl.onToast = { message -> runOnUiThread { Snackbar.make(container, message, Snackbar.LENGTH_SHORT).show() } }
        AppControl.onOpenTab = { tab ->
            runOnUiThread {
                val id = when (tab.lowercase()) {
                    "terminal" -> R.id.tab_terminal
                    "dev" -> R.id.tab_dev
                    "ai" -> R.id.tab_ai
                    "settings" -> R.id.tab_settings
                    else -> R.id.tab_server
                }
                bottomNav.selectedItemId = id
            }
        }
        refreshCurrent()
    }

    override fun onPause() {
        ServerManager.onChange = null
        AppControl.onReload = null
        AppControl.onToast = null
        AppControl.onOpenTab = null
        super.onPause()
    }

    override fun onDestroy() {
        screens.forEach { it.onDestroy() }
        aiDsh.onDestroy()
        super.onDestroy()
    }

    private fun screenAt(index: Int): Screen =
        if (index == 3 && Prefs.agentMode == "dsh") aiDsh else screens[index]

    private fun show(index: Int) {
        if (index == currentIndex && container.childCount > 0) return
        // AI 页的模式变了：丢弃缓存的视图，重建
        if (index == 3 && aiMode != Prefs.agentMode) {
            views[3]?.let { old -> (old.parent as? ViewGroup)?.removeView(old) }
            views[3] = null
            aiMode = Prefs.agentMode
        }
        currentIndex = index
        container.removeAllViews()
        // 页面视图只创建一次，切换底栏不丢状态（终端输出、对话记录都保留）
        val view: View = views[index] ?: screenAt(index).create().also { views[index] = it }
        (view.parent as? android.view.ViewGroup)?.removeView(view)
        container.addView(view)
        AppControl.currentTab = when (index) {
            1 -> "terminal"
            2 -> "dev"
            3 -> "ai"
            4 -> "settings"
            else -> "server"
        }
        toolbar.setTitle(tabTitles[index])
        toolbar.setSubtitle(R.string.app_subtitle)
        screenAt(index).refresh()
    }

    private fun refreshCurrent() {
        if (currentIndex in screens.indices) {
            screenAt(currentIndex).refresh()
        }
    }

    /** 供 DSH 页 / 设置页切换模式后立即重建 AI 页。 */
    fun reloadAiTab() {
        views[3]?.let { old -> (old.parent as? ViewGroup)?.removeView(old) }
        views[3] = null
        if (currentIndex == 3) {
            currentIndex = -1
            show(3)
        } else {
            bottomNav.selectedItemId = R.id.tab_ai
        }
    }

    /** 供「开发 → 站点」选择一个 zip 源码包。 */
    fun pickZip(callback: (android.net.Uri) -> Unit) {
        zipPickCallback = callback
        try {
            zipPicker.launch(arrayOf("application/zip", "application/octet-stream", "*/*"))
        } catch (e: Exception) {
            zipPickCallback = null
            Snackbar.make(container, "无法打开文件选择器", Snackbar.LENGTH_LONG).show()
        }
    }

    private fun requestNotificationPermissionIfNeeded() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            if (ContextCompat.checkSelfPermission(this, Manifest.permission.POST_NOTIFICATIONS) !=
                PackageManager.PERMISSION_GRANTED
            ) {
                notificationPermission.launch(Manifest.permission.POST_NOTIFICATIONS)
            }
        }
    }
}
