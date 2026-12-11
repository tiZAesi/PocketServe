package com.tizaesi.landropserver

import android.content.Context
import java.io.File
import java.net.HttpURLConnection
import java.net.URL
import java.util.concurrent.TimeUnit

/**
 * DeepSeek Harness（DSH）的安装与启动。
 *
 * 手机上跑 DSH 需要 Node.js（≥20）。应用自身不带 Node，所以优先借用 Termux：
 * Termux 里有真 pty、能装 nodejs-lts，`npm i -g @deepseek-ai/dsh` 之后
 * `dsh web --port <port> --no-open` 就会在 127.0.0.1 起一个网页版 Agent。
 *
 * 如果应用自己的 PATH 里已经有 node + npm（例如把静态 node 放进了共享目录的
 * `.landrop/bin`），也可以直接在应用内终端执行安装，不依赖 Termux。
 */
object DshManager {

    const val DEFAULT_PORT = 34397
    const val PACKAGE = "@deepseek-ai/dsh"

    /** Termux 里的安装指令（一次性）。 */
    fun installCommand(): String =
        "pkg update -y && pkg install -y nodejs-lts && npm install -g $PACKAGE && echo DSH_INSTALL_OK"

    /** Termux / 应用内的启动指令。 */
    fun startCommand(port: Int = Prefs.dshPort): String =
        "dsh web --port $port --no-open"

    fun webUrl(): String = "http://127.0.0.1:${Prefs.dshPort}/"

    /** 应用内是否有可用的 node + npm（Termux 之外的路径）。 */
    fun hasLocalNode(): Boolean {
        val node = com.tizaesi.landropserver.server.Runtimes.pathOf("node") ?: return false
        val npm = File(File(node).parentFile, "npm")
        return npm.exists() || whichNpm() != null
    }

    private fun whichNpm(): String? {
        val dirs = listOf("/system/bin", "/system/xbin") +
            com.tizaesi.landropserver.server.Terminal.extraBinDirs()
        dirs.forEach { dir ->
            val f = File(dir, "npm")
            if (f.exists() && f.canExecute()) return f.absolutePath
        }
        return null
    }

    /** Termux 是否可用。 */
    fun hasTermux(context: Context): Boolean = TermuxBridge.isInstalled(context)

    /**
     * 安装：优先 Termux（真 pty + 包管理），否则尝试应用内 npm。
     * 返回实际使用的通道，null 表示两条路都不可用。
     */
    fun install(context: Context): String? {
        if (hasTermux(context)) {
            return if (TermuxBridge.run(context, installCommand(), null, background = false)) "termux" else null
        }
        if (hasLocalNode()) {
            val result = com.tizaesi.landropserver.server.Terminal.exec(
                "npm install -g $PACKAGE", null, 600_000
            )
            return if (result.code == 0) "local" else null
        }
        return null
    }

    fun start(context: Context): String? {
        if (hasTermux(context)) {
            return if (TermuxBridge.run(context, startCommand(), null, background = true)) "termux" else null
        }
        if (hasLocalNode()) {
            com.tizaesi.landropserver.server.Terminal.exec(
                "nohup ${startCommand()} > /dev/null 2>&1 &", null, 5_000
            )
            return "local"
        }
        return null
    }

    /** 探测页面是否已经起来（给 UI 做状态提示用）。 */
    fun probe(timeoutMs: Int = 1200): Boolean = try {
        val connection = URL(webUrl()).openConnection() as HttpURLConnection
        connection.connectTimeout = timeoutMs
        connection.readTimeout = timeoutMs
        connection.requestMethod = "GET"
        val code = connection.responseCode
        connection.disconnect()
        code in 200..399
    } catch (_: Exception) {
        false
    }

    /** 等待 DSH 起来（安装后第一次启动会慢一些）。 */
    fun waitUntilReady(timeoutMs: Int = 20_000): Boolean {
        val deadline = System.currentTimeMillis() + timeoutMs
        while (System.currentTimeMillis() < deadline) {
            if (probe()) return true
            try {
                TimeUnit.MILLISECONDS.sleep(700)
            } catch (_: InterruptedException) {
                return false
            }
        }
        return false
    }
}
