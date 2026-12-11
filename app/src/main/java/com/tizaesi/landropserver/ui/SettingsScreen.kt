package com.tizaesi.landropserver.ui

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Environment
import android.text.InputType
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.ArrayAdapter
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.Spinner
import android.widget.TextView
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import com.google.android.material.color.MaterialColors
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.google.android.material.materialswitch.MaterialSwitch
import com.google.android.material.snackbar.Snackbar
import com.tizaesi.landropserver.Accents
import com.tizaesi.landropserver.DocsActivity
import com.tizaesi.landropserver.DshManager
import com.tizaesi.landropserver.MainActivity
import com.tizaesi.landropserver.LicenseActivity
import com.tizaesi.landropserver.OpenSource
import com.tizaesi.landropserver.Prefs
import com.tizaesi.landropserver.R
import com.tizaesi.landropserver.ServerManager
import com.tizaesi.landropserver.ServerService
import com.tizaesi.landropserver.server.AiConfig
import com.tizaesi.landropserver.server.AiPresets
import java.io.File

/** 设置页：共享、安全、AI、关于。文案只讲事实与后果，不写宣传语。 */
class SettingsScreen(activity: AppCompatActivity) : Screen(activity) {

    private lateinit var tokenValue: TextView
    private lateinit var mcpValue: TextView
    private lateinit var aiValue: TextView
    private lateinit var rootValue: TextView
    private lateinit var portValue: TextView
    private lateinit var passwordValue: TextView
    private lateinit var versionValue: TextView
    private lateinit var accentValue: TextView
    private lateinit var themeModeValue: TextView
    private lateinit var languageValue: TextView
    private lateinit var agentModeValue: TextView

    override fun create(): View {
        val context = activity
        val content = Ui.screen(context).apply { setPadding(Ui.dp(context, 16), 0, Ui.dp(context, 16), 0) }

        // ---------------------------------------------------------- 访问与安全
        content.addView(Ui.sectionTitle(context, context.getString(R.string.settings_access)))
        val accessCard = Ui.card(context)
        val accessBody = Ui.cardBody(accessCard)
        accessBody.setPadding(0, Ui.dp(context, 4), 0, Ui.dp(context, 4))

        val rootRow = Ui.row(context, R.drawable.ic_folder, context.getString(R.string.share_dir), " ") {
            editRoot()
        }
        rootValue = (rootRow.getChildAt(1) as LinearLayout).getChildAt(1) as TextView
        accessBody.addView(rootRow)
        accessBody.addView(Ui.divider(context))

        val passwordRow = Ui.row(context, R.drawable.ic_lock, context.getString(R.string.share_password), " ") {
            editPassword()
        }
        passwordValue = (passwordRow.getChildAt(1) as LinearLayout).getChildAt(1) as TextView
        accessBody.addView(passwordRow)
        accessBody.addView(Ui.divider(context))

        val portRow = Ui.row(context, R.drawable.ic_speed, context.getString(R.string.share_port), " ") {
            editPort()
        }
        portValue = (portRow.getChildAt(1) as LinearLayout).getChildAt(1) as TextView
        accessBody.addView(portRow)
        accessBody.addView(Ui.divider(context))

        val readOnlyRow = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(Ui.dp(context, 4), Ui.dp(context, 10), Ui.dp(context, 4), Ui.dp(context, 10))
        }
        val roTexts = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
        }
        roTexts.addView(Ui.title(context, context.getString(R.string.read_only)).apply { textSize = 14.5f })
        roTexts.addView(Ui.body(context, context.getString(R.string.read_only_desc)).apply { textSize = 12f })
        readOnlyRow.addView(roTexts)
        readOnlyRow.addView(MaterialSwitch(context).apply {
            isChecked = Prefs.readOnly
            setOnCheckedChangeListener { _, checked ->
                Prefs.readOnly = checked
                if (ServerManager.isRunning()) {
                    ServerManager.restart(activity)
                    ServerService.start(activity)
                }
            }
        })
        accessBody.addView(readOnlyRow)
        content.addView(accessCard)

        // ---------------------------------------------------------------- 外观
        content.addView(Ui.sectionTitle(context, context.getString(R.string.settings_appearance)))
        val lookCard = Ui.card(context)
        val lookBody = Ui.cardBody(lookCard)
        lookBody.setPadding(0, Ui.dp(context, 4), 0, Ui.dp(context, 4))
        val accentRow = Ui.row(
            context, R.drawable.ic_ai, context.getString(R.string.settings_theme_color), " "
        ) { showAccentDialog() }
        accentValue = (accentRow.getChildAt(1) as LinearLayout).getChildAt(1) as TextView
        lookBody.addView(accentRow)
        lookBody.addView(Ui.divider(context))
        val modeRow = Ui.row(
            context, R.drawable.ic_settings, context.getString(R.string.settings_theme_mode), " "
        ) { showThemeModeDialog() }
        themeModeValue = (modeRow.getChildAt(1) as LinearLayout).getChildAt(1) as TextView
        lookBody.addView(modeRow)
        lookBody.addView(Ui.divider(context))
        val languageRow = Ui.row(
            context, R.drawable.ic_code, context.getString(R.string.settings_language), " "
        ) { showLanguageDialog() }
        languageValue = (languageRow.getChildAt(1) as LinearLayout).getChildAt(1) as TextView
        lookBody.addView(languageRow)
        lookBody.addView(Ui.divider(context))
        lookBody.addView(
            Ui.row(
                context, R.drawable.ic_info, context.getString(R.string.settings_docs),
                context.getString(R.string.settings_docs_desc)
            ) { activity.startActivity(Intent(activity, DocsActivity::class.java)) }
        )
        content.addView(lookCard)

        // ---------------------------------------------------------- 令牌 / MCP
        val apiCard = Ui.card(context)
        val apiBody = Ui.cardBody(apiCard)
        apiBody.setPadding(0, Ui.dp(context, 4), 0, Ui.dp(context, 4))
        val tokenRow = Ui.row(
            context, R.drawable.ic_key, context.getString(R.string.settings_token),
            context.getString(R.string.settings_token_desc)
        ) { copyToClipboard(Prefs.apiToken, "令牌已复制") }
        tokenValue = (tokenRow.getChildAt(1) as LinearLayout).getChildAt(1) as TextView
        apiBody.addView(tokenRow)
        apiBody.addView(Ui.divider(context))
        val mcpRow = Ui.row(
            context, R.drawable.ic_link, context.getString(R.string.settings_mcp),
            context.getString(R.string.settings_mcp_desc)
        ) { copyToClipboard(ServerManager.mcpUrl(), "MCP 地址已复制") }
        mcpValue = (mcpRow.getChildAt(1) as LinearLayout).getChildAt(1) as TextView
        apiBody.addView(mcpRow)

        val tokenActions = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            setPadding(0, Ui.dp(context, 4), 0, Ui.dp(context, 8))
        }
        tokenActions.addView(Ui.outlinedButton(context, context.getString(R.string.action_copy_token)).apply {
            textSize = 12f
            minHeight = Ui.dp(context, 34)
            setOnClickListener { copyToClipboard(Prefs.apiToken, "令牌已复制") }
        })
        tokenActions.addView(Ui.outlinedButton(context, context.getString(R.string.action_reset_token)).apply {
            textSize = 12f
            minHeight = Ui.dp(context, 34)
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply { marginStart = Ui.dp(context, 8) }
            setOnClickListener {
                Dialogs.confirm(activity, "重置令牌", "重置后已配置的 DSH 插件与 MCP 客户端会立即失效，需要重新填新令牌。") {
                    Prefs.rotateApiToken()
                    refresh()
                    Snackbar.make(activity.window.decorView, "已重置", Snackbar.LENGTH_SHORT).show()
                }
            }
        })
        tokenActions.addView(Ui.outlinedButton(context, context.getString(R.string.settings_license)).apply {
            textSize = 12f
            minHeight = Ui.dp(context, 34)
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply { marginStart = Ui.dp(context, 8) }
            setOnClickListener { activity.startActivity(Intent(activity, LicenseActivity::class.java)) }
        })
        apiBody.addView(tokenActions)
        content.addView(apiCard)

        // ------------------------------------------------------------------ AI
        content.addView(Ui.sectionTitle(context, context.getString(R.string.settings_ai)))
        val aiCard = Ui.card(context)
        val aiBody = Ui.cardBody(aiCard)
        aiBody.setPadding(0, Ui.dp(context, 4), 0, Ui.dp(context, 4))
        val aiRow = Ui.row(
            context, R.drawable.ic_ai, context.getString(R.string.settings_ai),
            context.getString(R.string.settings_ai_desc)
        ) { showAiDialog() }
        aiValue = (aiRow.getChildAt(1) as LinearLayout).getChildAt(1) as TextView
        aiBody.addView(aiRow)
        aiBody.addView(Ui.divider(context))
        val agentRow = Ui.row(
            context, R.drawable.ic_terminal, context.getString(R.string.ai_agent_mode), " "
        ) { showAgentModeDialog() }
        agentModeValue = (agentRow.getChildAt(1) as LinearLayout).getChildAt(1) as TextView
        aiBody.addView(agentRow)
        content.addView(aiCard)

        // ----------------------------------------------------------------- 关于
        content.addView(Ui.sectionTitle(context, context.getString(R.string.settings_about)))
        val aboutCard = Ui.card(context)
        val aboutBody = Ui.cardBody(aboutCard)
        aboutBody.setPadding(0, Ui.dp(context, 4), 0, Ui.dp(context, 4))
        val versionRow = Ui.row(
            context, R.drawable.ic_info, context.getString(R.string.settings_about), " "
        ) { showAbout() }
        versionValue = (versionRow.getChildAt(1) as LinearLayout).getChildAt(1) as TextView
        aboutBody.addView(versionRow)
        aboutBody.addView(Ui.divider(context))
        aboutBody.addView(Ui.row(
            context, R.drawable.ic_code, context.getString(R.string.opensource_title),
            OpenSource.LICENSE_SHORT + " · " + OpenSource.REPO_DISPLAY
        ) { activity.startActivity(Intent(activity, LicenseActivity::class.java)) })
        content.addView(aboutCard)

        content.addView(Ui.body(context, context.getString(R.string.tips_body)).apply {
            textSize = 12f
            setPadding(Ui.dp(context, 4), Ui.dp(context, 14), Ui.dp(context, 4), Ui.dp(context, 24))
        })

        return Ui.scrollable(context, content)
    }

    override fun refresh() {
        rootValue.text = if (ServerManager.usingFallbackRoot) {
            activity.getString(R.string.fallback_root)
        } else {
            Prefs.rootPath
        }
        portValue.text = Prefs.port.toString()
        passwordValue.setText(if (Prefs.password.isNotBlank()) R.string.password_set else R.string.password_none)
        tokenValue.text = mask(Prefs.apiToken)
        mcpValue.text = ServerManager.mcpUrl()
        val config = AiConfig.load()
        aiValue.text = config.provider + " · " + config.model + if (config.configured) "" else "（未配置 Key）"
        versionValue.text = activity.getString(R.string.settings_version, ServerManager.VERSION)
        accentValue.text = Accents.label(activity)
        languageValue.text = currentLanguageLabel()
        agentModeValue.setText(
            if (Prefs.agentMode == "dsh") R.string.ai_mode_dsh else R.string.ai_mode_builtin
        )
        themeModeValue.setText(
            when (Prefs.themeMode) {
                "light" -> R.string.theme_mode_light
                "dark" -> R.string.theme_mode_dark
                else -> R.string.theme_mode_system
            }
        )
    }

    /** 主题色：一排色点，点一下立即生效。 */
    private fun showAccentDialog() {
        val context = activity
        val row = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER
            setPadding(Ui.dp(context, 12), Ui.dp(context, 16), Ui.dp(context, 12), Ui.dp(context, 8))
        }
        Accents.items.forEach { item ->
            val size = Ui.dp(context, 40)
            val dot = View(context).apply {
                layoutParams = LinearLayout.LayoutParams(size, size).apply {
                    marginStart = Ui.dp(context, 4)
                    marginEnd = Ui.dp(context, 4)
                }
                background = android.graphics.drawable.GradientDrawable().apply {
                    shape = android.graphics.drawable.GradientDrawable.OVAL
                    setColor(ContextCompat.getColor(context, item.colorRes))
                    if (item.id == Prefs.accent) {
                        setStroke(
                            Ui.dp(context, 3),
                            MaterialColors.getColor(
                                context,
                                com.google.android.material.R.attr.colorOnSurface,
                                0xFF1B1B1B.toInt()
                            )
                        )
                    }
                }
                isClickable = true
                contentDescription = context.getString(item.labelRes)
                setOnClickListener {
                    Prefs.accent = item.id
                    activity.recreate()
                }
            }
            row.addView(dot)
        }
        MaterialAlertDialogBuilder(context)
            .setTitle(context.getString(R.string.settings_theme_color))
            .setView(row)
            .setNegativeButton(context.getString(R.string.action_close), null)
            .show()
    }

    /** 应用内语言切换（AppCompat 的 per-app locale，重启进程后依然生效）。 */
    private fun showLanguageDialog() {
        val labels = listOf(
            activity.getString(R.string.language_system),
            "简体中文", "繁體中文（台灣）", "粵語（香港）", "English", "Русский", "日本語", "Esperanto"
        )
        val tags = listOf("", "zh-CN", "zh-TW", "zh-HK", "en", "ru", "ja", "eo")
        Dialogs.choose(activity, activity.getString(R.string.settings_language), labels) { index ->
            val locales = if (tags[index].isEmpty()) {
                androidx.core.os.LocaleListCompat.getEmptyLocaleList()
            } else {
                androidx.core.os.LocaleListCompat.forLanguageTags(tags[index])
            }
            androidx.appcompat.app.AppCompatDelegate.setApplicationLocales(locales)
            activity.recreate()
        }
    }

    private fun currentLanguageLabel(): String {
        val locales = androidx.appcompat.app.AppCompatDelegate.getApplicationLocales()
        if (locales.isEmpty) return activity.getString(R.string.language_system)
        return when (locales.toLanguageTags()) {
            "zh-CN" -> "简体中文"
            "zh-TW" -> "繁體中文（台灣）"
            "zh-HK" -> "粵語（香港）"
            "en" -> "English"
            "ru" -> "Русский"
            "ja" -> "日本語"
            "eo" -> "Esperanto"
            else -> locales.toLanguageTags()
        }
    }

    /** 内置 Agent / DeepSeek Harness 二选一；选 DSH 时补网关地址。 */
    private fun showAgentModeDialog() {
        val options = listOf(
            activity.getString(R.string.ai_mode_builtin),
            activity.getString(R.string.ai_mode_dsh)
        )
        Dialogs.choose(activity, activity.getString(R.string.ai_agent_mode), options) { index ->
            if (index == 0) {
                Prefs.agentMode = "builtin"
            } else {
                Prefs.agentMode = "dsh"
                Dialogs.input(
                    activity,
                    "DSH 端口",
                    DshManager.DEFAULT_PORT.toString(),
                    Prefs.dshPort.toString(),
                    numeric = true
                ) { port ->
                    port.trim().toIntOrNull()?.let { Prefs.dshPort = it }
                }
            }
            (activity as? MainActivity)?.reloadAiTab()
            refresh()
        }
    }

    private fun showThemeModeDialog() {
        val options = listOf(
            activity.getString(R.string.theme_mode_system),
            activity.getString(R.string.theme_mode_light),
            activity.getString(R.string.theme_mode_dark)
        )
        Dialogs.choose(activity, activity.getString(R.string.settings_theme_mode), options) { index ->
            Prefs.themeMode = when (index) {
                1 -> "light"
                2 -> "dark"
                else -> "system"
            }
            Prefs.applyNightMode()
            refresh()
        }
    }

    private fun mask(token: String): String =
        if (token.length <= 8) token else token.take(6) + "…" + token.takeLast(4)

    private fun editRoot() {
        val options = listOf(
            activity.getString(R.string.root_internal) + "（/storage/emulated/0）",
            activity.getString(R.string.root_app),
            activity.getString(R.string.root_custom)
        )
        Dialogs.choose(activity, activity.getString(R.string.dialog_root_title), options) { index ->
            when (index) {
                0 -> applyRoot(Environment.getExternalStorageDirectory().absolutePath)
                1 -> applyRoot((activity.getExternalFilesDir(null) ?: activity.filesDir).absolutePath)
                else -> Dialogs.input(
                    activity,
                    activity.getString(R.string.root_custom),
                    activity.getString(R.string.root_custom_hint),
                    Prefs.rootPath
                ) { path -> applyRoot(path.trim()) }
            }
        }
    }

    private fun applyRoot(path: String) {
        val dir = File(path)
        if (!dir.isDirectory || !dir.canRead()) {
            Snackbar.make(activity.window.decorView, R.string.root_invalid, Snackbar.LENGTH_LONG).show()
            return
        }
        Prefs.rootPath = path
        if (ServerManager.isRunning()) {
            ServerManager.restart(activity)
            ServerService.start(activity)
        }
        refresh()
    }

    private fun editPort() {
        Dialogs.input(
            activity,
            activity.getString(R.string.dialog_port_title),
            activity.getString(R.string.dialog_port_hint),
            Prefs.port.toString(),
            numeric = true
        ) { value ->
            val port = value.trim().toIntOrNull()
            if (port == null || port !in 1024..65535) {
                Snackbar.make(activity.window.decorView, R.string.port_invalid, Snackbar.LENGTH_LONG).show()
                return@input
            }
            Prefs.port = port
            if (ServerManager.isRunning()) {
                ServerManager.restart(activity)
                ServerService.start(activity)
            }
            refresh()
        }
    }

    private fun editPassword() {
        Dialogs.input(
            activity,
            activity.getString(R.string.dialog_password_title),
            activity.getString(R.string.dialog_password_hint),
            Prefs.password,
            description = activity.getString(R.string.dialog_password_desc)
        ) { value ->
            Prefs.password = value.trim()
            if (ServerManager.isRunning()) {
                ServerManager.restart(activity)
                ServerService.start(activity)
            }
            refresh()
        }
    }

    private fun showAiDialog() {
        val context = activity
        val config = AiConfig.load()
        val layout = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(Ui.dp(context, 20), Ui.dp(context, 8), Ui.dp(context, 20), 0)
        }
        val providerSpinner = Spinner(context).apply {
            adapter = ArrayAdapter(context, android.R.layout.simple_spinner_dropdown_item, AiPresets.providers.map { it.label })
            val index = AiPresets.providers.indexOfFirst { it.id == config.provider }
            setSelection(if (index >= 0) index else 0)
        }
        layout.addView(providerSpinner)
        val baseUrl = EditText(context).apply {
            hint = context.getString(R.string.ai_base_url)
            setText(config.baseUrl)
            textSize = 13f
            setSingleLine(true)
        }
        layout.addView(baseUrl)
        val model = EditText(context).apply {
            hint = context.getString(R.string.ai_model)
            setText(config.model)
            textSize = 13f
            setSingleLine(true)
        }
        layout.addView(model)
        val key = EditText(context).apply {
            hint = context.getString(R.string.ai_api_key) + "（留空不修改）"
            textSize = 13f
            setSingleLine(true)
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD
        }
        layout.addView(key)
        providerSpinner.onItemSelectedListener = object : android.widget.AdapterView.OnItemSelectedListener {
            override fun onItemSelected(parent: android.widget.AdapterView<*>?, view: View?, position: Int, id: Long) {
                val preset = AiPresets.providers[position]
                if (preset.baseUrl.isNotBlank()) baseUrl.setText(preset.baseUrl)
                if (preset.model.isNotBlank()) model.setText(preset.model)
            }

            override fun onNothingSelected(parent: android.widget.AdapterView<*>?) = Unit
        }
        com.google.android.material.dialog.MaterialAlertDialogBuilder(context)
            .setTitle(context.getString(R.string.ai_configure))
            .setView(Ui.scrollable(context, layout))
            .setPositiveButton(context.getString(R.string.action_save)) { _, _ ->
                AiConfig.save(
                    mapOf(
                        "provider" to AiPresets.providers[providerSpinner.selectedItemPosition].id,
                        "baseUrl" to baseUrl.text.toString().trim(),
                        "model" to model.text.toString().trim(),
                        "apiKey" to key.text.toString().trim()
                    )
                )
                refresh()
            }
            .setNegativeButton(context.getString(R.string.action_cancel), null)
            .show()
    }

    private fun showAbout() {
        Dialogs.info(
            activity,
            activity.getString(R.string.about_title),
            activity.getString(R.string.about_body, ServerManager.VERSION)
        )
    }

    private fun copyToClipboard(text: String, message: String) {
        val clipboard = activity.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
        clipboard.setPrimaryClip(ClipData.newPlainText("LanDrop", text))
        Snackbar.make(activity.window.decorView, message, Snackbar.LENGTH_SHORT).show()
    }
}
