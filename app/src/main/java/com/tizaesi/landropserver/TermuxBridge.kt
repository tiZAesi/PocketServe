package com.tizaesi.landropserver

import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri

/**
 * Termux 桥接：把命令交给 Termux 执行。
 *
 * Android 上没有 pty，应用内终端无法运行 vim / top / ssh 这类需要 TTY 的程序。
 * Termux 自带真 pty，因此这里用它的 RUN_COMMAND 服务把命令转过去，
 * 用户在 Termux 里得到完整的交互式终端。
 *
 * 使用前提（Termux 侧一次性设置）：
 *   1. 安装 Termux（F-Droid 或 GitHub 版本，Play 版已停止更新）
 *   2. 在 Termux 里执行：echo "allow-external-apps=true" >> ~/.termux/termux.properties
 *   3. 重启 Termux
 */
object TermuxBridge {

    const val PACKAGE = "com.termux"
    private const val RUN_COMMAND_SERVICE = "com.termux.app.RunCommandService"
    private const val ACTION_RUN_COMMAND = "com.termux.RUN_COMMAND"
    private const val BASH = "/data/data/com.termux/files/usr/bin/bash"

    fun isInstalled(context: Context): Boolean = try {
        context.packageManager.getPackageInfo(PACKAGE, 0)
        true
    } catch (_: PackageManager.NameNotFoundException) {
        false
    }

    /**
     * 在 Termux 里执行命令。[background] 为 false 时会切到 Termux 前台会话。
     * 返回 false 表示 Termux 未安装或拒绝调用。
     */
    fun run(context: Context, command: String, workdir: String?, background: Boolean = false): Boolean {
        if (!isInstalled(context)) return false
        val intent = Intent().apply {
            setClassName(PACKAGE, RUN_COMMAND_SERVICE)
            action = ACTION_RUN_COMMAND
            putExtra("com.termux.RUN_COMMAND_PATH", BASH)
            putExtra(
                "com.termux.RUN_COMMAND_ARGUMENTS",
                arrayOf("-c", command)
            )
            if (!workdir.isNullOrBlank()) {
                putExtra("com.termux.RUN_COMMAND_WORKDIR", workdir)
            }
            putExtra("com.termux.RUN_COMMAND_BACKGROUND", background)
            putExtra("com.termux.RUN_COMMAND_SESSION_ACTION", "0")
        }
        return try {
            context.startService(intent)
            true
        } catch (_: Exception) {
            false
        }
    }

    /** 直接打开 Termux 主界面。 */
    fun open(context: Context): Boolean = try {
        val intent = context.packageManager.getLaunchIntentForPackage(PACKAGE)
        if (intent == null) {
            false
        } else {
            intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            context.startActivity(intent)
            true
        }
    } catch (_: Exception) {
        false
    }

    /** 未安装时引导去 F-Droid 安装。 */
    fun openInstallPage(context: Context): Boolean = try {
        context.startActivity(
            Intent(
                Intent.ACTION_VIEW,
                Uri.parse("https://f-droid.org/packages/com.termux/")
            ).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        )
        true
    } catch (_: Exception) {
        false
    }
}
