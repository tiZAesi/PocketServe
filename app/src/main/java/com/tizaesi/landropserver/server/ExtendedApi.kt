package com.tizaesi.landropserver.server

import com.tizaesi.landropserver.Prefs
import java.io.File
import java.io.OutputStream
import java.nio.charset.StandardCharsets
import java.util.Locale

/**
 * 2.0 新增的 HTTP 路由：状态、终端、运行环境、代码运行、项目、接口调试、AI、MCP。
 * 文件相关的旧接口仍由 FileServer 自己处理。
 */
object ExtendedApi {

    fun handle(
        server: FileServer,
        request: HttpRequest,
        body: ByteArray,
        out: OutputStream,
        keepAlive: Boolean
    ): Boolean {
        val path = request.path
        // 统一鉴权：/api/status 用于探活、/mcp 自行处理令牌，其余一律要求已登录
        if (path != "/api/status" && path != "/mcp" && !server.isAuthedPublic(request)) {
            server.jsonPublic(request, out, 401, mapOf("error" to "需要登录"), false)
            return true
        }
        when {
            path == "/api/status" -> status(server, request, out, keepAlive)
            path == "/api/token" -> token(server, request, out, keepAlive)
            path == "/api/theme" -> theme(server, request, out, keepAlive)
            path == "/api/token/rotate" -> rotateToken(server, request, out, keepAlive)

            path == "/api/term/session" -> termSession(server, request, out, keepAlive)
            path == "/api/term/exec" -> termExec(server, request, body, out, keepAlive)
            path == "/api/term/cd" -> termCd(server, request, body, out, keepAlive)
            path == "/api/term/cancel" -> termCancel(server, request, out, keepAlive)

            path == "/api/env/runtimes" -> envRuntimes(server, request, out, keepAlive)
            path == "/api/env/interpreter" -> envInterpreter(server, request, body, out, keepAlive)
            path == "/api/run" -> runCode(server, request, body, out, keepAlive)

            path.startsWith("/api/project/") -> project(server, path, request, body, out, keepAlive)
            path.startsWith("/api/http/") -> httpTool(server, path, request, body, out, keepAlive)
            path.startsWith("/api/ai/") -> ai(server, path, request, body, out, keepAlive)
            path == "/api/mcp/tool" -> mcpTool(server, request, body, out, keepAlive)
            path == "/mcp" -> mcpEndpoint(server, request, body, out, keepAlive)
            path.startsWith("/p/") -> serveProject(server, request, body, out, keepAlive)
            path.startsWith("/s/") -> serveSite(server, request, out, keepAlive)
            path.startsWith("/api/site/") -> site(server, path, request, body, out, keepAlive)
            path == "/terminal" -> server.serveAssetPublic(request, out, "www/terminal.html", keepAlive)
            path == "/dev" -> server.serveAssetPublic(request, out, "www/dev.html", keepAlive)
            path == "/ai" -> server.serveAssetPublic(request, out, "www/ai.html", keepAlive)
            else -> return false
        }
        return true
    }

    // ------------------------------------------------------------ 状态 / 令牌

    private fun status(server: FileServer, request: HttpRequest, out: OutputStream, keepAlive: Boolean) {
        val authed = server.isAuthedPublic(request)
        if (!authed && Prefs.password.isNotBlank()) {
            server.jsonPublic(
                request, out, 401,
                mapOf("error" to "需要登录", "authRequired" to true, "authed" to false),
                keepAlive
            )
            return
        }
        val runtimes = Runtimes.probe().map { it.toMap() }
        val ai = AiConfig.load()
        val payload = linkedMapOf<String, Any?>(
            "app" to "LanDrop Server",
            "version" to server.hooks.version,
            "running" to server.hooks.isRunning(),
            "port" to Prefs.port,
            "url" to server.publicUrl,
            "ip" to ServerInfo.ip(),
            "deviceName" to server.hooks.deviceName,
            "root" to Sandbox.root.absolutePath,
            "readOnly" to server.readOnlyPublic,
            "authRequired" to Prefs.password.isNotBlank(),
            "authed" to authed,
            "uptimeSec" to if (server.hooks.isRunning()) {
                (System.currentTimeMillis() - server.startedAtMillisPublic) / 1000
            } else 0,
            "stats" to mapOf(
                "requests" to server.requestCountPublic,
                "active" to server.activeConnectionsPublic,
                "bytes" to server.transferredBytesPublic
            ),
            "ai" to mapOf(
                "provider" to ai.provider,
                "model" to ai.model,
                "configured" to ai.configured,
                "toolsEnabled" to ai.toolsEnabled
            ),
            "features" to mapOf(
                "terminal" to true, "run" to true, "ai" to true,
                "projects" to true, "sandbox" to true, "mcp" to true
            ),
            "runtimes" to runtimes,
            "projects" to Projects.list(),
            "lastError" to server.hooks.lastError()
        )
        server.jsonPublic(request, out, 200, payload, keepAlive)
    }

    /** 当前外观：强调色 + 明暗，供 DSH 插件把网页主题对齐。 */
    private fun theme(server: FileServer, request: HttpRequest, out: OutputStream, keepAlive: Boolean) {
        val dark = server.darkThemePublic
        val accent = com.tizaesi.landropserver.Accents.hex(Prefs.accent)
        val payload = linkedMapOf<String, Any?>(
            "accent" to accent,
            "accentName" to Prefs.accent,
            "mode" to Prefs.themeMode,
            "dark" to dark,
            "palette" to if (dark) {
                mapOf(
                    "primary" to accent, "onPrimary" to "#FFFFFF",
                    "surface" to "#121212", "onSurface" to "#F2F2F2",
                    "surfaceContainer" to "#1E1E1E", "onSurfaceVariant" to "#BDBDBD",
                    "outline" to "#3A3A3A", "secondaryContainer" to "#2A2A2A"
                )
            } else {
                mapOf(
                    "primary" to accent, "onPrimary" to "#FFFFFF",
                    "surface" to "#FAFAFA", "onSurface" to "#121212",
                    "surfaceContainer" to "#EFEFEF", "onSurfaceVariant" to "#5B5B5B",
                    "outline" to "#D5D5D5", "secondaryContainer" to "#E9E9E9"
                )
            }
        )
        server.jsonPublic(request, out, 200, payload, keepAlive)
    }

    private fun token(server: FileServer, request: HttpRequest, out: OutputStream, keepAlive: Boolean) {
        server.jsonPublic(
            request, out, 200,
            mapOf("token" to Prefs.apiToken, "acl" to "full", "remoteAllowed" to Prefs.allowRemoteApi),
            keepAlive
        )
    }

    private fun rotateToken(server: FileServer, request: HttpRequest, out: OutputStream, keepAlive: Boolean) {
        server.requireWritablePublic()
        val newToken = Prefs.rotateApiToken()
        server.jsonPublic(request, out, 200, mapOf("ok" to true, "token" to newToken), keepAlive)
    }

    // ---------------------------------------------------------------- 终端

    private fun termSession(server: FileServer, request: HttpRequest, out: OutputStream, keepAlive: Boolean) {
        server.jsonPublic(
            request, out, 200,
            mapOf(
                "cwd" to Terminal.cwd,
                "shell" to Terminal.shellPath(),
                "env" to Terminal.envMap(),
                "history" to Terminal.history().takeLast(60),
                "path" to Terminal.searchPath()
            ),
            keepAlive
        )
    }

    private fun termCd(server: FileServer, request: HttpRequest, body: ByteArray, out: OutputStream, keepAlive: Boolean) {
        val data = server.bodyJsonPublic(body)
        val path = data["path"]?.toString().orEmpty()
        try {
            val cwd = Terminal.setCwd(path)
            server.jsonPublic(request, out, 200, mapOf("ok" to true, "cwd" to cwd), keepAlive)
        } catch (e: Exception) {
            server.jsonPublic(
                request, out, 400,
                mapOf("ok" to false, "error" to (e.message ?: "切换目录失败")), keepAlive
            )
        }
    }

    private fun termExec(server: FileServer, request: HttpRequest, body: ByteArray, out: OutputStream, keepAlive: Boolean) {
        if (request.method != "POST") {
            server.jsonPublic(request, out, 405, mapOf("error" to "请使用 POST"), keepAlive)
            return
        }
        val data = server.bodyJsonPublic(body)
        val cmd = data["cmd"]?.toString().orEmpty()
        if (cmd.isBlank()) {
            server.jsonPublic(request, out, 400, mapOf("error" to "缺少 cmd"), keepAlive)
            return
        }
        val timeout = ((data["timeoutMs"] as? Number)?.toInt() ?: 30_000).coerceIn(1_000, 120_000)
        val result = Terminal.exec(cmd, data["cwd"]?.toString(), timeout)
        server.jsonPublic(
            request, out, 200,
            mapOf(
                "ok" to (result.code == 0),
                "code" to result.code,
                "stdout" to result.stdout.take(200_000),
                "stderr" to result.stderr.take(20_000),
                "ms" to result.ms,
                "cwd" to result.cwd,
                "truncated" to result.truncated,
                "timedOut" to result.timedOut
            ),
            keepAlive
        )
    }

    private fun termCancel(server: FileServer, request: HttpRequest, out: OutputStream, keepAlive: Boolean) {
        Terminal.cancel()
        server.jsonPublic(request, out, 200, mapOf("ok" to true), keepAlive)
    }

    // ------------------------------------------------------------ 运行环境

    private fun envRuntimes(server: FileServer, request: HttpRequest, out: OutputStream, keepAlive: Boolean) {
        val refresh = request.query("refresh") == "1" || request.query("refresh") == "true"
        val payload = linkedMapOf<String, Any?>(
            "shell" to Terminal.shellPath(),
            "items" to Runtimes.probe(refresh).map { it.toMap() },
            "searchPaths" to (listOf("/system/bin") + Terminal.extraBinDirs())
        )
        server.jsonPublic(request, out, 200, payload, keepAlive)
    }

    private fun envInterpreter(
        server: FileServer,
        request: HttpRequest,
        body: ByteArray,
        out: OutputStream,
        keepAlive: Boolean
    ) {
        if (request.method != "POST") {
            server.jsonPublic(request, out, 405, mapOf("error" to "请使用 POST"), keepAlive)
            return
        }
        val data = server.bodyJsonPublic(body)
        val id = data["id"]?.toString().orEmpty()
        val path = data["path"]?.toString().orEmpty().trim()
        if (id.isBlank()) {
            server.jsonPublic(request, out, 400, mapOf("error" to "缺少 id"), keepAlive)
            return
        }
        if (path.isNotEmpty()) {
            val file = File(path)
            if (!file.exists() || !file.canExecute()) {
                server.jsonPublic(
                    request, out, 400,
                    mapOf("ok" to false, "error" to "路径不存在或不可执行"), keepAlive
                )
                return
            }
        }
        Prefs.setInterpreter(id, path.ifEmpty { null })
        server.jsonPublic(
            request, out, 200,
            mapOf("ok" to true, "id" to id, "path" to path, "runtimes" to Runtimes.probe(true).map { it.toMap() }),
            keepAlive
        )
    }

    private fun runCode(server: FileServer, request: HttpRequest, body: ByteArray, out: OutputStream, keepAlive: Boolean) {
        if (request.method != "POST") {
            server.jsonPublic(request, out, 405, mapOf("error" to "请使用 POST"), keepAlive)
            return
        }
        val data = server.bodyJsonPublic(body)
        val lang = data["lang"]?.toString()?.lowercase(Locale.US) ?: "js"
        val code = data["code"]?.toString().orEmpty()
        if (code.isBlank()) {
            server.jsonPublic(request, out, 400, mapOf("error" to "缺少 code"), keepAlive)
            return
        }
        val timeout = ((data["timeoutMs"] as? Number)?.toInt() ?: 30_000).coerceIn(1_000, 120_000)
        try {
            val result = CodeRunner.run(lang, code, data["stdin"]?.toString() ?: "", timeout)
            server.jsonPublic(request, out, 200, result.toMap(), keepAlive)
        } catch (e: CodeRunner.UnsupportedEngine) {
            server.jsonPublic(
                request, out, 501,
                mapOf("ok" to false, "error" to (e.message ?: "缺少运行时")), keepAlive
            )
        }
    }

    // ---------------------------------------------------------------- 项目

    private fun project(
        server: FileServer,
        path: String,
        request: HttpRequest,
        body: ByteArray,
        out: OutputStream,
        keepAlive: Boolean
    ) {
        val action = path.removePrefix("/api/project/")
        when (action) {
            "list" -> server.jsonPublic(request, out, 200, mapOf("projects" to Projects.list()), keepAlive)
            "status" -> server.jsonPublic(request, out, 200, mapOf("running" to Projects.status()), keepAlive)
            "tree" -> {
                val name = request.query("name")
                server.jsonPublic(
                    request, out, 200,
                    mapOf("name" to name, "files" to Projects.tree(name)), keepAlive
                )
            }
            "create" -> {
                server.requireWritablePublic()
                val data = server.bodyJsonPublic(body)
                val name = data["name"]?.toString().orEmpty()
                val kind = data["kind"]?.toString() ?: "static"
                try {
                    val created = Projects.create(name, kind)
                    server.jsonPublic(
                        request, out, 200,
                        created + mapOf("projects" to Projects.list()), keepAlive
                    )
                } catch (e: Projects.ProjectError) {
                    server.jsonPublic(request, out, 400, mapOf("ok" to false, "error" to e.message), keepAlive)
                }
            }
            "delete" -> {
                server.requireWritablePublic()
                val data = server.bodyJsonPublic(body)
                try {
                    Projects.delete(data["name"]?.toString().orEmpty())
                    server.jsonPublic(request, out, 200, mapOf("ok" to true), keepAlive)
                } catch (e: Projects.ProjectError) {
                    server.jsonPublic(request, out, 400, mapOf("ok" to false, "error" to e.message), keepAlive)
                }
            }
            "start" -> {
                val data = server.bodyJsonPublic(body)
                try {
                    val result = Projects.start(data["name"]?.toString().orEmpty())
                    server.jsonPublic(request, out, 200, result, keepAlive)
                } catch (e: Projects.ProjectError) {
                    server.jsonPublic(request, out, 400, mapOf("ok" to false, "error" to e.message), keepAlive)
                }
            }
            "stop" -> {
                val data = server.bodyJsonPublic(body)
                server.jsonPublic(
                    request, out, 200,
                    Projects.stop(data["name"]?.toString().orEmpty()), keepAlive
                )
            }
            else -> server.jsonPublic(request, out, 404, mapOf("error" to "未知操作"), keepAlive)
        }
    }

    /** /p/<项目名>/<文件> —— 静态预览；/p/<项目名>/__api/<路径> 走内置 JS API。 */
    private fun serveProject(
        server: FileServer,
        request: HttpRequest,
        body: ByteArray,
        out: OutputStream,
        keepAlive: Boolean
    ) {
        val rest = request.path.removePrefix("/p/")
        val slash = rest.indexOf('/')
        val rawName = if (slash >= 0) rest.substring(0, slash) else rest
        val name = HttpParser.decode(rawName)
        val relative = if (slash >= 0) rest.substring(slash + 1) else ""
        if (name.isBlank()) {
            server.jsonPublic(request, out, 404, mapOf("error" to "缺少项目名"), keepAlive)
            return
        }
        if (relative.startsWith("__api")) {
            val apiPath = "/" + relative.removePrefix("__api").trimStart('/')
            val requestJson = MiniJson.write(
                mapOf(
                    "method" to request.method,
                    "path" to apiPath,
                    "query" to request.query,
                    "headers" to request.headers,
                    "body" to String(body, StandardCharsets.UTF_8).take(64 * 1024)
                )
            )
            val result = try {
                Projects.handleApi(name, requestJson)
            } catch (e: Exception) {
                MiniJson.write(mapOf("status" to 500, "body" to mapOf("error" to (e.message ?: "执行失败"))))
            }
            var status = 200
            var payload = result
            try {
                val parsed = MiniJson.parse(result) as? Map<*, *>
                if (parsed != null) {
                    status = (parsed["status"] as? Number)?.toInt() ?: 200
                    val bodyValue = parsed["body"]
                    payload = if (bodyValue == null) result else MiniJson.write(bodyValue)
                }
            } catch (_: Exception) {
            }
            HttpWriter.send(
                out, status, "application/json; charset=utf-8",
                payload.toByteArray(StandardCharsets.UTF_8),
                listOf("Cache-Control" to "no-store"), keepAlive, request.isHead
            )
            return
        }
        val file = try {
            Projects.resolveStatic(name, relative)
        } catch (e: Exception) {
            server.jsonPublic(
                request, out, 404,
                mapOf("error" to (e.message ?: "项目不存在")), keepAlive
            )
            return
        }
        if (!file.isFile) {
            server.jsonPublic(request, out, 404, mapOf("error" to "文件不存在"), keepAlive)
            return
        }
        val bytes = file.readBytes()
        HttpWriter.send(
            out, 200, Mime.of(file.name), bytes,
            listOf("Cache-Control" to "no-cache"), keepAlive, request.isHead
        )
    }


    // ---------------------------------------------------------------- 站点

    private fun site(
        server: FileServer,
        path: String,
        request: HttpRequest,
        body: ByteArray,
        out: OutputStream,
        keepAlive: Boolean
    ) {
        when (path.removePrefix("/api/site/")) {
            "list" -> server.jsonPublic(
                request, out, 200, mapOf("sites" to Sites.list()), keepAlive
            )
            "create" -> {
                server.requireWritablePublic()
                val data = server.bodyJsonPublic(body)
                try {
                    val created = Sites.create(
                        data["name"]?.toString().orEmpty(),
                        data["template"]?.toString() ?: "landing",
                        data["ephemeral"] == true || data["ephemeral"]?.toString() == "true"
                    )
                    server.jsonPublic(
                        request, out, 200,
                        created + mapOf("sites" to Sites.list()), keepAlive
                    )
                } catch (e: Sites.SiteError) {
                    server.jsonPublic(request, out, 400, mapOf("ok" to false, "error" to e.message), keepAlive)
                }
            }
            "deploy" -> {
                server.requireWritablePublic()
                val data = server.bodyJsonPublic(body)
                val zipPath = data["zip"]?.toString().orEmpty()
                if (zipPath.isBlank()) {
                    server.jsonPublic(request, out, 400, mapOf("error" to "缺少 zip 路径"), keepAlive)
                    return
                }
                val zipFile = try {
                    Sandbox.resolve(zipPath)
                } catch (e: Sandbox.AccessException) {
                    server.jsonPublic(request, out, 400, mapOf("error" to e.message), keepAlive)
                    return
                }
                try {
                    val result = Sites.deploy(
                        zipFile,
                        data["name"]?.toString(),
                        data["ephemeral"] == true || data["ephemeral"]?.toString() == "true"
                    )
                    zipFile.delete()
                    server.jsonPublic(
                        request, out, 200,
                        result + mapOf("sites" to Sites.list()), keepAlive
                    )
                } catch (e: Sites.SiteError) {
                    server.jsonPublic(request, out, 400, mapOf("ok" to false, "error" to e.message), keepAlive)
                }
            }
            "delete" -> {
                server.requireWritablePublic()
                val data = server.bodyJsonPublic(body)
                try {
                    Sites.delete(data["name"]?.toString().orEmpty())
                    server.jsonPublic(
                        request, out, 200,
                        mapOf("ok" to true, "sites" to Sites.list()), keepAlive
                    )
                } catch (e: Sites.SiteError) {
                    server.jsonPublic(request, out, 400, mapOf("ok" to false, "error" to e.message), keepAlive)
                }
            }
            "tree" -> {
                try {
                    server.jsonPublic(
                        request, out, 200,
                        mapOf("name" to request.query("name"), "files" to Sites.tree(request.query("name"))),
                        keepAlive
                    )
                } catch (e: Sites.SiteError) {
                    server.jsonPublic(request, out, 400, mapOf("error" to e.message), keepAlive)
                }
            }
            "file" -> {
                try {
                    server.jsonPublic(
                        request, out, 200,
                        mapOf(
                            "name" to request.query("name"),
                            "path" to request.query("path"),
                            "content" to Sites.read(request.query("name"), request.query("path"))
                        ),
                        keepAlive
                    )
                } catch (e: Sites.SiteError) {
                    server.jsonPublic(request, out, 400, mapOf("error" to e.message), keepAlive)
                }
            }
            "save" -> {
                server.requireWritablePublic()
                val data = server.bodyJsonPublic(body)
                try {
                    Sites.save(
                        data["name"]?.toString().orEmpty(),
                        data["path"]?.toString().orEmpty(),
                        data["content"]?.toString().orEmpty()
                    )
                    server.jsonPublic(request, out, 200, mapOf("ok" to true), keepAlive)
                } catch (e: Sites.SiteError) {
                    server.jsonPublic(request, out, 400, mapOf("ok" to false, "error" to e.message), keepAlive)
                }
            }
            else -> server.jsonPublic(request, out, 404, mapOf("error" to "未知操作"), keepAlive)
        }
    }

    /** /s/<站点名>/<路径>：直接提供站点文件。 */
    private fun serveSite(server: FileServer, request: HttpRequest, out: OutputStream, keepAlive: Boolean) {
        val rest = request.path.removePrefix("/s/")
        val slash = rest.indexOf('/')
        val rawName = if (slash >= 0) rest.substring(0, slash) else rest
        val name = HttpParser.decode(rawName)
        val relative = if (slash >= 0) rest.substring(slash + 1) else ""
        val file = try {
            Sites.resolveStatic(name, relative)
        } catch (e: Exception) {
            server.jsonPublic(
                request, out, 404,
                mapOf("error" to (e.message ?: "站点不存在")), keepAlive
            )
            return
        }
        if (!file.isFile) {
            server.jsonPublic(
                request, out, 404,
                mapOf("error" to "没有 index.html，或路径不存在"), keepAlive
            )
            return
        }
        val bytes = file.readBytes()
        HttpWriter.send(
            out, 200, Mime.of(file.name), bytes,
            listOf("Cache-Control" to "no-cache"), keepAlive, request.isHead
        )
    }

    // ------------------------------------------------------------ 接口调试

    private fun httpTool(
        server: FileServer,
        path: String,
        request: HttpRequest,
        body: ByteArray,
        out: OutputStream,
        keepAlive: Boolean
    ) {
        when (path.removePrefix("/api/http/")) {
            "request" -> {
                val data = server.bodyJsonPublic(body)
                val url = data["url"]?.toString().orEmpty()
                if (url.isBlank()) {
                    server.jsonPublic(request, out, 400, mapOf("error" to "缺少 url"), keepAlive)
                    return
                }
                val headers = HashMap<String, String>()
                (data["headers"] as? Map<*, *>)?.forEach { (k, v) ->
                    headers[k.toString()] = v?.toString().orEmpty()
                }
                val timeout = ((data["timeoutMs"] as? Number)?.toInt() ?: 20_000).coerceIn(1_000, 60_000)
                val response = ApiTester.request(
                    data["method"]?.toString() ?: "GET",
                    url, headers, data["body"]?.toString(), timeout
                )
                server.jsonPublic(request, out, 200, response.toMap(), keepAlive)
            }
            "history" -> server.jsonPublic(
                request, out, 200, mapOf("history" to ApiTester.history()), keepAlive
            )
            "clear" -> {
                ApiTester.clearHistory()
                server.jsonPublic(request, out, 200, mapOf("ok" to true), keepAlive)
            }
            else -> server.jsonPublic(request, out, 404, mapOf("error" to "未知操作"), keepAlive)
        }
    }

    // ------------------------------------------------------------------ AI

    private fun ai(
        server: FileServer,
        path: String,
        request: HttpRequest,
        body: ByteArray,
        out: OutputStream,
        keepAlive: Boolean
    ) {
        when (path.removePrefix("/api/ai/")) {
            "config" -> {
                if (request.method == "POST") {
                    val data = server.bodyJsonPublic(body)
                    AiConfig.save(data)
                    server.jsonPublic(
                        request, out, 200,
                        mapOf("ok" to true, "config" to AiConfig.load().toMap()), keepAlive
                    )
                } else {
                    server.jsonPublic(request, out, 200, AiConfig.load().toMap(), keepAlive)
                }
            }
            "prompts" -> {
                if (request.method == "POST") {
                    val data = server.bodyJsonPublic(body)
                    val title = data["title"]?.toString().orEmpty()
                    val promptBody = data["body"]?.toString().orEmpty()
                    if (promptBody.isBlank()) {
                        server.jsonPublic(request, out, 400, mapOf("error" to "缺少 body"), keepAlive)
                        return
                    }
                    Prefs.addPrompt(title, promptBody)
                    server.jsonPublic(
                        request, out, 200,
                        mapOf("ok" to true, "presets" to AiPresets.promptPresets()), keepAlive
                    )
                } else {
                    server.jsonPublic(
                        request, out, 200,
                        mapOf("presets" to AiPresets.promptPresets()), keepAlive
                    )
                }
            }
            "prompts/delete" -> {
                val data = server.bodyJsonPublic(body)
                data["id"]?.toString()?.let { Prefs.removePrompt(it) }
                server.jsonPublic(
                    request, out, 200,
                    mapOf("ok" to true, "presets" to AiPresets.promptPresets()), keepAlive
                )
            }
            "models" -> server.jsonPublic(
                request, out, 200, mapOf("models" to AiClient.models()), keepAlive
            )
            "cancel" -> {
                AiClient.cancel()
                server.jsonPublic(request, out, 200, mapOf("ok" to true), keepAlive)
            }
            "chat" -> chatStream(server, request, body, out)
            else -> server.jsonPublic(request, out, 404, mapOf("error" to "未知操作"), keepAlive)
        }
    }

    /** SSE 流式对话；连接在结束时关闭。 */
    private fun chatStream(server: FileServer, request: HttpRequest, body: ByteArray, out: OutputStream) {
        if (request.method != "POST") {
            server.jsonPublic(request, out, 405, mapOf("error" to "请使用 POST"), false)
            return
        }
        val data = server.bodyJsonPublic(body)
        val rawMessages = data["messages"] as? List<*> ?: emptyList<Any?>()
        val history = rawMessages.mapNotNull { item ->
            val map = item as? Map<*, *> ?: return@mapNotNull null
            mapOf(
                "role" to (map["role"]?.toString() ?: "user"),
                "content" to (map["content"]?.toString() ?: "")
            )
        }
        if (history.isEmpty()) {
            server.jsonPublic(request, out, 400, mapOf("error" to "messages 不能为空"), false)
            return
        }
        val tools = data["tools"]?.toString()?.toBoolean() ?: true
        val systemPrompt = data["systemPrompt"]?.toString()
        val headers = listOf(
            "Content-Type" to "text/event-stream; charset=utf-8",
            "Cache-Control" to "no-cache, no-transform",
            "X-Accel-Buffering" to "no",
            "Transfer-Encoding" to "chunked"
        )
        HttpWriter.writeHead(out, 200, headers, keepAlive = false)
        val chunked = ChunkedOutputStream(out)
        fun emit(event: Map<String, Any?>) {
            try {
                chunked.write(("data: " + MiniJson.write(event) + "\n\n").toByteArray(StandardCharsets.UTF_8))
                chunked.flush()
            } catch (_: Exception) {
            }
        }
        try {
            AiClient.chat(history, systemPrompt, tools) { event -> emit(event) }
        } catch (e: Exception) {
            emit(mapOf("type" to "error", "message" to (e.message ?: "对话失败")))
        }
        try {
            chunked.write("data: [DONE]\n\n".toByteArray(StandardCharsets.UTF_8))
            chunked.finish()
        } catch (_: Exception) {
        }
    }

    // ------------------------------------------------------- MCP / 统一工具

    private fun mcpTool(server: FileServer, request: HttpRequest, body: ByteArray, out: OutputStream, keepAlive: Boolean) {
        if (request.method != "POST") {
            server.jsonPublic(request, out, 405, mapOf("error" to "请使用 POST"), keepAlive)
            return
        }
        val data = try {
            server.bodyJsonPublic(body)
        } catch (e: Exception) {
            server.jsonPublic(request, out, 400, mapOf("error" to "请求格式错误"), keepAlive)
            return
        }
        val name = data["name"]?.toString().orEmpty()
        @Suppress("UNCHECKED_CAST")
        val args = (data["args"] as? Map<String, Any?>) ?: emptyMap()
        val result = AgentTools.execute(name, args)
        server.jsonPublic(request, out, 200, result, keepAlive)
    }

    private fun mcpEndpoint(
        server: FileServer,
        request: HttpRequest,
        body: ByteArray,
        out: OutputStream,
        keepAlive: Boolean
    ) {
        if (request.method != "POST") {
            server.jsonPublic(
                request, out, 405,
                mapOf("error" to "MCP Streamable HTTP 需要 POST"),
                false
            )
            return
        }
        if (!server.isAuthedPublic(request)) {
            server.jsonPublic(request, out, 401, mapOf("error" to "需要 X-LanDrop-Token"), false)
            return
        }
        val result = McpServer.handle(String(body, StandardCharsets.UTF_8))
        if (result.notification) {
            HttpWriter.writeHead(out, 202, listOf("Content-Length" to "0"), keepAlive)
            return
        }
        HttpWriter.send(
            out, result.status, "application/json; charset=utf-8",
            result.body.toByteArray(StandardCharsets.UTF_8),
            listOf("Cache-Control" to "no-store"), keepAlive, request.isHead
        )
    }
}
