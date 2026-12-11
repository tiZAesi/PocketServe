package com.tizaesi.landropserver.server

import com.tizaesi.landropserver.Prefs
import org.json.JSONArray
import org.json.JSONObject
import java.io.BufferedReader
import java.net.HttpURLConnection
import java.net.URL
import java.nio.charset.StandardCharsets

/** AI 服务商预设。全部走 OpenAI 兼容协议，换 URL 即可。 */
object AiPresets {

    class Provider(
        val id: String,
        val label: String,
        val baseUrl: String,
        val model: String,
        val keyUrl: String,
        val hint: String
    ) {
        fun toMap(): Map<String, Any?> = linkedMapOf(
            "id" to id, "label" to label, "baseUrl" to baseUrl,
            "model" to model, "keyUrl" to keyUrl, "hint" to hint
        )
    }

    val providers = listOf(
        Provider(
            "deepseek", "DeepSeek", "https://api.deepseek.com/v1", "deepseek-chat",
            "https://platform.deepseek.com/api_keys",
            "默认服务商，中文与代码能力好，价格低"
        ),
        Provider(
            "deepseek-reasoner", "DeepSeek 思考模型", "https://api.deepseek.com/v1", "deepseek-reasoner",
            "https://platform.deepseek.com/api_keys", "先思考再回答，适合复杂任务"
        ),
        Provider(
            "dsh", "DSH / 本地网关", "http://127.0.0.1:3091/v1", "dsh",
            "https://github.com/deepseek-ai",
            "指向本机或局域网内的 DSH 兼容网关（需自行启动）"
        ),
        Provider(
            "openai", "OpenAI", "https://api.openai.com/v1", "gpt-4o-mini",
            "https://platform.openai.com/api-keys", "需要海外网络"
        ),
        Provider(
            "moonshot", "Moonshot", "https://api.moonshot.cn/v1", "moonshot-v1-8k",
            "https://platform.moonshot.cn/console/api-keys", "国内可直连"
        ),
        Provider(
            "zhipu", "智谱 GLM", "https://open.bigmodel.cn/api/paas/v4", "glm-4-flash",
            "https://open.bigmodel.cn/usercenter/apikeys", "glm-4-flash 免费额度较多"
        ),
        Provider(
            "siliconflow", "SiliconFlow", "https://api.siliconflow.cn/v1", "Qwen/Qwen2.5-7B-Instruct",
            "https://cloud.siliconflow.cn/account/ak", "聚合多种开源模型"
        ),
        Provider(
            "ollama", "Ollama（本机）", "http://127.0.0.1:11434/v1", "qwen2.5:7b",
            "https://ollama.com", "模型跑在电脑上，手机通过局域网访问"
        ),
        Provider(
            "openrouter", "OpenRouter", "https://openrouter.ai/api/v1", "deepseek/deepseek-chat",
            "https://openrouter.ai/keys", "一个 Key 调多家模型"
        ),
        Provider(
            "groq", "Groq", "https://api.groq.com/openai/v1", "llama-3.3-70b-versatile",
            "https://console.groq.com/keys", "速度极快，适合短任务"
        ),
        Provider(
            "gemini", "Gemini（兼容层）", "https://generativelanguage.googleapis.com/v1beta/openai", "gemini-2.0-flash",
            "https://aistudio.google.com/app/apikey", "走 Google 的 OpenAI 兼容端点"
        ),
        Provider(
            "qwen", "通义千问", "https://dashscope.aliyuncs.com/compatible-mode/v1", "qwen-plus",
            "https://dashscope.console.aliyun.com/apiKey", "阿里云百炼兼容模式"
        ),
        Provider(
            "together", "Together", "https://api.together.xyz/v1", "meta-llama/Llama-3.3-70B-Instruct-Turbo",
            "https://api.together.ai/settings/api-keys", "开源模型托管"
        ),
        Provider(
            "lmstudio", "LM Studio（本机）", "http://127.0.0.1:1234/v1", "local-model",
            "https://lmstudio.ai", "电脑上跑的本地模型"
        ),
        Provider(
            "custom", "自定义", "", "",
            "", "任意 OpenAI 兼容服务，填 baseUrl 与模型名"
        )
    )

    val DEFAULT: Provider = providers.first()

    const val DEFAULT_SYSTEM_PROMPT = """你是 LanDrop Server 的内置助手，运行在一台 Android 手机上。这台手机此刻就是一个局域网服务器：它对外提供文件站、命令行、代码运行环境和 HTTP 接口调试能力。

## 你能做什么
- 文件：浏览、读取、写入、搜索、移动、删除手机共享目录里的文件
- 终端：在手机上执行 shell 命令（Android toybox，权限等同本应用）
- 运行代码：shell、内置 JavaScript（Rhino）、Python、Node.js（后两者需手机已安装对应解释器）
- 调用接口：对任意 http/https 地址发起请求，用于调试手机上的服务或局域网内的设备
- 项目：创建静态站点 / Node / Python / 内置 JS API 项目，并启动或预览

## 工具使用规则
1. 先用最小代价确认现状，再动手：查目录用 fs_list，找文件用 fs_search，读内容用 fs_read；不要凭猜测拼路径。
2. 需要执行命令时才用 run_terminal；能用文件工具完成的读写不要绕到 shell。
3. 修改文件前先读一遍现有内容；覆盖前说明你要改什么。删除、批量移动、杀进程这类不可逆操作，先说明影响再执行。
4. 命令可能超时或没有输出，遇到失败先读 stderr 原文，再换思路，不要重复同一条失败命令。
5. 运行 Python / Node 前先确认解释器存在（env_runtimes）；不存在就明确告诉用户怎么装，不要假装成功。
6. 涉及端口时提醒用户：手机上的服务默认只能局域网访问，不要在公网暴露。

## 回答风格
- 用简体中文，直接给结论和下一步，不写客套话和总结段落。
- 代码块标注语言；命令给可直接复制的一行。
- 不确定的地方直说「不确定」，不要编造文件内容、接口返回或执行结果。
- 涉及删除、覆盖、外发数据时，先给出风险与回滚方式。"""

    /** 提示词预设：内置 + 用户自定义。 */
    fun promptPresets(): List<Map<String, Any?>> {
        val builtin = listOf(
            Triple("default", "通用助手", DEFAULT_SYSTEM_PROMPT),
            Triple(
                "code", "代码调试",
                "你是资深后端工程师，正在一台 Android 手机上帮用户调试代码。\n" +
                    "优先用 run_code 复现问题，用 run_terminal 看日志，用 fs_read 读源码。\n" +
                    "回答顺序：定位原因 → 最小修改 → 验证方式。给出可直接粘贴的代码，不要省略关键行。\n" +
                    "不确定运行环境时先调 env_runtimes，不要假设存在 node 或 python。"
            ),
            Triple(
                "files", "文件整理",
                "你负责整理手机共享目录。先 fs_list 看清结构，再给出整理方案（分类规则、目标目录、重名处理），\n" +
                    "得到确认后再执行移动或重命名。批量操作前统计数量与总大小，删除前明确列出将被删除的路径。\n" +
                    "不要碰 .landrop 目录、系统目录和任何以 . 开头的隐藏目录。"
            ),
            Triple(
                "api", "接口测试",
                "你是接口调试助手。用户给出目标地址后，用 http_request 发起请求，报告状态码、耗时、关键响应字段，\n" +
                    "并指出可能的错误（鉴权、CORS、超时、编码）。需要多步验证时逐步执行，不要一次发一堆请求。\n" +
                    "涉及写操作（POST/PUT/DELETE）时先说明会改动什么。"
            ),
            Triple(
                "ops", "服务器巡检",
                "你是这台手机的运维助手。巡检顺序：server_status 看服务状态 → term_exec 看端口占用与进程 → \n" +
                    "fs_list 看共享目录容量 → 报告异常项与建议。输出用短列表，每条一行，带具体数值。"
            )
        )
        val list = ArrayList<Map<String, Any?>>()
        builtin.forEach { (id, title, body) ->
            list.add(linkedMapOf("id" to id, "title" to title, "body" to body, "custom" to false))
        }
        Prefs.customPrompts().forEach { (id, title, body) ->
            list.add(linkedMapOf("id" to id, "title" to title, "body" to body, "custom" to true))
        }
        return list
    }
}

/** AI 配置快照。 */
class AiConfig(
    val provider: String,
    val baseUrl: String,
    val model: String,
    val apiKey: String,
    val temperature: Float,
    val maxTokens: Int,
    val toolsEnabled: Boolean,
    val systemPrompt: String,
    val agentMode: String = "builtin",
    val dshUrl: String = "",
    val dshToken: String = "",
    val dshModel: String = "dsh",
    val confirmTools: Boolean = true
) {
    val isDsh: Boolean get() = agentMode == "dsh"

    /** DSH 模式只需要网关地址；内置模式需要 Key。 */
    val configured: Boolean
        get() = if (isDsh) dshUrl.isNotBlank() else apiKey.isNotBlank() && baseUrl.isNotBlank() && model.isNotBlank()

    val effectiveBaseUrl: String get() = if (isDsh) dshUrl else baseUrl
    val effectiveModel: String get() = if (isDsh) dshModel.ifBlank { "dsh" } else model
    val effectiveKey: String get() = if (isDsh) dshToken else apiKey

    fun toMap(): Map<String, Any?> = linkedMapOf(
        "provider" to provider,
        "baseUrl" to baseUrl,
        "model" to model,
        "temperature" to temperature,
        "maxTokens" to maxTokens,
        "toolsEnabled" to toolsEnabled,
        "systemPrompt" to systemPrompt,
        "hasKey" to (if (isDsh) dshToken.isNotBlank() else apiKey.isNotBlank()),
        "agentMode" to agentMode,
        "dshUrl" to dshUrl,
        "dshHasToken" to dshToken.isNotBlank(),
        "dshModel" to dshModel,
        "confirmTools" to confirmTools,
        "configured" to configured,
        "providers" to AiPresets.providers.map { it.toMap() }
    )

    companion object {
        fun load(): AiConfig = AiConfig(
            provider = Prefs.aiProvider,
            baseUrl = Prefs.aiBaseUrl,
            model = Prefs.aiModel,
            apiKey = Prefs.aiApiKey,
            temperature = Prefs.aiTemperature,
            maxTokens = Prefs.aiMaxTokens,
            toolsEnabled = Prefs.aiTools,
            systemPrompt = Prefs.aiSystemPrompt,
            agentMode = Prefs.agentMode,
            dshUrl = Prefs.dshUrl,
            dshToken = Prefs.dshToken,
            dshModel = Prefs.dshModel,
            confirmTools = Prefs.confirmTools
        )

        fun save(data: Map<*, *>) {
            data["provider"]?.toString()?.takeIf { it.isNotBlank() }?.let { Prefs.aiProvider = it }
            data["baseUrl"]?.toString()?.takeIf { it.isNotBlank() }?.let { Prefs.aiBaseUrl = it }
            data["model"]?.toString()?.takeIf { it.isNotBlank() }?.let { Prefs.aiModel = it }
            if (data["clearKey"] == true || data["clearKey"]?.toString() == "true") {
                Prefs.aiApiKey = ""
            } else {
                data["apiKey"]?.toString()?.takeIf { it.isNotBlank() }?.let { Prefs.aiApiKey = it }
            }
            (data["temperature"] as? Number)?.let { Prefs.aiTemperature = it.toFloat() }
            (data["maxTokens"] as? Number)?.let { Prefs.aiMaxTokens = it.toInt() }
            (data["toolsEnabled"] as? Boolean)?.let { Prefs.aiTools = it }
            data["systemPrompt"]?.toString()?.let { if (it.isNotBlank()) Prefs.aiSystemPrompt = it }
            data["agentMode"]?.toString()?.takeIf { it == "builtin" || it == "dsh" }?.let { Prefs.agentMode = it }
            data["dshUrl"]?.toString()?.takeIf { it.isNotBlank() }?.let { Prefs.dshUrl = it }
            data["dshModel"]?.toString()?.takeIf { it.isNotBlank() }?.let { Prefs.dshModel = it }
            if (data["clearDshToken"] == true || data["clearDshToken"]?.toString() == "true") {
                Prefs.dshToken = ""
            } else {
                data["dshToken"]?.toString()?.takeIf { it.isNotBlank() }?.let { Prefs.dshToken = it }
            }
            (data["confirmTools"] as? Boolean)?.let { Prefs.confirmTools = it }
        }
    }
}

/**
 * OpenAI 兼容的流式客户端 + 服务端 Agent 循环。
 * 事件通过 [onEvent] 回调推给上层（最终写入 SSE 响应）。
 */
object AiClient {

    @Volatile
    private var cancelled = false

    @Volatile
    private var activeConnection: HttpURLConnection? = null

    fun cancel() {
        cancelled = true
        try {
            activeConnection?.disconnect()
        } catch (_: Exception) {
        }
    }

    private class ToolCallDelta(
        var id: String = "",
        var name: String = "",
        val arguments: StringBuilder = StringBuilder()
    )

    /**
     * 与模型对话，自动执行工具，最多 [maxRounds] 轮。
     * [onEvent] 收到的事件类型见 docs/API.md 第 7 节。
     */
    fun chat(
        history: List<Map<String, Any?>>,
        systemPrompt: String?,
        toolsEnabled: Boolean,
        maxRounds: Int = 6,
        onEvent: (Map<String, Any?>) -> Unit
    ) {
        cancelled = false
        val config = AiConfig.load()
        if (!config.configured) {
            onEvent(
                mapOf(
                    "type" to "error",
                    "message" to if (config.isDsh) {
                        "尚未填写 DSH 网关地址，请在「AI → 模型设置」里配置"
                    } else {
                        "尚未配置 API Key，请在「AI → 模型设置」里填写"
                    }
                )
            )
            return
        }
        val messages = JSONArray()
        val system = (systemPrompt?.takeIf { it.isNotBlank() } ?: config.systemPrompt)
        if (system.isNotBlank()) {
            messages.put(JSONObject().put("role", "system").put("content", system))
        }
        history.forEach { raw ->
            val role = raw["role"]?.toString() ?: "user"
            val content = raw["content"]?.toString() ?: ""
            if (content.isNotEmpty()) {
                messages.put(JSONObject().put("role", role).put("content", content))
            }
        }
        val toolsJson = if (!config.isDsh && toolsEnabled && config.toolsEnabled) {
            JSONArray().also { arr -> AgentTools.schemas().forEach { arr.put(JSONObject(it as Map<*, *>)) } }
        } else null

        var round = 0
        var stepCounter = 0
        while (round < maxRounds) {
            if (cancelled) {
                onEvent(mapOf("type" to "error", "message" to "已取消"))
                return
            }
            round++
            val pending = ArrayList<ToolCallDelta>()
            var assistantText = StringBuilder()
            val finish = callStream(config, messages, toolsJson, onEvent) { delta, name, args, text ->
                when (delta) {
                    "content" -> {
                        assistantText.append(text)
                        onEvent(mapOf("type" to "delta", "content" to text))
                    }
                    "reasoning" -> onEvent(mapOf("type" to "reasoning", "content" to text))
                    "tool" -> {
                        val item = pending.getOrNull(args) ?: ToolCallDelta().also { pending.add(it) }
                        if (name != null) item.name = name
                        if (text.isNotEmpty()) item.arguments.append(text)
                    }
                    "tool_id" -> {
                        val item = pending.getOrNull(args) ?: ToolCallDelta().also { pending.add(it) }
                        item.id = text
                    }
                }
            }
            if (cancelled) {
                onEvent(mapOf("type" to "error", "message" to "已取消"))
                return
            }
            if (pending.isEmpty()) {
                if (assistantText.isEmpty()) {
                    onEvent(mapOf("type" to "delta", "content" to ""))
                }
                onEvent(mapOf("type" to "done"))
                return
            }
            // 记录助手这一轮的工具调用
            val callsJson = JSONArray()
            pending.forEachIndexed { index, call ->
                callsJson.put(
                    JSONObject()
                        .put("id", call.id.ifBlank { "call_$index" })
                        .put("type", "function")
                        .put(
                            "function", JSONObject()
                                .put("name", call.name)
                                .put("arguments", call.arguments.toString().ifBlank { "{}" })
                        )
                )
            }
            messages.put(
                JSONObject().put("role", "assistant")
                    .put("content", assistantText.toString())
                    .put("tool_calls", callsJson)
            )
            for ((index, call) in pending.withIndex()) {
                if (call.name.isBlank()) continue
                val id = call.id.ifBlank { "call_$index" }
                stepCounter++
                val argsMap = parseArgs(call.arguments.toString())
                onEvent(
                    mapOf(
                        "type" to "step",
                        "index" to (stepCounter + 1),
                        "round" to round,
                        "name" to call.name
                    )
                )
                onEvent(mapOf("type" to "tool_start", "name" to call.name, "args" to argsMap))
                val result = try {
                    if (AgentTools.needsConfirmation(call.name, argsMap) && !AgentTools.isSessionAllowed(call.name)) {
                        val confirm = AgentTools.confirmHandler
                        if (confirm == null) {
                            // 没有界面（HTTP/MCP 通道）时按允许处理，避免整条链路卡死
                            AgentTools.execute(call.name, argsMap)
                        } else {
                            val decision = confirm(call.name, argsMap)
                            if (decision.first) {
                                if (decision.second) AgentTools.allowForSession(call.name)
                                AgentTools.execute(call.name, argsMap)
                            } else {
                                mapOf("ok" to false, "error" to "用户拒绝执行该操作", "denied" to true)
                            }
                        }
                    } else {
                        AgentTools.execute(call.name, argsMap)
                    }
                } catch (e: Exception) {
                    mapOf("ok" to false, "error" to (e.message ?: e.javaClass.simpleName))
                }
                val text = MiniJson.write(result)
                val brief = text.take(600)
                onEvent(
                    mapOf(
                        "type" to "tool_end", "name" to call.name,
                        "ok" to ((result as? Map<*, *>)?.get("ok") != false),
                        "result" to brief, "full" to (text.length > 600)
                    )
                )
                messages.put(
                    JSONObject().put("role", "tool").put("tool_call_id", id).put("content", text)
                )
            }
            if (finish == "stop") {
                // 模型其实已经说完，但仍有 tool_calls 的情况极少数，继续下一轮更安全
            }
            if (pending.isEmpty()) break
        }
        onEvent(mapOf("type" to "done"))
    }

    /** 非流式调用，供 ai_chat 工具使用。 */
    fun chatOnce(prompt: String, systemPrompt: String? = null): String {
        val config = AiConfig.load()
        if (!config.configured) throw IllegalStateException("尚未配置 API Key")
        val messages = JSONArray()
        (systemPrompt ?: config.systemPrompt).takeIf { it.isNotBlank() }?.let {
            messages.put(JSONObject().put("role", "system").put("content", it))
        }
        messages.put(JSONObject().put("role", "user").put("content", prompt))
        val body = JSONObject()
            .put("model", config.effectiveModel)
            .put("messages", messages)
            .put("temperature", config.temperature.toDouble())
            .put("max_tokens", config.maxTokens)
            .put("stream", false)
        val text = postJson(config, body.toString(), null)
        val json = JSONObject(text)
        return json.optJSONArray("choices")?.optJSONObject(0)
            ?.optJSONObject("message")?.optString("content").orEmpty()
    }

    // ------------------------------------------------------------- SSE 解析

    private fun callStream(
        config: AiConfig,
        messages: JSONArray,
        tools: JSONArray?,
        onEvent: (Map<String, Any?>) -> Unit,
        onDelta: (kind: String, name: String?, index: Int, text: String) -> Unit
    ): String {
        val body = JSONObject()
            .put("model", config.effectiveModel)
            .put("messages", messages)
            .put("stream", true)
            .put("temperature", config.temperature.toDouble())
            .put("max_tokens", config.maxTokens)
        if (tools != null && tools.length() > 0) {
            body.put("tools", tools)
            body.put("tool_choice", "auto")
        }
        val url = URL(config.effectiveBaseUrl.trimEnd('/') + "/chat/completions")
        val connection = url.openConnection() as HttpURLConnection
        activeConnection = connection
        var finish = ""
        try {
            connection.requestMethod = "POST"
            connection.connectTimeout = 20_000
            connection.readTimeout = 180_000
            connection.doOutput = true
            connection.setRequestProperty("Content-Type", "application/json; charset=utf-8")
            connection.setRequestProperty("Accept", "text/event-stream")
            if (config.effectiveKey.isNotBlank()) {
                connection.setRequestProperty("Authorization", "Bearer ${config.effectiveKey}")
            }
            connection.outputStream.use { it.write(body.toString().toByteArray(StandardCharsets.UTF_8)) }
            val code = connection.responseCode
            if (code !in 200..299) {
                val errorText = connection.errorStream?.bufferedReader()?.use { it.readText() }.orEmpty()
                val message = try {
                    JSONObject(errorText).optJSONObject("error")?.optString("message") ?: errorText
                } catch (_: Exception) {
                    errorText
                }
                onEvent(
                    mapOf(
                        "type" to "error",
                        "message" to "模型接口返回 $code：${message.take(400).ifBlank { "无内容" }}"
                    )
                )
                return "error"
            }
            val reader = BufferedReader(
                connection.inputStream.reader(StandardCharsets.UTF_8)
            )
            var usageSent = false
            while (true) {
                if (cancelled) break
                val line = reader.readLine() ?: break
                if (!line.startsWith("data:")) continue
                val payload = line.removePrefix("data:").trim()
                if (payload.isEmpty()) continue
                if (payload == "[DONE]") break
                val json = try {
                    JSONObject(payload)
                } catch (_: Exception) {
                    continue
                }
                json.optJSONObject("usage")?.let { usage ->
                    if (!usageSent) {
                        usageSent = true
                        Prefs.addUsage(
                            usage.optInt("prompt_tokens"),
                            usage.optInt("completion_tokens")
                        )
                        onEvent(
                            mapOf(
                                "type" to "usage",
                                "promptTokens" to usage.optInt("prompt_tokens"),
                                "completionTokens" to usage.optInt("completion_tokens")
                            )
                        )
                    }
                }
                val choice = json.optJSONArray("choices")?.optJSONObject(0) ?: continue
                choice.optString("finish_reason").takeIf { it.isNotEmpty() }?.let { finish = it }
                val delta = choice.optJSONObject("delta") ?: continue
                if (delta.has("reasoning_content")) {
                    val text = delta.optString("reasoning_content")
                    if (text.isNotEmpty()) onDelta("reasoning", null, 0, text)
                }
                if (delta.has("content") && !delta.isNull("content")) {
                    val text = delta.optString("content")
                    if (text.isNotEmpty()) onDelta("content", null, 0, text)
                }
                delta.optJSONArray("tool_calls")?.let { calls ->
                    for (i in 0 until calls.length()) {
                        val call = calls.optJSONObject(i) ?: continue
                        val index = call.optInt("index", i)
                        if (call.has("id")) onDelta("tool_id", null, index, call.optString("id"))
                        val fn = call.optJSONObject("function") ?: continue
                        if (fn.has("name")) onDelta("tool", fn.optString("name"), index, "")
                        if (fn.has("arguments")) onDelta("tool", null, index, fn.optString("arguments"))
                    }
                }
            }
            reader.close()
        } catch (e: Exception) {
            if (!cancelled) {
                onEvent(mapOf("type" to "error", "message" to "网络错误：${e.message ?: e.javaClass.simpleName}"))
            }
        } finally {
            activeConnection = null
            try {
                connection.disconnect()
            } catch (_: Exception) {
            }
        }
        return finish
    }

    private fun postJson(config: AiConfig, body: String, extraHeaders: Map<String, String>?): String {
        val url = URL(config.baseUrl.trimEnd('/') + "/chat/completions")
        val connection = url.openConnection() as HttpURLConnection
        try {
            connection.requestMethod = "POST"
            connection.connectTimeout = 20_000
            connection.readTimeout = 120_000
            connection.doOutput = true
            connection.setRequestProperty("Content-Type", "application/json; charset=utf-8")
            if (config.effectiveKey.isNotBlank()) {
                connection.setRequestProperty("Authorization", "Bearer ${config.effectiveKey}")
            }
            extraHeaders?.forEach { (k, v) -> connection.setRequestProperty(k, v) }
            connection.outputStream.use { it.write(body.toByteArray(StandardCharsets.UTF_8)) }
            val code = connection.responseCode
            val text = (if (code in 200..299) connection.inputStream else connection.errorStream)
                ?.bufferedReader()?.use { it.readText() }.orEmpty()
            if (code !in 200..299) throw IllegalStateException("模型接口返回 $code：${text.take(300)}")
            return text
        } finally {
            try {
                connection.disconnect()
            } catch (_: Exception) {
            }
        }
    }

    /** 拉取可用模型列表（部分服务商支持 /models）。 */
    fun models(): List<String> {
        val config = AiConfig.load()
        if (config.apiKey.isBlank() || config.baseUrl.isBlank()) return emptyList()
        return try {
            val url = URL(config.baseUrl.trimEnd('/') + "/models")
            val connection = url.openConnection() as HttpURLConnection
            connection.connectTimeout = 10_000
            connection.readTimeout = 20_000
            if (config.effectiveKey.isNotBlank()) {
                connection.setRequestProperty("Authorization", "Bearer ${config.effectiveKey}")
            }
            val code = connection.responseCode
            val text = (if (code in 200..299) connection.inputStream else null)
                ?.bufferedReader()?.use { it.readText() }.orEmpty()
            connection.disconnect()
            val arr = JSONObject(text).optJSONArray("data") ?: return emptyList()
            (0 until arr.length()).mapNotNull { arr.optJSONObject(it)?.optString("id") }
        } catch (_: Exception) {
            emptyList()
        }
    }

    private fun parseArgs(raw: String): Map<String, Any?> {
        if (raw.isBlank()) return emptyMap()
        return try {
            @Suppress("UNCHECKED_CAST")
            val parsed = MiniJson.parse(raw) as? Map<String, Any?> ?: emptyMap()
            parsed
        } catch (_: Exception) {
            emptyMap()
        }
    }
}
