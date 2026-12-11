package com.tizaesi.landropserver.term

/**
 * 当前活跃的 PTY 会话。Agent 的 term_exec 会优先在用户看得见的终端里执行，
 * 没有活跃会话时再退回逐条命令模式。
 */
object PtyBridge {

    @Volatile
    var session: PtySession? = null
        private set

    fun attach(newSession: PtySession?) {
        session = newSession
    }

    fun capture(command: String, timeoutMs: Int): String? {
        val current = session ?: return null
        if (!current.isRunning) return null
        return try {
            current.runAndCapture(command, timeoutMs)
        } catch (t: Throwable) {
            null
        }
    }
}
