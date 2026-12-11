package com.tizaesi.landropserver.server

import com.tizaesi.landropserver.App
import com.tizaesi.landropserver.AppControl
import com.tizaesi.landropserver.Prefs
import com.tizaesi.landropserver.ServerManager
import com.tizaesi.landropserver.ServerService
import java.io.File
import java.util.Locale

/**
 * 工具注册表：AI Agent 与 MCP 共用同一套实现，
 * 保证「助手能做的事」和「外部工具能做的事」完全一致。
 */
object AgentTools {

    fun schemas(): List<Map<String, Any?>> = listOf(
        tool(
            "server_status", "查看 LanDrop 服务器状态：是否运行、访问地址、端口、统计、运行环境。",
            mapOf()
        ),
        tool(
            "server_start", "启动局域网服务器。", mapOf()
        ),
        tool(
            "server_stop", "停止局域网服务器（正在下载的传输会中断）。", mapOf()
        ),
        tool(
            "server_restart", "重启局域网服务器（修改端口/密码/共享目录后需要）。", mapOf()
        ),
        tool(
            "fs_list", "列出共享目录内某个路径下的文件与文件夹。",
            mapOf(
                "path" to prop("string", "目录路径，例如 /Download；斜杠表示共享根目录", it = true),
                "hidden" to prop("boolean", "是否包含以 . 开头的隐藏项")
            )
        ),
        tool(
            "fs_read", "读取文本文件内容（最大 256KB，二进制会报错）。",
            mapOf("path" to prop("string", "文件路径", it = true))
        ),
        tool(
            "fs_write", "写入文本文件；文件不存在时创建，父目录自动创建。只读模式下会失败。",
            mapOf(
                "path" to prop("string", "文件路径", it = true),
                "content" to prop("string", "完整文件内容", it = true)
            )
        ),
        tool(
            "fs_mkdir", "在指定目录下创建子目录。",
            mapOf(
                "path" to prop("string", "父目录路径", it = true),
                "name" to prop("string", "新目录名", it = true)
            )
        ),
        tool(
            "fs_delete", "删除文件或目录（目录会递归删除，不可恢复）。",
            mapOf("paths" to prop("array", "要删除的路径列表", it = true))
        ),
        tool(
            "fs_move", "复制或移动文件/目录到目标目录。",
            mapOf(
                "paths" to prop("array", "源路径列表", it = true),
                "dest" to prop("string", "目标目录", it = true),
                "move" to prop("boolean", "true 为移动，false 为复制")
            )
        ),
        tool(
            "fs_search", "在共享目录内按文件名递归搜索（最多 400 条）。",
            mapOf(
                "path" to prop("string", "搜索起点，默认 /"),
                "q" to prop("string", "关键词", it = true)
            )
        ),
        tool(
            "term_exec", "在手机上执行一条 shell 命令并返回输出。支持管道与重定向，默认 30 秒超时。",
            mapOf(
                "cmd" to prop("string", "命令，例如 ls -l /sdcard", it = true),
                "cwd" to prop("string", "工作目录，默认当前终端目录"),
                "timeoutMs" to prop("integer", "超时毫秒数，最大 120000")
            )
        ),
        tool(
            "term_cd", "切换终端工作目录。",
            mapOf("path" to prop("string", "目标目录", it = true))
        ),
        tool(
            "run_code", "运行一段代码：lang 为 sh / js / python / node。js 使用内置引擎，始终可用。",
            mapOf(
                "lang" to prop("string", "语言：sh、js、python、node", it = true),
                "code" to prop("string", "完整代码", it = true),
                "stdin" to prop("string", "标准输入"),
                "timeoutMs" to prop("integer", "超时毫秒数")
            )
        ),
        tool(
            "http_request", "发起一次 HTTP 请求（用于调试接口），返回状态码、响应头与响应体。",
            mapOf(
                "method" to prop("string", "GET / POST / PUT / DELETE 等"),
                "url" to prop("string", "完整地址，必须 http 或 https", it = true),
                "headers" to prop("object", "请求头键值对"),
                "body" to prop("string", "请求体")
            )
        ),
        tool(
            "env_runtimes", "探测手机上的运行环境：sh、内置 JS、node、python、git 是否可用及版本。",
            mapOf("refresh" to prop("boolean", "是否强制重新探测"))
        ),
        tool(
            "project_list", "列出开发项目及其运行状态。",
            mapOf()
        ),
        tool(
            "project_create", "创建项目脚手架：static（静态站点）、node、python、api（内置 JS 接口）。",
            mapOf(
                "name" to prop("string", "项目名", it = true),
                "kind" to prop("string", "static / node / python / api", it = true)
            )
        ),
        tool(
            "project_start", "启动项目（node/python 会用外部解释器起进程）。",
            mapOf("name" to prop("string", "项目名", it = true))
        ),
        tool(
            "project_stop", "停止项目。",
            mapOf("name" to prop("string", "项目名", it = true))
        ),
        tool(
            "site_list", "列出已部署的站点（含临时站点的到期时间）。", mapOf()
        ),
        tool(
            "site_create", "用内置模板新建站点：landing / docs / playground / blank。",
            mapOf(
                "name" to prop("string", "站点名", it = true),
                "template" to prop("string", "模板：landing / docs / playground / blank"),
                "ephemeral" to prop("boolean", "是否临时站点（2 小时后自动清理）")
            )
        ),
        tool(
            "site_deploy", "把共享目录里的 zip 源码包解压部署成站点。",
            mapOf(
                "zip" to prop("string", "zip 的路径，例如 /.landrop/tmp/site.zip", it = true),
                "name" to prop("string", "站点名，默认取 zip 文件名"),
                "ephemeral" to prop("boolean", "是否临时站点")
            )
        ),
        tool(
            "site_delete", "删除站点。",
            mapOf("name" to prop("string", "站点名", it = true))
        ),
        tool(
            "ask_user", "向用户提问并给出可选项，等待用户选择后继续。需要用户确认方案时优先用它。",
            mapOf(
                "question" to prop("string", "要问的问题", it = true),
                "options" to prop("array", "可选项文本列表，2-6 个"),
                "allow_custom" to prop("boolean", "是否允许用户自行输入")
            )
        ),
        tool(
            "app_get_state", "读取应用当前状态：当前页签、主题色、明暗模式、语言、版本。", mapOf()
        ),
        tool(
            "app_set_theme", "修改应用外观：主题色（mono/teal/blue/violet/green/amber/rose/auto）与明暗（system/light/dark）。",
            mapOf(
                "accent" to prop("string", "主题色 id"),
                "mode" to prop("string", "system / light / dark")
            )
        ),
        tool(
            "app_open_tab", "切换应用底栏页面：server / terminal / dev / ai / settings。",
            mapOf("tab" to prop("string", "页签 id", it = true))
        ),
        tool(
            "ai_chat", "让内置 AI 回答一个问题（不流式，适合一次性的子任务）。",
            mapOf(
                "prompt" to prop("string", "问题或指令", it = true),
                "system" to prop("string", "可选的系统提示词")
            )
        )
    )

    private fun tool(name: String, description: String, params: Map<String, Any?>): Map<String, Any?> {
        val required = params.filterValues { (it as Map<*, *>)["x-required"] == true }.keys.toList()
        val properties = LinkedHashMap<String, Any?>()
        params.forEach { (key, value) ->
            @Suppress("UNCHECKED_CAST")
            val map = (value as Map<String, Any?>).toMutableMap()
            map.remove("x-required")
            properties[key] = map
        }
        return linkedMapOf(
            "type" to "function",
            "function" to linkedMapOf(
                "name" to name,
                "description" to description,
                "parameters" to linkedMapOf(
                    "type" to "object",
                    "properties" to properties,
                    "required" to required
                )
            )
        )
    }

    private fun prop(type: String, description: String, it: Boolean = false): Map<String, Any?> {
        val map = linkedMapOf<String, Any?>("type" to type, "description" to description)
        if (it) map["x-required"] = true
        if (type == "array") map["items"] = linkedMapOf("type" to "string")
        return map
    }

    // --------------------------------------------------------------- 执行入口

    fun execute(name: String, args: Map<String, Any?>): Map<String, Any?> = try {
        val result = when (name) {
            "server_status" -> serverStatus()
            "server_start" -> serverStart()
            "server_stop" -> serverStop()
            "server_restart" -> serverRestart()
            "fs_list" -> fsList(args)
            "fs_read" -> fsRead(args)
            "fs_write" -> fsWrite(args)
            "fs_mkdir" -> fsMkdir(args)
            "fs_delete" -> fsDelete(args)
            "fs_move" -> fsMove(args)
            "fs_search" -> fsSearch(args)
            "term_exec" -> termExec(args)
            "term_cd" -> termCd(args)
            "run_code" -> runCode(args)
            "http_request" -> httpRequest(args)
            "env_runtimes" -> envRuntimes(args)
            "project_list" -> mapOf("ok" to true, "projects" to Projects.list())
            "project_create" -> mapOf(
                "ok" to true,
                "project" to Projects.create(
                    args["name"]?.toString().orEmpty(),
                    args["kind"]?.toString()?.lowercase(Locale.US) ?: "static"
                )
            )
            "project_start" -> mapOf(
                "ok" to true,
                "result" to Projects.start(args["name"]?.toString().orEmpty())
            )
            "project_stop" -> mapOf(
                "ok" to true,
                "result" to Projects.stop(args["name"]?.toString().orEmpty())
            )
            "site_list" -> mapOf("ok" to true, "sites" to Sites.list())
            "site_create" -> mapOf(
                "ok" to true,
                "site" to Sites.create(
                    args["name"]?.toString().orEmpty(),
                    args["template"]?.toString() ?: "landing",
                    args["ephemeral"] == true || args["ephemeral"]?.toString() == "true"
                )
            )
            "site_deploy" -> {
                val zip = Sandbox.resolve(args["zip"]?.toString())
                val result = Sites.deploy(
                    zip,
                    args["name"]?.toString(),
                    args["ephemeral"] == true || args["ephemeral"]?.toString() == "true"
                )
                zip.delete()
                mapOf("ok" to true, "site" to result)
            }
            "site_delete" -> mapOf(
                "ok" to true,
                "result" to Sites.delete(args["name"]?.toString().orEmpty())
            )
            "ask_user" -> askUser(args)
            "app_get_state" -> appState()
            "app_set_theme" -> appSetTheme(args)
            "app_open_tab" -> {
                val tab = args["tab"]?.toString().orEmpty()
                AppControl.openTab(tab)
                mapOf("ok" to true, "tab" to tab)
            }
            "ai_chat" -> mapOf(
                "ok" to true,
                "reply" to AiClient.chatOnce(
                    args["prompt"]?.toString().orEmpty(),
                    args["system"]?.toString()
                )
            )
            else -> return mapOf("ok" to false, "error" to "未知工具：$name")
        }
        if (result["ok"] == null) mapOf("ok" to true) + result else result
    } catch (e: Sandbox.AccessException) {
        mapOf("ok" to false, "status" to e.status, "error" to e.message)
    } catch (e: Sites.SiteError) {
        mapOf("ok" to false, "error" to e.message)
    } catch (e: Projects.ProjectError) {
        mapOf("ok" to false, "error" to e.message)
    } catch (e: CodeRunner.UnsupportedEngine) {
        mapOf("ok" to false, "error" to e.message)
    } catch (e: Exception) {
        mapOf("ok" to false, "error" to (e.message ?: e.javaClass.simpleName))
    }

    // ------------------------------------------------------------ 确认与提问

    /** 会改数据或执行代码的工具，执行前需要用户确认。 */
    private val DANGEROUS = setOf(
        "fs_write", "fs_delete", "fs_move", "fs_mkdir",
        "term_exec", "run_code", "http_request",
        "site_deploy", "site_delete", "project_create", "project_start", "project_stop",
        "server_stop", "server_restart", "app_set_theme"
    )

    private val sessionAllowed = java.util.concurrent.ConcurrentHashMap.newKeySet<String>()

    /** 界面提供的确认回调（AI 页设置，其它通道为空）。 */
    @Volatile
    var confirmHandler: ((String, Map<String, Any?>) -> Pair<Boolean, Boolean>)? = null

    /** 界面提供的提问回调。 */
    @Volatile
    var askHandler: ((String, List<String>, Boolean) -> String?)? = null

    fun needsConfirmation(tool: String, args: Map<String, Any?>): Boolean {
        if (!Prefs.confirmTools) return false
        if (tool !in DANGEROUS) return false
        // http_request 只对写方法要求确认
        if (tool == "http_request") {
            val method = args["method"]?.toString()?.uppercase(java.util.Locale.US) ?: "GET"
            return method !in setOf("GET", "HEAD", "OPTIONS")
        }
        return true
    }

    fun isSessionAllowed(tool: String): Boolean = tool in sessionAllowed

    fun allowForSession(tool: String) {
        sessionAllowed.add(tool)
    }

    fun clearSessionAllowed() {
        sessionAllowed.clear()
    }

    private fun askUser(args: Map<String, Any?>): Map<String, Any?> {
        val question = args["question"]?.toString().orEmpty().ifBlank { "请选择" }
        val options = when (val raw = args["options"]) {
            is List<*> -> raw.mapNotNull { it?.toString()?.takeIf { text -> text.isNotBlank() } }
            is Array<*> -> raw.mapNotNull { it?.toString() }
            else -> emptyList()
        }.take(8)
        val allowCustom = args["allow_custom"] == true || args["allow_custom"]?.toString() == "true"
        val handler = askHandler
            ?: return mapOf("ok" to false, "error" to "当前通道不支持提问，请直接继续或改为文字说明")
        val answer = handler(question, options, allowCustom)
            ?: return mapOf("ok" to false, "error" to "用户取消了选择", "cancelled" to true)
        return mapOf("ok" to true, "answer" to answer)
    }

    private fun appState(): Map<String, Any?> = mapOf(
        "ok" to true,
        "tab" to AppControl.currentTab,
        "accent" to Prefs.accent,
        "themeMode" to Prefs.themeMode,
        "agentMode" to Prefs.agentMode,
        "version" to ServerManager.VERSION,
        "language" to (java.util.Locale.getDefault().toString())
    )

    private fun appSetTheme(args: Map<String, Any?>): Map<String, Any?> {
        args["accent"]?.toString()?.takeIf { it.isNotBlank() }?.let {
            if (com.tizaesi.landropserver.Accents.items.any { item -> item.id == it }) Prefs.accent = it
        }
        args["mode"]?.toString()?.takeIf { it in setOf("system", "light", "dark") }?.let { Prefs.themeMode = it }
        AppControl.reload()
        return mapOf("ok" to true, "accent" to Prefs.accent, "mode" to Prefs.themeMode)
    }

    // ---------------------------------------------------------------- 各实现

    private fun serverStatus(): Map<String, Any?> = linkedMapOf(
        "ok" to true,
        "running" to ServerManager.isRunning(),
        "url" to ServerManager.publicUrl(),
        "port" to Prefs.port,
        "root" to Sandbox.root.absolutePath,
        "readOnly" to Prefs.readOnly,
        "uptimeSec" to ServerManager.uptimeSeconds(),
        "requests" to ServerManager.requestCount(),
        "clients" to ServerManager.activeClients(),
        "runtimes" to Runtimes.probe().map { it.toMap() },
        "projects" to Projects.list()
    )

    private fun serverStart(): Map<String, Any?> {
        if (!ServerManager.isRunning()) {
            // 走前台服务，避免应用退到后台后服务被系统回收
            ServerService.start(App.context)
            var waited = 0
            while (!ServerManager.isRunning() && waited < 4_000) {
                Thread.sleep(120)
                waited += 120
            }
        }
        val running = ServerManager.isRunning()
        return mapOf(
            "ok" to running,
            "running" to running,
            "url" to ServerManager.publicUrl(),
            "error" to (if (running) null else (ServerManager.lastError ?: "启动超时"))
        )
    }

    private fun serverStop(): Map<String, Any?> {
        ServerManager.stop()
        ServerService.stop(App.context)
        return mapOf("ok" to true, "running" to false)
    }

    private fun serverRestart(): Map<String, Any?> {
        ServerService.stop(App.context)
        ServerManager.restart(App.context)
        if (!ServerManager.isRunning()) {
            ServerService.start(App.context)
            var waited = 0
            while (!ServerManager.isRunning() && waited < 4_000) {
                Thread.sleep(120)
                waited += 120
            }
        }
        return mapOf("ok" to true, "running" to ServerManager.isRunning(), "url" to ServerManager.publicUrl())
    }

    private fun fsList(args: Map<String, Any?>): Map<String, Any?> {
        val dir = Sandbox.resolve(args["path"]?.toString() ?: "/")
        if (!dir.isDirectory) return mapOf("ok" to false, "error" to "不是目录：${Sandbox.relative(dir)}")
        val showHidden = args["hidden"] == true || args["hidden"]?.toString() == "true"
        val files = (dir.listFiles() ?: emptyArray())
            .filter { showHidden || !it.name.startsWith(".") }
            .sortedWith(compareBy<File>({ !it.isDirectory }, { it.name.lowercase(Locale.US) }))
        val entries = files.take(1000).map { file ->
            linkedMapOf<String, Any?>(
                "name" to file.name,
                "path" to Sandbox.relative(file),
                "dir" to file.isDirectory,
                "size" to (if (file.isDirectory) 0L else file.length()),
                "mtime" to file.lastModified()
            )
        }
        return mapOf(
            "ok" to true,
            "path" to Sandbox.relative(dir),
            "count" to entries.size,
            "truncated" to (files.size > 1000),
            "entries" to entries
        )
    }

    private fun fsRead(args: Map<String, Any?>): Map<String, Any?> {
        val file = Sandbox.resolve(args["path"]?.toString())
        if (!file.isFile) return mapOf("ok" to false, "error" to "文件不存在：${Sandbox.relative(file)}")
        if (file.length() > 256 * 1024) {
            return mapOf(
                "ok" to false,
                "error" to "文件过大（${file.length()} 字节），请用 term_exec 配合 head/tail 分段读取"
            )
        }
        val bytes = file.readBytes()
        if (bytes.take(4096).any { it == 0.toByte() }) {
            return mapOf("ok" to false, "error" to "二进制文件，无法按文本读取")
        }
        return mapOf(
            "ok" to true,
            "path" to Sandbox.relative(file),
            "size" to file.length(),
            "content" to String(bytes, Charsets.UTF_8)
        )
    }

    private fun fsWrite(args: Map<String, Any?>): Map<String, Any?> {
        if (Prefs.readOnly) return mapOf("ok" to false, "error" to "服务器处于只读模式，已拒绝写入")
        val file = Sandbox.resolve(args["path"]?.toString())
        val content = args["content"]?.toString() ?: ""
        file.parentFile?.mkdirs()
        file.writeText(content, Charsets.UTF_8)
        return mapOf("ok" to true, "path" to Sandbox.relative(file), "size" to file.length())
    }

    private fun fsMkdir(args: Map<String, Any?>): Map<String, Any?> {
        if (Prefs.readOnly) return mapOf("ok" to false, "error" to "服务器处于只读模式")
        val parent = Sandbox.resolve(args["path"]?.toString() ?: "/")
        val name = args["name"]?.toString()?.trim().orEmpty()
        if (name.isEmpty() || name.contains('/')) return mapOf("ok" to false, "error" to "目录名不合法")
        val target = File(parent, name)
        if (target.exists()) return mapOf("ok" to false, "error" to "已存在：$name")
        val ok = target.mkdirs()
        return mapOf("ok" to ok, "path" to Sandbox.relative(target), "error" to if (ok) null else "创建失败")
    }

    private fun fsDelete(args: Map<String, Any?>): Map<String, Any?> {
        if (Prefs.readOnly) return mapOf("ok" to false, "error" to "服务器处于只读模式")
        val paths = stringList(args["paths"])
        if (paths.isEmpty()) return mapOf("ok" to false, "error" to "未提供 paths")
        val failed = ArrayList<String>()
        var deleted = 0
        for (p in paths) {
            try {
                val file = Sandbox.resolve(p)
                if (file.path == Sandbox.root.path) {
                    failed.add(p)
                    continue
                }
                if (file.exists() && file.deleteRecursively()) deleted++ else failed.add(p)
            } catch (_: Exception) {
                failed.add(p)
            }
        }
        return mapOf("ok" to failed.isEmpty(), "deleted" to deleted, "failed" to failed)
    }

    private fun fsMove(args: Map<String, Any?>): Map<String, Any?> {
        if (Prefs.readOnly) return mapOf("ok" to false, "error" to "服务器处于只读模式")
        val paths = stringList(args["paths"])
        val dest = Sandbox.resolve(args["dest"]?.toString() ?: "/")
        if (!dest.isDirectory) return mapOf("ok" to false, "error" to "目标不是目录")
        val move = args["move"] == true || args["move"]?.toString() == "true"
        val done = ArrayList<String>()
        val failed = ArrayList<String>()
        for (p in paths) {
            try {
                val src = Sandbox.resolve(p)
                val target = File(dest, src.name)
                if (target.exists()) {
                    failed.add(p)
                    continue
                }
                val ok = if (move) src.renameTo(target) else copyRecursive(src, target)
                if (ok) done.add(Sandbox.relative(target)) else failed.add(p)
            } catch (_: Exception) {
                failed.add(p)
            }
        }
        return mapOf("ok" to failed.isEmpty(), "moved" to done, "failed" to failed, "move" to move)
    }

    private fun fsSearch(args: Map<String, Any?>): Map<String, Any?> {
        val base = Sandbox.resolve(args["path"]?.toString() ?: "/")
        val needle = args["q"]?.toString()?.trim().orEmpty().lowercase(Locale.US)
        if (needle.isEmpty()) return mapOf("ok" to false, "error" to "缺少搜索关键词")
        val results = ArrayList<Map<String, Any?>>()
        val queue = ArrayDeque<File>()
        queue.add(base)
        var visited = 0
        while (queue.isNotEmpty() && results.size < 200 && visited < 20_000) {
            val dir = queue.removeFirst()
            val children = dir.listFiles() ?: continue
            for (child in children) {
                visited++
                if (child.name.startsWith(".")) continue
                if (child.name.lowercase(Locale.US).contains(needle)) {
                    results.add(
                        mapOf(
                            "name" to child.name,
                            "path" to Sandbox.relative(child),
                            "dir" to child.isDirectory,
                            "size" to child.length()
                        )
                    )
                }
                if (child.isDirectory) queue.add(child)
            }
        }
        return mapOf("ok" to true, "count" to results.size, "entries" to results)
    }

    private fun termExec(args: Map<String, Any?>): Map<String, Any?> {
        val cmd = args["cmd"]?.toString().orEmpty()
        if (cmd.isBlank()) return mapOf("ok" to false, "error" to "缺少 cmd")
        val timeout = ((args["timeoutMs"] as? Number)?.toInt() ?: 30_000).coerceIn(1000, 120_000)
        // 有活跃 PTY 会话时，命令直接在用户看得见的终端里执行
        val ptyOutput = com.tizaesi.landropserver.term.PtyBridge.capture(cmd, timeout)
        if (ptyOutput != null) {
            return mapOf(
                "ok" to true,
                "code" to 0,
                "stdout" to ptyOutput.take(120_000),
                "stderr" to "",
                "ms" to 0,
                "cwd" to Terminal.cwd,
                "timedOut" to false,
                "channel" to "pty"
            )
        }
        val result = Terminal.exec(cmd, args["cwd"]?.toString(), timeout)
        return mapOf(
            "ok" to (result.code == 0),
            "code" to result.code,
            "stdout" to result.stdout.take(120_000),
            "stderr" to result.stderr.take(20_000),
            "ms" to result.ms,
            "cwd" to result.cwd,
            "timedOut" to result.timedOut,
            "channel" to "exec"
        )
    }

    private fun termCd(args: Map<String, Any?>): Map<String, Any?> {
        val path = args["path"]?.toString().orEmpty()
        return try {
            mapOf("ok" to true, "cwd" to Terminal.setCwd(path))
        } catch (e: Exception) {
            mapOf("ok" to false, "error" to (e.message ?: "切换失败"))
        }
    }

    private fun runCode(args: Map<String, Any?>): Map<String, Any?> {
        val lang = args["lang"]?.toString() ?: "js"
        val code = args["code"]?.toString().orEmpty()
        if (code.isBlank()) return mapOf("ok" to false, "error" to "缺少 code")
        val timeout = ((args["timeoutMs"] as? Number)?.toInt() ?: 30_000).coerceIn(1000, 120_000)
        val result = CodeRunner.run(lang, code, args["stdin"]?.toString() ?: "", timeout)
        return result.toMap()
    }

    private fun httpRequest(args: Map<String, Any?>): Map<String, Any?> {
        val url = args["url"]?.toString().orEmpty()
        if (url.isBlank()) return mapOf("ok" to false, "error" to "缺少 url")
        val headers = HashMap<String, String>()
        (args["headers"] as? Map<*, *>)?.forEach { (k, v) -> headers[k.toString()] = v?.toString().orEmpty() }
        val response = ApiTester.request(
            args["method"]?.toString() ?: "GET", url, headers, args["body"]?.toString()
        )
        return response.toMap()
    }

    private fun envRuntimes(args: Map<String, Any?>): Map<String, Any?> {
        val refresh = args["refresh"] == true || args["refresh"]?.toString() == "true"
        return mapOf("ok" to true, "items" to Runtimes.probe(refresh).map { it.toMap() })
    }

    private fun stringList(value: Any?): List<String> = when (value) {
        is List<*> -> value.mapNotNull { it?.toString() }
        is Array<*> -> value.mapNotNull { it?.toString() }
        is String -> if (value.isBlank()) emptyList() else listOf(value)
        else -> emptyList()
    }

    private fun copyRecursive(src: File, dst: File): Boolean = try {
        if (src.isDirectory) {
            dst.mkdirs()
            src.listFiles()?.all { copyRecursive(it, File(dst, it.name)) } ?: false
        } else {
            dst.parentFile?.mkdirs()
            src.copyTo(dst, overwrite = true)
            true
        }
    } catch (_: Exception) {
        false
    }
}
