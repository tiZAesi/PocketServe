package com.tizaesi.landropserver.server

import com.tizaesi.landropserver.Prefs
import java.io.File
import java.io.InputStream
import java.util.Collections
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit

/**
 * 内置终端。
 *
 * Android 上没有可用的 pty，所以这里采用「逐条命令 + 流式输出」模型：
 * 每条命令交给 `/system/bin/sh -c` 执行，服务端保存 cwd 与自定义环境变量，
 * 支持管道、重定向、&& 等 shell 语法，输出通过回调实时推送（WebSocket）。
 */
object Terminal {

    const val MAX_STREAM = 512 * 1024
    private const val DEFAULT_TIMEOUT = 30_000

    class ExecResult(
        val code: Int,
        val stdout: String,
        val stderr: String,
        val ms: Long,
        val cwd: String,
        val truncated: Boolean,
        val timedOut: Boolean
    )

    @Volatile
    var cwd: String = "/"
        private set

    private val customEnv = ConcurrentHashMap<String, String>()

    private val BUILTINS = listOf(
        "cd", "pwd", "export", "env", "clear", "help", "ls", "ll", "cd ..", "cat", "cp", "mv",
        "rm", "mkdir", "touch", "find", "grep", "ps", "df", "du", "ip", "ping", "getprop",
        "pm", "am", "dumpsys", "logcat", "curl", "unzip", "chmod", "echo", "date", "whoami"
    )
    private val historyList = Collections.synchronizedList(ArrayList<String>())

    @Volatile
    private var current: Process? = null

    @Volatile
    private var cancelled = false

    @Volatile
    private var homeDir: String = "/"

    fun init(rootDir: File) {
        homeDir = rootDir.absolutePath
        if (cwd == "/" || !File(cwd).isDirectory) {
            cwd = if (rootDir.isDirectory && rootDir.canRead()) rootDir.absolutePath else "/"
        }
    }

    fun shellPath(): String {
        val candidates = listOf("/system/bin/sh", "/vendor/bin/sh", "/bin/sh")
        return candidates.firstOrNull { File(it).canExecute() } ?: "/system/bin/sh"
    }

    fun setCwd(path: String): String {
        val target = resolvePath(path)
        if (!target.isDirectory) throw IllegalArgumentException("目录不存在：$path")
        if (!target.canRead()) throw IllegalArgumentException("没有权限访问：$path")
        cwd = target.absolutePath
        return cwd
    }

    fun resetCwd() {
        cwd = homeDir
    }

    fun history(): List<String> = synchronized(historyList) { ArrayList(historyList) }

    /**
     * 命令补全：内置命令 + 当前目录文件名 + PATH 里的可执行文件。
     * 返回最多 40 条候选（按前缀过滤）。
     */
    fun complete(input: String): List<String> {
        val text = input
        val word = text.substringAfterLast(' ').trim()
        val dirPart = if (text.contains(' ')) text.substringBeforeLast(' ').trimEnd() + " " else ""
        val results = LinkedHashSet<String>()
        if (!text.contains(' ')) {
            BUILTINS.filter { it.startsWith(word) }.forEach { results.add(it) }
            pathBinaries().filter { it.startsWith(word) }.forEach { results.add(it) }
        }
        val filePrefix = word.substringAfterLast('/')
        val baseDir = when {
            word.startsWith("/") -> File(word.substringBeforeLast('/', "/").ifEmpty { "/" })
            word.contains('/') -> File(cwd, word.substringBeforeLast('/'))
            else -> File(cwd)
        }
        baseDir.listFiles()?.filter { it.name.startsWith(filePrefix) }?.sortedBy { it.name }?.take(30)?.forEach {
            val prefixPath = word.substringBeforeLast('/', "").let { if (it.isEmpty()) "" else "$it/" }
            val suffix = if (it.isDirectory) "/" else ""
            results.add(dirPart + prefixPath + it.name + suffix)
        }
        return results.take(40)
    }

    private fun pathBinaries(): List<String> {
        val names = LinkedHashSet<String>()
        searchPath().split(':').forEach { dir ->
            File(dir).listFiles()?.forEach { if (it.canExecute() && !it.isDirectory) names.add(it.name) }
        }
        return names.sorted()
    }

    fun clearHistory() {
        historyList.clear()
        try {
            Prefs.saveTerminalHistory(emptyList())
        } catch (_: Throwable) {
        }
    }

    /** 从本地配置恢复历史（进程重启后可用）。 */
    fun loadHistory() {
        try {
            val saved = Prefs.terminalHistory()
            if (saved.isNotEmpty()) {
                synchronized(historyList) {
                    historyList.clear()
                    historyList.addAll(saved)
                }
            }
        } catch (_: Throwable) {
        }
    }

    private fun persistHistory() {
        try {
            Prefs.saveTerminalHistory(history())
        } catch (_: Throwable) {
        }
    }

    fun envMap(): Map<String, String> = buildMap {
        put("HOME", homeDir)
        put("PWD", cwd)
        put("PATH", searchPath())
        put("TMPDIR", System.getProperty("java.io.tmpdir") ?: "/data/local/tmp")
        putAll(customEnv)
    }

    fun searchPath(): String {
        val candidates = mutableListOf(
            "/system/bin", "/system/xbin", "/vendor/bin", "/data/local/tmp"
        )
        candidates.add("/data/data/com.termux/files/usr/bin")
        candidates.add(File(homeDir, ".landrop/bin").absolutePath)
        return candidates.joinToString(":")
    }

    /** 供运行环境探测复用的 PATH。 */
    fun extraBinDirs(): List<String> = listOf(
        "/data/data/com.termux/files/usr/bin",
        "/data/data/com.termux/files/usr/local/bin",
        File(homeDir, ".landrop/bin").absolutePath
    )

    fun cancel() {
        cancelled = true
        val p = current
        if (p != null) {
            ProcessUtil.destroyTree(p)
        }
    }

    /**
     * 执行一条命令。[onOutput] 参数为 (是否 stderr, 文本片段)，用于实时推送。
     */
    private val execLock = Any()

    /** 串行执行：保证 cwd 语义正确，也避免多个入口同时抢占同一个 shell。 */
    fun exec(
        command: String,
        cwdOverride: String? = null,
        timeoutMs: Int = DEFAULT_TIMEOUT,
        onOutput: ((Boolean, String) -> Unit)? = null
    ): ExecResult = synchronized(execLock) {
        execLocked(command, cwdOverride, timeoutMs, onOutput)
    }

    private fun execLocked(
        command: String,
        cwdOverride: String? = null,
        timeoutMs: Int = DEFAULT_TIMEOUT,
        onOutput: ((Boolean, String) -> Unit)? = null
    ): ExecResult {
        val raw = command.trim()
        if (raw.isEmpty()) {
            return ExecResult(0, "", "", 0, cwd, false, false)
        }
        val started = System.currentTimeMillis()

        // shell 内建命令：由服务端处理，避免子进程里 cd 不生效
        when {
            raw == "clear" || raw == "cls" -> return ExecResult(0, "", "", 0, cwd, false, false)
            raw.startsWith("cd ") || raw == "cd" -> {
                val target = raw.removePrefix("cd").trim().ifEmpty { homeDir }
                return try {
                    setCwd(target)
                    ExecResult(0, "", "", System.currentTimeMillis() - started, cwd, false, false)
                } catch (e: Exception) {
                    ExecResult(1, "", e.message ?: "cd 失败", System.currentTimeMillis() - started, cwd, false, false)
                }
            }
            raw.startsWith("export ") -> {
                val assign = raw.removePrefix("export").trim()
                val idx = assign.indexOf('=')
                return if (idx > 0) {
                    customEnv[assign.substring(0, idx).trim()] = assign.substring(idx + 1).trim()
                    ExecResult(0, "", "", System.currentTimeMillis() - started, cwd, false, false)
                } else {
                    ExecResult(1, "", "用法：export KEY=VALUE", System.currentTimeMillis() - started, cwd, false, false)
                }
            }
            raw == "env" -> {
                val text = envMap().entries.joinToString("\n") { "${it.key}=${it.value}" } + "\n"
                onOutput?.invoke(false, text)
                return ExecResult(0, text, "", System.currentTimeMillis() - started, cwd, false, false)
            }
        }

        val workDir = try {
            val dir = if (cwdOverride != null) resolvePath(cwdOverride) else File(cwd)
            when {
                dir.isDirectory && dir.canRead() -> dir
                // 没有存储权限时共享目录不可读，退回应用目录，最后退回根
                File(homeDir).isDirectory && File(homeDir).canRead() -> File(homeDir)
                else -> File("/")
            }
        } catch (_: Exception) {
            File("/")
        }

        if (historyList.size > 200) historyList.removeAt(0)
        historyList.add(raw)
        if (historyList.size % 5 == 0) persistHistory()

        val outBuffer = StringBuilder()
        val errBuffer = StringBuilder()
        var truncated = false
        var timedOut = false

        val process = try {
            val builder = ProcessBuilder(shellPath(), "-c", raw)
            builder.directory(workDir)
            builder.environment().putAll(envMap())
            builder.redirectErrorStream(false)
            builder.start()
        } catch (e: Exception) {
            val message = "无法启动 shell：${e.message}"
            onOutput?.invoke(true, message)
            return ExecResult(-1, "", message, System.currentTimeMillis() - started, cwd, false, false)
        }

        cancelled = false
        current = process

        val pump = { input: InputStream, isErr: Boolean, sink: StringBuilder ->
            Thread {
                val buf = ByteArray(8 * 1024)
                try {
                    while (true) {
                        val n = input.read(buf)
                        if (n <= 0) break
                        val text = String(buf, 0, n, Charsets.UTF_8)
                        synchronized(sink) {
                            if (sink.length < MAX_STREAM) {
                                val room = MAX_STREAM - sink.length
                                sink.append(if (text.length <= room) text else text.substring(0, room))
                            } else {
                                truncated = true
                            }
                        }
                        onOutput?.invoke(isErr, text)
                    }
                } catch (_: Exception) {
                }
            }.apply { isDaemon = true; start() }
        }

        val t1 = pump(process.inputStream, false, outBuffer)
        val t2 = pump(process.errorStream, true, errBuffer)

        try {
            val finished = process.waitFor(timeoutMs.toLong(), TimeUnit.MILLISECONDS)
            if (!finished) {
                timedOut = true
                ProcessUtil.destroyTree(process)
                process.waitFor(1500, TimeUnit.MILLISECONDS)
            }
        } catch (_: InterruptedException) {
        } finally {
            current = null
        }

        t1.join(500)
        t2.join(500)

        val code = try {
            process.exitValue()
        } catch (_: Exception) {
            -1
        }
        val wasCancelled = cancelled
        val finalCode = if (timedOut) -1 else if (wasCancelled) 130 else code
        val finalOut = synchronized(outBuffer) { outBuffer.toString() }
        val finalErr = synchronized(errBuffer) { errBuffer.toString() }
        if (timedOut) onOutput?.invoke(true, "\n命令超时（${timeoutMs / 1000}s），已终止\n")
        if (wasCancelled && !timedOut) onOutput?.invoke(true, "\n已取消\n")
        return ExecResult(
            finalCode, finalOut, finalErr,
            System.currentTimeMillis() - started, cwd, truncated, timedOut
        )
    }

    fun resolvePath(path: String): File {
        val trimmed = path.trim().ifEmpty { homeDir }
        val candidate = if (trimmed.startsWith("/")) File(trimmed) else File(cwd, trimmed)
        return try {
            candidate.canonicalFile
        } catch (e: Exception) {
            candidate.absoluteFile
        }
    }
}
