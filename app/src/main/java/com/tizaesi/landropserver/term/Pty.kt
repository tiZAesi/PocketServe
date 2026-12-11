package com.tizaesi.landropserver.term

/**
 * JNI 绑定：应用内真 PTY（libpty.so）。
 * 设备不支持（非 arm64 或加载失败）时 [available] 为 false，调用方应退回逐条命令模式。
 */
object Pty {

    val available: Boolean by lazy {
        try {
            System.loadLibrary("pty")
            true
        } catch (t: Throwable) {
            false
        }
    }

    @JvmStatic external fun nativeOpen(
        shell: String,
        cwd: String?,
        env: Array<String>,
        rows: Int,
        cols: Int
    ): Int

    @JvmStatic external fun nativeRead(fd: Int, buffer: ByteArray): Int
    @JvmStatic external fun nativeWrite(fd: Int, data: ByteArray, offset: Int, length: Int): Int
    @JvmStatic external fun nativeResize(fd: Int, rows: Int, cols: Int): Int
    @JvmStatic external fun nativeClose(fd: Int)
    @JvmStatic external fun nativeSignal(fd: Int, sig: Int): Int

    const val SIGHUP = 1
    const val SIGINT = 2
    const val SIGTERM = 15
}
