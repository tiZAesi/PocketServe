package com.tizaesi.landropserver.term

import java.io.ByteArrayOutputStream
import java.util.concurrent.atomic.AtomicBoolean

/**
 * 一个 PTY 会话：master fd + 读线程。写入即发送到 shell。
 */
class PtySession(
    private val shell: String,
    private val cwd: String?,
    private val env: Array<String>,
    var rows: Int = 24,
    var cols: Int = 80
) {

    @Volatile
    private var fd: Int = -1
    private val running = AtomicBoolean(false)
    private var reader: Thread? = null

    val isRunning: Boolean get() = running.get()

    fun start(onOutput: (ByteArray, Int) -> Unit, onExit: () -> Unit): Boolean {
        if (!Pty.available) return false
        val handle = try {
            Pty.nativeOpen(shell, cwd, env, rows, cols)
        } catch (t: Throwable) {
            -1
        }
        if (handle < 0) return false
        fd = handle
        running.set(true)
        reader = Thread {
            val buffer = ByteArray(8192)
            try {
                while (running.get()) {
                    val n = try {
                        Pty.nativeRead(handle, buffer)
                    } catch (t: Throwable) {
                        -1
                    }
                    if (n <= 0) break
                    onOutput(buffer.copyOf(n), n)
                }
            } catch (_: Throwable) {
            } finally {
                running.set(false)
                if (fd >= 0) {
                    try {
                        Pty.nativeClose(handle)
                    } catch (_: Throwable) {
                    }
                    fd = -1
                }
                onExit()
            }
        }.apply {
            name = "posix-pty-reader"
            isDaemon = true
            start()
        }
        return true
    }

    fun write(text: String) {
        write(text.toByteArray(Charsets.UTF_8))
    }

    fun write(bytes: ByteArray) {
        val handle = fd
        if (handle < 0 || bytes.isEmpty()) return
        try {
            Pty.nativeWrite(handle, bytes, 0, bytes.size)
        } catch (_: Throwable) {
        }
    }

    fun resize(newRows: Int, newCols: Int) {
        rows = newRows.coerceIn(8, 200)
        cols = newCols.coerceIn(20, 400)
        val handle = fd
        if (handle < 0) return
        try {
            Pty.nativeResize(handle, rows, cols)
        } catch (_: Throwable) {
        }
    }

    fun interrupt() {
        val handle = fd
        if (handle < 0) return
        try {
            Pty.nativeSignal(handle, Pty.SIGINT)
        } catch (_: Throwable) {
        }
    }

    fun close() {
        running.set(false)
        val handle = fd
        fd = -1
        if (handle >= 0) {
            try {
                Pty.nativeSignal(handle, Pty.SIGHUP)
                Pty.nativeClose(handle)
            } catch (_: Throwable) {
            }
        }
    }

    /**
     * 给 Agent 用：在同一个终端里执行命令并收集输出。
     * 通过追加 `echo __PS_DONE__$?` 判断结束，最长等待 [timeoutMs]。
     */
    fun runAndCapture(command: String, timeoutMs: Int = 60_000): String {
        val out = ByteArrayOutputStream()
        val lock = Object()
        val done = AtomicBoolean(false)
        var markerSeen = false

        // 临时接管输出：把读线程的数据也写进 buffer
        collector = { bytes, _ ->
            synchronized(out) { out.write(bytes) }
            synchronized(lock) {
                if (!markerSeen && String(out.toByteArray(), Charsets.UTF_8).contains(MARKER)) {
                    markerSeen = true
                    lock.notifyAll()
                }
            }
        }
        try {
            write("$command\necho $MARKER\$?\n")
            val deadline = System.currentTimeMillis() + timeoutMs
            synchronized(lock) {
                while (!markerSeen && System.currentTimeMillis() < deadline) {
                    lock.wait(200)
                }
            }
        } catch (_: InterruptedException) {
        } finally {
            collector = null
        }
        val text = synchronized(out) { String(out.toByteArray(), Charsets.UTF_8) }
        // 去掉命令回显与标记行
        val lines = text.lines().filterNot { it.contains(MARKER) }
        return lines.joinToString("\n").trim()
    }

    companion object {
        const val MARKER = "__PS_DONE__"
    }

    /** 当前输出收集器（Agent 执行时临时设置）。 */
    @Volatile
    var collector: ((ByteArray, Int) -> Unit)? = null
}
