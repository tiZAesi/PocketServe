package com.tizaesi.landropserver

import android.content.Context
import android.content.SharedPreferences
import android.os.Environment
import com.tizaesi.landropserver.server.AiPresets
import org.json.JSONArray
import org.json.JSONObject
import java.util.UUID

/**
 * 全局配置。所有字段都落在私有 SharedPreferences 中，不写外部存储，卸载即清除。
 */
object Prefs {

    private const val FILE = "landrop_prefs"
    private lateinit var prefs: SharedPreferences

    fun init(context: Context) {
        if (!::prefs.isInitialized) {
            prefs = context.applicationContext.getSharedPreferences(FILE, Context.MODE_PRIVATE)
        }
    }

    /** 把 themeMode 应用到 AppCompat。 */
    fun applyNightMode() {
        val mode = when (themeMode) {
            "light" -> androidx.appcompat.app.AppCompatDelegate.MODE_NIGHT_NO
            "dark" -> androidx.appcompat.app.AppCompatDelegate.MODE_NIGHT_YES
            else -> androidx.appcompat.app.AppCompatDelegate.MODE_NIGHT_FOLLOW_SYSTEM
        }
        androidx.appcompat.app.AppCompatDelegate.setDefaultNightMode(mode)
    }

    // ---------------------------------------------------------------- 服务器

    var port: Int
        get() = prefs.getInt("port", 8080)
        set(value) = prefs.edit().putInt("port", value.coerceIn(1024, 65535)).apply()

    var rootPath: String
        get() = prefs.getString("root_path", null)
            ?: Environment.getExternalStorageDirectory().absolutePath
        set(value) = prefs.edit().putString("root_path", value).apply()

    var password: String
        get() = prefs.getString("password", "").orEmpty()
        set(value) = prefs.edit().putString("password", value).apply()

    var readOnly: Boolean
        get() = prefs.getBoolean("read_only", false)
        set(value) = prefs.edit().putBoolean("read_only", value).apply()

    /** 局域网内是否自动启动服务（开机/回到应用时）。 */
    var autoStart: Boolean
        get() = prefs.getBoolean("auto_start", true)
        set(value) = prefs.edit().putBoolean("auto_start", value).apply()

    /** 允许其它设备通过 API 令牌调用 MCP / 工具接口。 */
    var allowRemoteApi: Boolean
        get() = prefs.getBoolean("allow_remote_api", true)
        set(value) = prefs.edit().putBoolean("allow_remote_api", value).apply()

    /** 外观：system / light / dark。 */
    var themeMode: String
        get() = prefs.getString("theme_mode", "system") ?: "system"
        set(value) = prefs.edit().putString("theme_mode", value).apply()

    /** 主题色 id，见 Accents.items；auto = 跟随系统取色。 */
    var accent: String
        get() = prefs.getString("accent", "mono") ?: "mono"
        set(value) = prefs.edit().putString("accent", value).apply()

    /** true 表示用户已经看过一次引导。 */
    var seenIntro: Boolean
        get() = prefs.getBoolean("seen_intro", false)
        set(value) = prefs.edit().putBoolean("seen_intro", value).apply()

    val isConfigured: Boolean
        get() = prefs.contains("port")

    // ------------------------------------------------------------- API 令牌

    /** 首次读取时生成，之后保持不变；用于 DSH 插件 / MCP / 脚本。 */
    val apiToken: String
        get() {
            val existing = prefs.getString("api_token", null)
            if (!existing.isNullOrBlank()) return existing
            val created = UUID.randomUUID().toString().replace("-", "")
            prefs.edit().putString("api_token", created).apply()
            return created
        }

    fun rotateApiToken(): String {
        val created = UUID.randomUUID().toString().replace("-", "")
        prefs.edit().putString("api_token", created).apply()
        return created
    }

    // -------------------------------------------------------------- AI 配置

    var aiProvider: String
        get() = prefs.getString("ai_provider", "deepseek") ?: "deepseek"
        set(value) = prefs.edit().putString("ai_provider", value).apply()

    var aiBaseUrl: String
        get() = prefs.getString("ai_base_url", AiPresets.DEFAULT.baseUrl) ?: AiPresets.DEFAULT.baseUrl
        set(value) = prefs.edit().putString("ai_base_url", value).apply()

    var aiModel: String
        get() = prefs.getString("ai_model", AiPresets.DEFAULT.model) ?: AiPresets.DEFAULT.model
        set(value) = prefs.edit().putString("ai_model", value).apply()

    var aiApiKey: String
        get() = prefs.getString("ai_api_key", "").orEmpty()
        set(value) = prefs.edit().putString("ai_api_key", value).apply()

    var aiTemperature: Float
        get() = prefs.getFloat("ai_temp", 0.3f)
        set(value) = prefs.edit().putFloat("ai_temp", value.coerceIn(0f, 2f)).apply()

    var aiMaxTokens: Int
        get() = prefs.getInt("ai_max_tokens", 2048)
        set(value) = prefs.edit().putInt("ai_max_tokens", value.coerceIn(256, 16384)).apply()

    var aiTools: Boolean
        get() = prefs.getBoolean("ai_tools", true)
        set(value) = prefs.edit().putBoolean("ai_tools", value).apply()

    var aiSystemPrompt: String
        get() = prefs.getString("ai_system_prompt", AiPresets.DEFAULT_SYSTEM_PROMPT)
            ?: AiPresets.DEFAULT_SYSTEM_PROMPT
        set(value) = prefs.edit().putString("ai_system_prompt", value).apply()

    /** 终端字号（sp）。 */
    var terminalFontSize: Float
        get() = prefs.getFloat("term_font", 12.5f)
        set(value) = prefs.edit().putFloat("term_font", value.coerceIn(9f, 20f)).apply()

    /** 终端历史（JSON 字符串数组），最多保留 200 条。 */
    fun terminalHistory(): List<String> {
        val raw = prefs.getString("term_history", null) ?: return emptyList()
        return try {
            val arr = JSONArray(raw)
            (0 until arr.length()).map { arr.optString(it) }.filter { it.isNotBlank() }
        } catch (_: Exception) {
            emptyList()
        }
    }

    fun saveTerminalHistory(items: List<String>) {
        val arr = JSONArray()
        items.takeLast(200).forEach { arr.put(it) }
        prefs.edit().putString("term_history", arr.toString()).apply()
    }

    // ------------------------------------------------------------- Agent 模式

    /** builtin = 应用内置 Agent；dsh = 交给 DeepSeek Harness 网关。 */
    var agentMode: String
        get() = prefs.getString("agent_mode", "builtin") ?: "builtin"
        set(value) = prefs.edit().putString("agent_mode", value).apply()

    var dshUrl: String
        get() = prefs.getString("dsh_url", "http://127.0.0.1:3091/v1") ?: "http://127.0.0.1:3091/v1"
        set(value) = prefs.edit().putString("dsh_url", value).apply()

    var dshToken: String
        get() = prefs.getString("dsh_token", "").orEmpty()
        set(value) = prefs.edit().putString("dsh_token", value).apply()

    /** DSH 网页版监听的端口（dsh web --port）。 */
    var dshPort: Int
        get() = prefs.getInt("dsh_port", DshManager.DEFAULT_PORT)
        set(value) = prefs.edit().putInt("dsh_port", value.coerceIn(1024, 65535)).apply()

    var dshModel: String
        get() = prefs.getString("dsh_model", "dsh") ?: "dsh"
        set(value) = prefs.edit().putString("dsh_model", value).apply()

    /** 工具执行前是否弹确认（默认开启）。 */
    var confirmTools: Boolean
        get() = prefs.getBoolean("confirm_tools", true)
        set(value) = prefs.edit().putBoolean("confirm_tools", value).apply()

    // ---------------------------------------------------------------- 用量

    fun addUsage(prompt: Int, completion: Int) {
        if (prompt <= 0 && completion <= 0) return
        prefs.edit()
            .putLong("usage_prompt", prefs.getLong("usage_prompt", 0L) + prompt)
            .putLong("usage_completion", prefs.getLong("usage_completion", 0L) + completion)
            .putInt("usage_calls", prefs.getInt("usage_calls", 0) + 1)
            .apply()
    }

    fun usagePrompt(): Long = prefs.getLong("usage_prompt", 0L)
    fun usageCompletion(): Long = prefs.getLong("usage_completion", 0L)
    fun usageCalls(): Int = prefs.getInt("usage_calls", 0)

    fun resetUsage() {
        prefs.edit()
            .putLong("usage_prompt", 0L)
            .putLong("usage_completion", 0L)
            .putInt("usage_calls", 0)
            .apply()
    }

    /** 是否显示模型思考过程。 */
    var showReasoning: Boolean
        get() = prefs.getBoolean("show_reasoning", true)
        set(value) = prefs.edit().putBoolean("show_reasoning", value).apply()

    // ----------------------------------------------------------- 解释器路径

    /** 用户手工登记的解释器路径：id -> 绝对路径。 */
    fun interpreter(id: String): String? =
        prefs.getString("interp_$id", null)?.takeIf { it.isNotBlank() }

    fun setInterpreter(id: String, path: String?) {
        prefs.edit().apply {
            if (path.isNullOrBlank()) remove("interp_$id") else putString("interp_$id", path)
        }.apply()
    }

    // --------------------------------------------------------- 自定义提示词

    /** 自定义提示词预设，JSON 数组：[{id,title,body}]。 */
    fun customPrompts(): List<Triple<String, String, String>> {
        val raw = prefs.getString("ai_prompts", null) ?: return emptyList()
        return try {
            val arr = JSONArray(raw)
            (0 until arr.length()).map { i ->
                val o = arr.getJSONObject(i)
                Triple(o.optString("id"), o.optString("title"), o.optString("body"))
            }
        } catch (_: Exception) {
            emptyList()
        }
    }

    fun addPrompt(title: String, body: String) {
        val list = customPrompts().toMutableList()
        val item = Triple(UUID.randomUUID().toString().take(8), title.ifBlank { "未命名提示词" }, body)
        list.add(0, item)
        val arr = JSONArray()
        list.take(40).forEach {
            arr.put(JSONObject().put("id", it.first).put("title", it.second).put("body", it.third))
        }
        prefs.edit().putString("ai_prompts", arr.toString()).apply()
    }

    fun removePrompt(id: String) {
        val arr = JSONArray()
        customPrompts().filter { it.first != id }.forEach {
            arr.put(JSONObject().put("id", it.first).put("title", it.second).put("body", it.third))
        }
        prefs.edit().putString("ai_prompts", arr.toString()).apply()
    }
}
