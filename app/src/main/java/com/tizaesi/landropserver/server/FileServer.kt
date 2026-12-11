package com.tizaesi.landropserver.server

import com.tizaesi.landropserver.Prefs

import java.io.BufferedInputStream
import java.io.BufferedOutputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.net.InetSocketAddress
import java.net.ServerSocket
import java.net.Socket
import java.net.SocketException
import java.net.SocketTimeoutException
import java.nio.charset.StandardCharsets
import java.time.Instant
import java.time.ZoneOffset
import java.time.format.DateTimeFormatter
import java.util.ArrayDeque
import java.util.Locale
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong
import java.util.zip.ZipEntry
import java.util.zip.ZipFile
import java.util.zip.ZipOutputStream

class FileServer(
    private val port: Int,
    private val rootDir: File,
    private val password: String?,
    private val readOnly: Boolean,
    private val deviceName: String,
    val publicUrl: String,
    private val accentColor: String,
    private val darkTheme: Boolean,
    private val cacheDir: File,
    private val assetLoader: (String) -> ByteArray?,
    private val host: HostHooks
) {

    companion object {
        const val VERSION = "2.0.0"
        private const val SESSION_COOKIE = "landrop_sid"
        private const val MAX_JSON_BODY = 2L * 1024 * 1024
        private const val MAX_TEXT_PREVIEW = 1024L * 1024
        private const val MAX_SEARCH_RESULTS = 400
        private const val MAX_SEARCH_VISITS = 40000
    }

    private val root: File = rootDir.canonicalFile
    private val sessions = ConcurrentHashMap<String, Long>()
    private val loginFailures = ConcurrentHashMap<String, Pair<Int, Long>>()
    private val active = AtomicInteger(0)
    private val requests = AtomicLong(0)
    private val startedAt = AtomicLong(0)
    private val bytesOut = AtomicLong(0)

    @Volatile
    private var socket: ServerSocket? = null

    @Volatile
    private var running = false

    private var acceptThread: Thread? = null
    private var pool: java.util.concurrent.ExecutorService? = null

    val isRunning: Boolean get() = running
    val activeConnections: Int get() = active.get()
    val requestCount: Long get() = requests.get()
    val startedAtMillis: Long get() = startedAt.get()
    val transferredBytes: Long get() = bytesOut.get()
    val accessPassword: String? get() = password
    val isReadOnly: Boolean get() = readOnly

    class ApiError(val status: Int, override val message: String) : Exception(message)

    // ---- 供 ExtendedApi / TermWebSocket 使用的内部访问器（同一模块内可见）
    val hooks: HostHooks get() = host
    val rootDirPublic: File get() = root
    val readOnlyPublic: Boolean get() = readOnly
    val darkThemePublic: Boolean get() = darkTheme
    val startedAtMillisPublic: Long get() = startedAt.get()
    val requestCountPublic: Long get() = requests.get()
    val activeConnectionsPublic: Int get() = active.get()
    val transferredBytesPublic: Long get() = bytesOut.get()

    fun isAuthedPublic(request: HttpRequest): Boolean = isAuthed(request)

    fun jsonPublic(request: HttpRequest, out: OutputStream, code: Int, value: Any?, keepAlive: Boolean) =
        json(out, request, code, value, keepAlive)

    fun bodyJsonPublic(body: ByteArray): Map<*, *> = bodyJson(body)

    fun requireWritablePublic() = requireWritable()

    fun serveAssetPublic(request: HttpRequest, out: OutputStream, name: String, keepAlive: Boolean) =
        serveAsset(request, out, name, keepAlive)

    @Synchronized
    fun start() {
        if (running) return
        val server = ServerSocket()
        server.reuseAddress = true
        server.bind(InetSocketAddress(port), 128)
        socket = server
        running = true
        startedAt.set(System.currentTimeMillis())
        Sandbox.setRoot(root)
        Terminal.init(root)
        Projects.init(root)
        Sites.init(root)
        Sites.Prefs0.readOnlyProvider = { readOnly }
        pool = Executors.newCachedThreadPool { runnable ->
            Thread(runnable, "landrop-http").apply { isDaemon = true }
        }
        acceptThread = Thread({ acceptLoop(server) }, "landrop-acceptor").apply {
            isDaemon = true
            start()
        }
    }

    @Synchronized
    fun stop() {
        running = false
        try {
            socket?.close()
        } catch (_: IOException) {
        }
        socket = null
        pool?.shutdownNow()
        pool = null
        sessions.clear()
    }

    private fun acceptLoop(server: ServerSocket) {
        while (running) {
            try {
                val client = server.accept()
                active.incrementAndGet()
                pool?.execute {
                    try {
                        handleClient(client)
                    } finally {
                        active.decrementAndGet()
                        try {
                            client.close()
                        } catch (_: IOException) {
                        }
                    }
                }
            } catch (e: SocketException) {
                if (running) continue else break
            } catch (e: IOException) {
                if (!running) break
            }
        }
    }

    private fun handleClient(client: Socket) {
        try {
            client.soTimeout = 60_000
            client.tcpNoDelay = true
            val input = BufferedInputStream(client.getInputStream(), 64 * 1024)
            val output = BufferedOutputStream(client.getOutputStream(), 64 * 1024)
            var keepAlive = true
            var served = 0
            while (running && keepAlive && served < 100) {
                val request = HttpParser.read(input) ?: break
                served++
                requests.incrementAndGet()
                keepAlive = dispatch(request, input, output, client)
                output.flush()
            }
        } catch (_: SocketTimeoutException) {
        } catch (_: IOException) {
        } catch (_: Exception) {
        }
    }

    /** @return whether the connection may be reused. */
    private fun dispatch(
        request: HttpRequest,
        input: BufferedInputStream,
        out: OutputStream,
        client: Socket
    ): Boolean {
        val keepAlive = !request.header("connection").orEmpty().contains("close", ignoreCase = true)
        try {
            if (request.header("upgrade")?.contains("websocket", ignoreCase = true) == true) {
                TermWebSocket.serve(this, client, input, out, request)
                return false
            }
            if (request.method == "PUT") {
                if (!isAuthed(request)) {
                    json(out, request, 401, mapOf("error" to "请先登录"), keepAlive = false)
                    return false
                }
                apiUpload(request, input, out, keepAlive)
                return keepAlive
            }
            val body: ByteArray = if (request.contentLength > 0) {
                readBody(input, request.contentLength, MAX_JSON_BODY)
            } else {
                ByteArray(0)
            }
            route(request, body, out, keepAlive)
            return keepAlive
        } catch (e: ApiError) {
            json(out, request, e.status, mapOf("error" to e.message), keepAlive = keepAlive)
            return keepAlive
        } catch (e: Exception) {
            try {
                json(out, request, 500, mapOf("error" to (e.message ?: "服务器内部错误")), keepAlive = keepAlive)
            } catch (_: IOException) {
            }
            return keepAlive
        }
    }

    private fun route(request: HttpRequest, body: ByteArray, out: OutputStream, keepAlive: Boolean) {
        if (ExtendedApi.handle(this, request, body, out, keepAlive)) return
        val path = request.path
        when {
            path == "/" || path == "/index.html" -> serveAsset(request, out, "www/index.html", keepAlive)
            path == "/favicon.ico" -> serveAsset(request, out, "www/favicon.svg", keepAlive)
            path == "/manifest.webmanifest" -> serveAsset(request, out, "www/manifest.webmanifest", keepAlive)
            path.startsWith("/static/") -> serveAsset(request, out, "www/" + path.removePrefix("/static/"), keepAlive)
            path.startsWith("/api/") -> handleApi(request, body, out, keepAlive)
            else -> {
                // Friendly fallback: serve the SPA for unknown non-API paths.
                serveAsset(request, out, "www/index.html", keepAlive)
            }
        }
    }

    // ---------------------------------------------------------------- assets

    private fun serveAsset(request: HttpRequest, out: OutputStream, name: String, keepAlive: Boolean) {
        if (request.method != "GET" && request.method != "HEAD") {
            throw ApiError(405, "方法不允许")
        }
        if (name.contains("..")) throw ApiError(404, "资源不存在")
        val bytes = assetLoader(name) ?: throw ApiError(404, "资源不存在")
        val type = Mime.of(name)
        val cache = if (name.endsWith("index.html")) "no-cache" else "public, max-age=3600"
        val extra = listOf(
            "Cache-Control" to cache,
            "X-Frame-Options" to "SAMEORIGIN",
            "Referrer-Policy" to "no-referrer"
        )
        HttpWriter.send(out, 200, type, bytes, extra, keepAlive, request.isHead)
        bytesOut.addAndGet(bytes.size.toLong())
    }

    // ------------------------------------------------------------- API routes

    private fun handleApi(request: HttpRequest, body: ByteArray, out: OutputStream, keepAlive: Boolean) {
        val path = request.path
        if (path == "/api/config" || path == "/api/login" || path == "/api/logout") {
            when (path) {
                "/api/config" -> apiConfig(request, out, keepAlive)
                "/api/login" -> apiLogin(request, body, out, keepAlive)
                else -> apiLogout(request, out, keepAlive)
            }
            return
        }
        if (!isAuthed(request)) {
            throw ApiError(401, "请先登录")
        }
        when (path) {
            "/api/list" -> apiList(request, out, keepAlive)
            "/api/raw" -> apiRaw(request, out, keepAlive, inline = true)
            "/api/download" -> apiRaw(request, out, keepAlive, inline = false)
            "/api/text" -> apiText(request, out, keepAlive)
            "/api/zip" -> apiZip(request, out, keepAlive)
            "/api/archive" -> apiArchive(request, out, keepAlive)
            "/api/extract" -> apiExtract(request, out, keepAlive)
            "/api/search" -> apiSearch(request, out, keepAlive)
            "/api/space" -> apiSpace(request, out, keepAlive)
            "/api/mkdir" -> apiMkdir(request, body, out, keepAlive)
            "/api/mkfile" -> apiMkFile(request, body, out, keepAlive)
            "/api/save" -> apiSave(request, body, out, keepAlive)
            "/api/rename" -> apiRename(request, body, out, keepAlive)
            "/api/delete" -> apiDelete(request, body, out, keepAlive)
            "/api/transfer" -> apiTransfer(request, body, out, keepAlive)
            "/api/upload" -> json(out, request, 405, mapOf("error" to "请使用 PUT 上传"), keepAlive)
            else -> throw ApiError(404, "接口不存在")
        }
    }

    private fun apiConfig(request: HttpRequest, out: OutputStream, keepAlive: Boolean) {
        val authed = isAuthed(request)
        val total = try {
            root.totalSpace
        } catch (_: Exception) {
            0L
        }
        val free = try {
            root.usableSpace
        } catch (_: Exception) {
            0L
        }
        val quick = ArrayList<Map<String, Any?>>()
        val candidates = listOf(
            "Download" to "下载",
            "Documents" to "文档",
            "Pictures" to "图片",
            "Music" to "音乐",
            "Movies" to "视频",
            "DCIM" to "相机"
        )
        for ((dirName, label) in candidates) {
            val dir = File(root, dirName)
            if (dir.isDirectory) {
                quick.add(mapOf("label" to label, "path" to "/$dirName", "icon" to dirName.lowercase(Locale.US)))
            }
        }
        val payload = linkedMapOf<String, Any?>(
            "appName" to "LanDrop Server",
            "version" to VERSION,
            "deviceName" to deviceName,
            "authRequired" to !password.isNullOrEmpty(),
            "authed" to authed,
            "readOnly" to readOnly,
            "rootName" to if (root.name == "0" || root.name.isEmpty()) "内部存储" else root.name,
            "rootPath" to if (authed) root.absolutePath else "",
            "accent" to accentColor,
            "dark" to darkTheme,
            "publicUrl" to publicUrl,
            "port" to port,
            "space" to mapOf("total" to total, "free" to free),
            "quickLinks" to quick,
            "stats" to mapOf(
                "requests" to requests.get(),
                "active" to active.get(),
                "uptime" to if (running) (System.currentTimeMillis() - startedAt.get()) / 1000 else 0,
                "bytes" to bytesOut.get()
            )
        )
        json(out, request, 200, payload, keepAlive)
    }

    private fun apiLogin(request: HttpRequest, body: ByteArray, out: OutputStream, keepAlive: Boolean) {
        if (request.method != "POST") throw ApiError(405, "方法不允许")
        if (password.isNullOrEmpty()) {
            json(out, request, 200, mapOf("ok" to true), keepAlive)
            return
        }
        val remote = request.header("x-forwarded-for") ?: "local"
        val failure = loginFailures[remote]
        if (failure != null && failure.first >= 5 && System.currentTimeMillis() < failure.second) {
            throw ApiError(429, "尝试次数过多，请稍后再试")
        }
        val data = MiniJson.parse(String(body, StandardCharsets.UTF_8)) as? Map<*, *>
            ?: throw ApiError(400, "请求格式错误")
        val given = data["password"]?.toString() ?: ""
        if (!constantEquals(given, password)) {
            val count = (failure?.first ?: 0) + 1
            loginFailures[remote] = count to (System.currentTimeMillis() + 60_000)
            throw ApiError(401, "密码不正确")
        }
        loginFailures.remove(remote)
        val token = UUID.randomUUID().toString().replace("-", "") + UUID.randomUUID().toString().replace("-", "")
        sessions[token] = System.currentTimeMillis() + 7L * 24 * 3600 * 1000
        val cookie = "$SESSION_COOKIE=$token; Path=/; Max-Age=${7 * 24 * 3600}; HttpOnly; SameSite=Lax"
        val extra = listOf("Set-Cookie" to cookie)
        val payload = MiniJson.write(mapOf("ok" to true))
        HttpWriter.send(
            out, 200, "application/json; charset=utf-8",
            payload.toByteArray(StandardCharsets.UTF_8), extra, keepAlive, request.isHead
        )
    }

    private fun apiLogout(request: HttpRequest, out: OutputStream, keepAlive: Boolean) {
        val token = request.cookie(SESSION_COOKIE)
        if (token != null) sessions.remove(token)
        val extra = listOf("Set-Cookie" to "$SESSION_COOKIE=; Path=/; Max-Age=0; HttpOnly; SameSite=Lax")
        HttpWriter.send(
            out, 200, "application/json; charset=utf-8",
            "{\"ok\":true}".toByteArray(StandardCharsets.UTF_8), extra, keepAlive, request.isHead
        )
    }

    private fun apiList(request: HttpRequest, out: OutputStream, keepAlive: Boolean) {
        val dir = resolve(request.query("path", "/"))
        if (!dir.isDirectory) throw ApiError(404, "文件夹不存在")
        val showHidden = request.query("hidden") == "1"
        val files = dir.listFiles()?.toMutableList() ?: mutableListOf()
        files.sortWith(compareBy<File>({ !it.isDirectory }, { it.name.lowercase(Locale.US) }))
        val entries = ArrayList<Map<String, Any?>>(files.size)
        for (file in files) {
            if (!showHidden && file.name.startsWith(".")) continue
            entries.add(entry(file))
        }
        val parentPath = if (dir == root) null else parentOf(relativePath(dir))
        json(
            out, request, 200, linkedMapOf(
                "path" to relativePath(dir),
                "name" to displayName(dir),
                "parent" to parentPath,
                "writable" to (dir.canWrite() && !readOnly),
                "readOnly" to readOnly,
                "entries" to entries,
                "count" to entries.size
            ), keepAlive
        )
    }

    private fun apiRaw(request: HttpRequest, out: OutputStream, keepAlive: Boolean, inline: Boolean) {
        val file = resolve(request.query("path"))
        if (!file.exists() || !file.isFile) throw ApiError(404, "文件不存在")
        sendFile(request, out, file, keepAlive, inline)
    }

    private fun apiText(request: HttpRequest, out: OutputStream, keepAlive: Boolean) {
        val file = resolve(request.query("path"))
        if (!file.isFile) throw ApiError(404, "文件不存在")
        val length = file.length()
        val limit = minOf(length, MAX_TEXT_PREVIEW)
        if (limit > 8 * 1024 * 1024) throw ApiError(413, "文件过大")
        val bytes = ByteArrayOutputStream(limit.toInt().coerceAtLeast(16)).also { bos ->
            FileInputStream(file).use { input ->
                val buf = ByteArray(64 * 1024)
                var remaining = limit
                while (remaining > 0) {
                    val read = input.read(buf, 0, minOf(buf.size.toLong(), remaining).toInt())
                    if (read <= 0) break
                    bos.write(buf, 0, read)
                    remaining -= read
                }
            }
        }.toByteArray()
        if (bytes.take(4096).any { it == 0.toByte() }) throw ApiError(415, "二进制文件无法以文本预览")
        val text = String(bytes, StandardCharsets.UTF_8)
        json(
            out, request, 200, mapOf(
                "content" to text,
                "truncated" to (length > limit),
                "size" to length,
                "path" to relativePath(file)
            ), keepAlive
        )
    }

    private fun apiSpace(request: HttpRequest, out: OutputStream, keepAlive: Boolean) {
        val dir = resolve(request.query("path", "/"))
        json(
            out, request, 200, mapOf(
                "total" to dir.totalSpace,
                "free" to dir.usableSpace,
                "path" to relativePath(dir)
            ), keepAlive
        )
    }

    private fun apiMkdir(request: HttpRequest, body: ByteArray, out: OutputStream, keepAlive: Boolean) {
        requireWritable()
        val data = bodyJson(body)
        val parent = resolve(data["path"]?.toString() ?: "/")
        val name = sanitizeName(data["name"]?.toString())
        if (!parent.isDirectory) throw ApiError(404, "目标文件夹不存在")
        val target = File(parent, name)
        if (target.exists()) throw ApiError(409, "同名文件已存在")
        if (!target.mkdirs()) throw ApiError(500, "无法创建文件夹")
        json(out, request, 200, mapOf("ok" to true, "path" to relativePath(target)), keepAlive)
    }

    private fun apiMkFile(request: HttpRequest, body: ByteArray, out: OutputStream, keepAlive: Boolean) {
        requireWritable()
        val data = bodyJson(body)
        val parent = resolve(data["path"]?.toString() ?: "/")
        val name = sanitizeName(data["name"]?.toString())
        if (!parent.isDirectory) throw ApiError(404, "目标文件夹不存在")
        val target = File(parent, name)
        if (target.exists()) throw ApiError(409, "同名文件已存在")
        target.writeText(data["content"]?.toString() ?: "", StandardCharsets.UTF_8)
        json(out, request, 200, mapOf("ok" to true, "path" to relativePath(target)), keepAlive)
    }

    private fun apiSave(request: HttpRequest, body: ByteArray, out: OutputStream, keepAlive: Boolean) {
        requireWritable()
        val data = bodyJson(body)
        val file = resolve(data["path"]?.toString() ?: throw ApiError(400, "缺少路径"))
        if (!file.isFile) throw ApiError(404, "文件不存在")
        val content = data["content"]?.toString() ?: ""
        file.writeText(content, StandardCharsets.UTF_8)
        json(out, request, 200, mapOf("ok" to true, "size" to file.length()), keepAlive)
    }

    private fun apiRename(request: HttpRequest, body: ByteArray, out: OutputStream, keepAlive: Boolean) {
        requireWritable()
        val data = bodyJson(body)
        val file = resolve(data["path"]?.toString() ?: throw ApiError(400, "缺少路径"))
        if (file == root) throw ApiError(403, "不能重命名根目录")
        if (!file.exists()) throw ApiError(404, "文件不存在")
        val name = sanitizeName(data["name"]?.toString())
        val target = File(file.parentFile, name)
        if (target.exists() && target.canonicalPath != file.canonicalPath) throw ApiError(409, "同名文件已存在")
        if (!file.renameTo(target)) throw ApiError(500, "重命名失败")
        json(out, request, 200, mapOf("ok" to true, "path" to relativePath(target)), keepAlive)
    }

    private fun apiDelete(request: HttpRequest, body: ByteArray, out: OutputStream, keepAlive: Boolean) {
        requireWritable()
        val data = bodyJson(body)
        val paths = (data["paths"] as? List<*>)?.map { it.toString() } ?: emptyList()
        if (paths.isEmpty()) throw ApiError(400, "未选择文件")
        var deleted = 0
        val failed = ArrayList<String>()
        for (p in paths) {
            val file = try {
                resolve(p)
            } catch (e: ApiError) {
                failed.add(p)
                continue
            }
            if (file == root) {
                failed.add(p)
                continue
            }
            if (!file.exists()) {
                failed.add(p)
                continue
            }
            if (deleteRecursive(file)) deleted++ else failed.add(p)
        }
        json(out, request, 200, mapOf("ok" to failed.isEmpty(), "deleted" to deleted, "failed" to failed), keepAlive)
    }

    private fun apiTransfer(request: HttpRequest, body: ByteArray, out: OutputStream, keepAlive: Boolean) {
        requireWritable()
        val data = bodyJson(body)
        val sources = (data["paths"] as? List<*>)?.map { it.toString() } ?: emptyList()
        if (sources.isEmpty()) throw ApiError(400, "未选择文件")
        val dest = resolve(data["dest"]?.toString() ?: "/")
        if (!dest.isDirectory) throw ApiError(404, "目标文件夹不存在")
        val move = data["move"] == true || data["move"]?.toString() == "true"
        val copied = ArrayList<String>()
        val failed = ArrayList<String>()
        for (p in sources) {
            try {
                val src = resolve(p)
                if (!src.exists()) throw ApiError(404, "源文件不存在")
                if (src == root) throw ApiError(403, "不能移动根目录")
                if (dest == src) throw ApiError(409, "源与目标相同")
                if (src.isDirectory && dest.canonicalPath.startsWith(src.canonicalPath + File.separator)) {
                    throw ApiError(409, "不能移动到自身子目录")
                }
                var target = File(dest, src.name)
                if (target.exists()) {
                    val base = src.name.substringBeforeLast('.', src.name)
                    val ext = if (src.name.contains('.')) "." + src.name.substringAfterLast('.') else ""
                    var i = 1
                    while (target.exists() && i < 1000) {
                        target = File(dest, "$base ($i)$ext")
                        i++
                    }
                }
                if (move) {
                    if (!src.renameTo(target)) {
                        copyRecursive(src, target)
                        deleteRecursive(src)
                    }
                } else {
                    copyRecursive(src, target)
                }
                copied.add(relativePath(target))
            } catch (e: ApiError) {
                failed.add(p)
            } catch (e: Exception) {
                failed.add(p)
            }
        }
        json(
            out, request, 200,
            mapOf("ok" to failed.isEmpty(), "paths" to copied, "failed" to failed, "move" to move),
            keepAlive
        )
    }

    private fun apiUpload(request: HttpRequest, input: InputStream, out: OutputStream, keepAlive: Boolean) {
        requireWritable()
        val dir = resolve(request.query("path", "/"))
        if (!dir.isDirectory) throw ApiError(404, "目标文件夹不存在")
        val name = sanitizeName(request.query("name"))
        val target = File(dir, name)
        if (File(dir, name).exists() && request.query("overwrite") != "1") {
            throw ApiError(409, "同名文件已存在")
        }
        val length = request.contentLength
        if (length <= 0) throw ApiError(411, "缺少 Content-Length")
        if (dir.usableSpace in 1 until length) throw ApiError(507, "存储空间不足")
        val temp = File(dir, ".landrop-upload-${UUID.randomUUID()}.part")
        var written = 0L
        try {
            FileOutputStream(temp).use { fos ->
                val buf = ByteArray(128 * 1024)
                var remaining = length
                while (remaining > 0) {
                    val read = input.read(buf, 0, minOf(buf.size.toLong(), remaining).toInt())
                    if (read <= 0) throw IOException("上传中断")
                    fos.write(buf, 0, read)
                    remaining -= read
                    written += read
                }
                fos.fd.sync()
            }
            if (target.exists() && !target.delete()) throw IOException("无法覆盖原文件")
            if (!temp.renameTo(target)) {
                copyFile(temp, target)
                temp.delete()
            }
            json(
                out, request, 200,
                mapOf("ok" to true, "name" to name, "size" to written), keepAlive
            )
        } catch (e: Exception) {
            temp.delete()
            throw ApiError(500, "上传失败：" + (e.message ?: "未知错误"))
        }
    }

    private fun apiZip(request: HttpRequest, out: OutputStream, keepAlive: Boolean) {
        val dir = resolve(request.query("path", "/"))
        if (!dir.isDirectory) throw ApiError(404, "文件夹不存在")
        val zipName = (if (dir == root) "LanDrop" else dir.name) + ".zip"
        val headers = ArrayList<Pair<String, String>>()
        headers.add("Content-Type" to "application/zip")
        headers.add("Content-Disposition" to "attachment; filename=\"${asciiFallback(zipName)}\"; filename*=UTF-8''${encodeRFC5987(zipName)}")
        headers.add("Cache-Control" to "no-store")
        headers.add("Transfer-Encoding" to "chunked")
        headers.add("X-Content-Type-Options" to "nosniff")
        HttpWriter.writeHead(out, 200, headers, keepAlive)
        if (request.isHead) return
        val chunked = ChunkedOutputStream(out)
        try {
            ZipOutputStream(chunked).use { zip ->
                addToZip(zip, dir, if (dir == root) "" else dir.name + "/", 0)
            }
        } finally {
            chunked.finish()
        }
    }

    private fun apiArchive(request: HttpRequest, out: OutputStream, keepAlive: Boolean) {
        val file = resolve(request.query("path"))
        if (!file.isFile) throw ApiError(404, "文件不存在")
        if (file.length() > 2L * 1024 * 1024 * 1024) throw ApiError(413, "压缩包过大")
        val entries = ArrayList<Map<String, Any?>>()
        try {
            ZipFile(file).use { zip ->
                val enumeration = zip.entries()
                var count = 0
                while (enumeration.hasMoreElements() && count < 3000) {
                    val entry = enumeration.nextElement()
                    entries.add(
                        mapOf(
                            "name" to entry.name,
                            "dir" to entry.isDirectory,
                            "size" to entry.size,
                            "mtime" to entry.time
                        )
                    )
                    count++
                }
            }
        } catch (e: Exception) {
            throw ApiError(400, "无法读取压缩包")
        }
        json(
            out, request, 200,
            mapOf("path" to relativePath(file), "entries" to entries, "count" to entries.size),
            keepAlive
        )
    }

    private fun apiExtract(request: HttpRequest, out: OutputStream, keepAlive: Boolean) {
        val file = resolve(request.query("path"))
        if (!file.isFile) throw ApiError(404, "文件不存在")
        val entryName = request.query("entry")
        if (entryName.isEmpty()) throw ApiError(400, "缺少条目")
        val zip = ZipFile(file)
        val entry = zip.getEntry(entryName) ?: run {
            zip.close()
            throw ApiError(404, "条目不存在")
        }
        if (entry.isDirectory) {
            zip.close()
            throw ApiError(400, "不能下载文件夹条目")
        }
        val size = entry.size
        val name = entry.name.substringAfterLast('/')
        val headers = ArrayList<Pair<String, String>>()
        headers.add("Content-Type" to Mime.of(name))
        headers.add("Content-Disposition" to "attachment; filename=\"${asciiFallback(name)}\"; filename*=UTF-8''${encodeRFC5987(name)}")
        headers.add("Cache-Control" to "no-store")
        if (size >= 0) {
            headers.add("Content-Length" to size.toString())
        } else {
            headers.add("Transfer-Encoding" to "chunked")
        }
        HttpWriter.writeHead(out, 200, headers, keepAlive)
        if (request.isHead) {
            zip.close()
            return
        }
        try {
            val entryInput = zip.getInputStream(entry)
            if (size >= 0) {
                entryInput.use { copy(it, out) }
            } else {
                val chunked = ChunkedOutputStream(out)
                try {
                    entryInput.use { copy(it, chunked) }
                } finally {
                    chunked.finish()
                }
            }
        } finally {
            zip.close()
        }
    }

    private fun apiSearch(request: HttpRequest, out: OutputStream, keepAlive: Boolean) {
        val base = resolve(request.query("path", "/"))
        val query = request.query("q").trim()
        if (query.isEmpty()) throw ApiError(400, "请输入搜索关键词")
        val showHidden = request.query("hidden") == "1"
        val needle = query.lowercase(Locale.US)
        val results = ArrayList<Map<String, Any?>>()
        val queue = ArrayDeque<File>()
        queue.add(base)
        var visited = 0
        while (queue.isNotEmpty() && results.size < MAX_SEARCH_RESULTS && visited < MAX_SEARCH_VISITS) {
            val dir = queue.removeFirst()
            val children = dir.listFiles() ?: continue
            for (child in children) {
                visited++
                if (!showHidden && child.name.startsWith(".")) continue
                if (child.name.lowercase(Locale.US).contains(needle)) {
                    results.add(entry(child, includeParent = true))
                    if (results.size >= MAX_SEARCH_RESULTS) break
                }
                if (child.isDirectory && !isSymlink(child)) queue.add(child)
            }
        }
        json(
            out, request, 200,
            mapOf("query" to query, "path" to relativePath(base), "entries" to results, "count" to results.size),
            keepAlive
        )
    }

    // ------------------------------------------------------------ file helpers

    private fun sendFile(request: HttpRequest, out: OutputStream, file: File, keepAlive: Boolean, inline: Boolean) {
        val length = file.length()
        var start = 0L
        var end = length - 1
        var partial = false
        val rangeHeader = request.header("range")
        if (rangeHeader != null && rangeHeader.startsWith("bytes=")) {
            val spec = rangeHeader.removePrefix("bytes=").substringBefore(',').trim()
            val dash = spec.indexOf('-')
            if (dash >= 0) {
                val startText = spec.substring(0, dash).trim()
                val endText = spec.substring(dash + 1).trim()
                if (startText.isEmpty() && endText.isNotEmpty()) {
                    val suffix = endText.toLongOrNull() ?: 0L
                    start = maxOf(0L, length - suffix)
                    end = length - 1
                    partial = true
                } else if (startText.isNotEmpty()) {
                    start = startText.toLongOrNull() ?: 0L
                    end = if (endText.isEmpty()) length - 1 else (endText.toLongOrNull() ?: length - 1)
                    if (end > length - 1) end = length - 1
                    partial = true
                }
            }
            if (start < 0 || start > end || start >= length) {
                HttpWriter.writeHead(
                    out, 416,
                    listOf("Content-Range" to "bytes */$length", "Content-Length" to "0"),
                    keepAlive
                )
                return
            }
        }
        val name = file.name
        val dispositionType = if (inline) "inline" else "attachment"
        val headers = ArrayList<Pair<String, String>>()
        headers.add("Content-Type" to Mime.of(name))
        headers.add("Accept-Ranges" to "bytes")
        headers.add("Content-Length" to (end - start + 1).toString())
        headers.add("Content-Disposition" to "$dispositionType; filename=\"${asciiFallback(name)}\"; filename*=UTF-8''${encodeRFC5987(name)}")
        headers.add("Last-Modified" to formatHttpDate(file.lastModified()))
        headers.add("Cache-Control" to "private, max-age=0")
        headers.add("X-Content-Type-Options" to "nosniff")
        if (partial) headers.add("Content-Range" to "bytes $start-$end/$length")
        HttpWriter.writeHead(out, if (partial) 206 else 200, headers, keepAlive)
        if (request.isHead) return
        FileInputStream(file).use { input ->
            var skipped = 0L
            while (skipped < start) {
                val n = input.skip(start - skipped)
                if (n <= 0) break
                skipped += n
            }
            val buf = ByteArray(128 * 1024)
            var remaining = end - start + 1
            while (remaining > 0) {
                val read = input.read(buf, 0, minOf(buf.size.toLong(), remaining).toInt())
                if (read <= 0) break
                out.write(buf, 0, read)
                remaining -= read
                bytesOut.addAndGet(read.toLong())
            }
        }
    }

    private fun addToZip(zip: ZipOutputStream, file: File, prefix: String, depth: Int) {
        if (depth > 40) return
        if (file.isDirectory) {
            val children = file.listFiles() ?: return
            if (children.isEmpty() && prefix.isNotEmpty()) {
                zip.putNextEntry(ZipEntry(prefix))
                zip.closeEntry()
            }
            for (child in children) {
                if (child.name.startsWith(".landrop-upload-")) continue
                addToZip(zip, child, prefix + child.name + if (child.isDirectory) "/" else "", depth + 1)
            }
        } else {
            if (prefix.isEmpty()) return
            zip.putNextEntry(ZipEntry(prefix).apply {
                time = file.lastModified()
            })
            FileInputStream(file).use { input -> copy(input, zip) }
            zip.closeEntry()
        }
    }

    private fun entry(file: File, includeParent: Boolean = false): Map<String, Any?> {
        val isDir = file.isDirectory
        val map = linkedMapOf<String, Any?>(
            "name" to file.name,
            "path" to relativePath(file),
            "dir" to isDir,
            "size" to if (isDir) 0L else file.length(),
            "mtime" to file.lastModified(),
            "kind" to Mime.kind(file.name, isDir),
            "mime" to if (isDir) "inode/directory" else Mime.of(file.name),
            "writable" to file.canWrite()
        )
        if (includeParent) map["parent"] = relativePath(file.parentFile ?: root)
        return map
    }

    private fun resolve(rawPath: String?): File {
        var p = rawPath ?: "/"
        if (p.length > 4096) throw ApiError(400, "路径过长")
        p = p.replace('\\', '/')
        while (p.startsWith("/")) p = p.substring(1)
        if (p.split('/').any { it == ".." }) throw ApiError(403, "非法路径")
        val candidate = if (p.isEmpty()) root else File(root, p)
        val canonical = try {
            candidate.canonicalFile
        } catch (e: IOException) {
            throw ApiError(400, "非法路径")
        }
        val rootPath = root.path
        if (canonical.path != rootPath && !canonical.path.startsWith(rootPath + File.separator)) {
            throw ApiError(403, "非法路径")
        }
        return canonical
    }

    private fun relativePath(file: File): String {
        if (file.path == root.path) return "/"
        val rel = file.path.removePrefix(root.path).replace('\\', '/')
        return if (rel.startsWith("/")) rel else "/$rel"
    }

    private fun displayName(dir: File): String = if (dir == root) {
        if (root.name == "0" || root.name.isEmpty()) "内部存储" else root.name
    } else {
        dir.name
    }

    private fun parentOf(path: String): String {
        if (path == "/" || path.isEmpty()) return "/"
        val idx = path.lastIndexOf('/')
        return if (idx <= 0) "/" else path.substring(0, idx)
    }

    private fun sanitizeName(raw: String?): String {
        val name = raw?.trim().orEmpty()
        if (name.isEmpty()) throw ApiError(400, "名称不能为空")
        if (name == "." || name == "..") throw ApiError(400, "非法名称")
        if (name.length > 200) throw ApiError(400, "名称过长")
        if (name.any { it == '/' || it == '\\' || it == '\u0000' }) throw ApiError(400, "名称包含非法字符")
        return name
    }

    private fun bodyJson(body: ByteArray): Map<*, *> {
        if (body.isEmpty()) throw ApiError(400, "请求内容为空")
        return try {
            MiniJson.parse(String(body, StandardCharsets.UTF_8)) as? Map<*, *>
                ?: throw ApiError(400, "请求格式错误")
        } catch (e: ApiError) {
            throw e
        } catch (e: Exception) {
            throw ApiError(400, "请求格式错误")
        }
    }

    private fun requireWritable() {
        if (readOnly) throw ApiError(403, "服务器处于只读模式")
    }

    private fun readBody(input: InputStream, length: Long, max: Long): ByteArray {
        if (length > max) throw ApiError(413, "请求内容过大")
        val out = ByteArrayOutputStream(length.toInt().coerceAtLeast(64))
        val buf = ByteArray(64 * 1024)
        var remaining = length
        while (remaining > 0) {
            val read = input.read(buf, 0, minOf(buf.size.toLong(), remaining).toInt())
            if (read <= 0) throw ApiError(400, "请求内容不完整")
            out.write(buf, 0, read)
            remaining -= read
        }
        return out.toByteArray()
    }

    private fun copy(input: InputStream, output: OutputStream) {
        val buf = ByteArray(128 * 1024)
        while (true) {
            val read = input.read(buf)
            if (read <= 0) break
            output.write(buf, 0, read)
        }
    }

    private fun copyFile(src: File, dst: File) {
        FileInputStream(src).use { input ->
            FileOutputStream(dst).use { output -> copy(input, output) }
        }
    }

    private fun copyRecursive(src: File, dst: File) {
        if (src.isDirectory) {
            if (!dst.exists() && !dst.mkdirs()) throw IOException("无法创建目录")
            val children = src.listFiles() ?: return
            for (child in children) {
                if (child.name.startsWith(".landrop-upload-")) continue
                copyRecursive(child, File(dst, child.name))
            }
        } else {
            dst.parentFile?.mkdirs()
            copyFile(src, dst)
        }
    }

    private fun deleteRecursive(file: File): Boolean {
        if (file.isDirectory && !isSymlink(file)) {
            val children = file.listFiles()
            if (children != null) {
                for (child in children) {
                    if (!deleteRecursive(child)) return false
                }
            }
        }
        return file.delete()
    }

    private fun isSymlink(file: File): Boolean = try {
        val path = file.toPath()
        java.nio.file.Files.isSymbolicLink(path)
    } catch (e: Exception) {
        false
    }

    private fun isAuthed(request: HttpRequest): Boolean {
        // 1) API 令牌：DSH 插件 / MCP / 脚本使用
        val headerToken = request.header("x-landrop-token")
        val queryToken = request.query("token").takeIf { it.isNotBlank() }
        val given = headerToken ?: queryToken
        if (!given.isNullOrBlank() && constantEquals(given, Prefs.apiToken)) {
            // 关闭「允许远程 API」后，令牌不再生效，只保留浏览器 Cookie 会话
            return Prefs.allowRemoteApi
        }
        // 2) 未设置密码时直接放行
        if (password.isNullOrEmpty()) return true
        val token = request.cookie(SESSION_COOKIE) ?: return false
        val expiry = sessions[token] ?: return false
        if (expiry < System.currentTimeMillis()) {
            sessions.remove(token)
            return false
        }
        return true
    }

    private fun constantEquals(a: String, b: String): Boolean {
        val x = a.toByteArray(StandardCharsets.UTF_8)
        val y = b.toByteArray(StandardCharsets.UTF_8)
        if (x.size != y.size) return false
        var diff = 0
        for (i in x.indices) diff = diff or (x[i].toInt() xor y[i].toInt())
        return diff == 0
    }

    private fun json(
        out: OutputStream,
        request: HttpRequest,
        code: Int,
        value: Any?,
        keepAlive: Boolean
    ) {
        val payload = MiniJson.write(value).toByteArray(StandardCharsets.UTF_8)
        HttpWriter.send(
            out, code, "application/json; charset=utf-8", payload,
            listOf("Cache-Control" to "no-store"), keepAlive, request.isHead
        )
    }

    private fun formatHttpDate(millis: Long): String =
        DateTimeFormatter.RFC_1123_DATE_TIME.format(Instant.ofEpochMilli(millis).atZone(ZoneOffset.UTC))

    private fun encodeRFC5987(value: String): String {
        val sb = StringBuilder()
        for (byte in value.toByteArray(StandardCharsets.UTF_8)) {
            val b = byte.toInt() and 0xFF
            if (b in 0x30..0x39 || b in 0x41..0x5A || b in 0x61..0x7A || b == 0x2D || b == 0x2E || b == 0x5F || b == 0x7E) {
                sb.append(b.toChar())
            } else {
                sb.append('%').append(String.format("%02X", b))
            }
        }
        return sb.toString()
    }

    private fun asciiFallback(name: String): String =
        name.map { if (it.code in 32..126 && it != '"' && it != '\\') it else '_' }.joinToString("")
}
