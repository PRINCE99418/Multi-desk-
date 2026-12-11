package com.multichat.deck.root

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.PowerManager
import android.provider.Settings
import com.topjohnwu.superuser.Shell
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

data class ShellCommandResult(
    val ok: Boolean,
    val stdout: String,
    val stderr: String
)

object RootShellHelper {

    suspend fun isRootGranted(): Boolean = withContext(Dispatchers.IO) {
        runCatching {
            Shell.getShell().isRoot
        }.getOrDefault(false)
    }

    suspend fun runSu(command: String): ShellCommandResult = withContext(Dispatchers.IO) {
        runCatching {
            val result = Shell.cmd(command).exec()
            ShellCommandResult(
                ok = result.isSuccess,
                stdout = result.out.joinToString("\n").trim(),
                stderr = result.err.joinToString("\n").trim()
            )
        }.getOrElse { err ->
            ShellCommandResult(ok = false, stdout = "", stderr = err.message ?: "su failed")
        }
    }

    suspend fun isRestrictedSettingsAllowed(): Boolean {
        val res = runSu("appops get com.multichat.deck ACCESS_RESTRICTED_SETTINGS")
        return res.ok && res.stdout.contains("allow", ignoreCase = true)
    }

    suspend fun allowRestrictedSettings(): ShellCommandResult {
        return runSu("appops set com.multichat.deck ACCESS_RESTRICTED_SETTINGS allow")
    }

    fun isBatteryOptimizationDisabled(context: Context): Boolean {
        val pm = context.getSystemService(Context.POWER_SERVICE) as? PowerManager ?: return false
        return pm.isIgnoringBatteryOptimizations(context.packageName)
    }

    suspend fun disableBatteryOptimizationViaRoot(context: Context): ShellCommandResult {
        return runSu("dumpsys deviceidle whitelist +${context.packageName}")
    }

    suspend fun checkMiuiAutostartStatus(context: Context): ShellCommandResult {
        val res = runSu("appops get ${context.packageName} 10008")
        return if (res.ok) res else ShellCommandResult(false, "", "MIUI autostart op check requires root")
    }

    suspend fun enableMiuiAutostartViaRoot(context: Context): ShellCommandResult {
        return runSu("appops set ${context.packageName} 10008 allow")
    }

    suspend fun getProcessPid(pkg: String): String? {
        val res = runSu("pidof $pkg")
        return res.stdout.trim().takeIf { res.ok && it.isNotEmpty() }
    }

    suspend fun isBridgeSocketListeningInKernel(socketName: String): Boolean {
        val res = runSu("grep -q '@$socketName' /proc/net/unix && echo 1 || true")
        return res.ok && res.stdout.contains("1")
    }

    suspend fun testMiuiFreeformSupport(): String = withContext(Dispatchers.IO) {
        val sb = StringBuilder()
        val rootOk = isRootGranted()
        sb.appendLine("Root granted: $rootOk")
        if (!rootOk) {
            sb.appendLine("Cannot probe MIUI freeform policy without root.")
            return@withContext sb.toString()
        }
        val freeformProp = runSu("settings get global enable_freeform_support")
        sb.appendLine("enable_freeform_support = ${freeformProp.stdout.ifBlank { "null" }}")
        val miuiFreeform = runSu("getprop ro.miui.ui.version.name")
        sb.appendLine("MIUI version = ${miuiFreeform.stdout.ifBlank { "non-MIUI / unknown" }}")
        val tasks = runSu("dumpsys activity activities | grep -E 'Task\\{|windowingMode' | head -n 12")
        sb.appendLine("Active windowing modes:")
        sb.appendLine(tasks.stdout.ifBlank { "(none reported)" })
        sb.toString().trim()
    }

    suspend fun launchFloatingWhatsAppWindow(
        context: Context,
        pkg: String,
        chatJid: String,
        slotIndex: Int,
        totalSlots: Int
    ): ShellCommandResult = withContext(Dispatchers.IO) {
        val metrics = context.resources.displayMetrics
        val w = metrics.widthPixels
        val h = metrics.heightPixels
        val safeSlots = totalSlots.coerceIn(2, 4)
        val idx = (slotIndex - 1).coerceIn(0, safeSlots - 1)

        val (left, top, right, bottom) = when (safeSlots) {
            2 -> {
                val topY = if (idx == 0) (h * 0.08).toInt() else (h * 0.50).toInt()
                val botY = if (idx == 0) (h * 0.48).toInt() else (h * 0.90).toInt()
                listOf((w * 0.05).toInt(), topY, (w * 0.95).toInt(), botY)
            }
            3 -> {
                val band = (h * 0.82 / 3).toInt()
                val topY = (h * 0.08).toInt() + idx * band
                listOf((w * 0.05).toInt(), topY, (w * 0.95).toInt(), topY + band - 16)
            }
            else -> {
                val col = idx % 2
                val row = idx / 2
                val l = if (col == 0) (w * 0.03).toInt() else (w * 0.51).toInt()
                val r = if (col == 0) (w * 0.49).toInt() else (w * 0.97).toInt()
                val t = if (row == 0) (h * 0.08).toInt() else (h * 0.50).toInt()
                val b = if (row == 0) (h * 0.48).toInt() else (h * 0.90).toInt()
                listOf(l, t, r, b)
            }
        }

        val phone = chatJid.substringBefore("@").filter { it.isDigit() }
        val launchCmd = if (!chatJid.endsWith("@g.us") && phone.isNotEmpty()) {
            "am start --windowingMode 5 -a android.intent.action.VIEW -d \"https://api.whatsapp.com/send?phone=$phone\" -p $pkg"
        } else {
            "am start --windowingMode 5 -n $pkg/com.whatsapp.HomeActivity"
        }
        val startRes = runSu(launchCmd)
        if (!startRes.ok) return@withContext startRes

        // Attempt to resize top task for the package
        val taskProbe = runSu("dumpsys activity tasks | grep -E 'taskId|realActivity=$pkg' | tail -n 4")
        val taskIdRegex = Regex("taskId=(\\d+)")
        val taskId = taskProbe.stdout.lines()
            .firstOrNull { it.contains("taskId=") }
            ?.let { taskIdRegex.find(it)?.groupValues?.getOrNull(1) }

        if (taskId != null) {
            runSu("am task resize $taskId $left $top $right $bottom")
        }
        startRes
    }

    fun openStandardWhatsAppChat(context: Context, pkg: String, chatJid: String): Boolean {
        return runCatching {
            val phone = chatJid.substringBefore("@").filter { it.isDigit() }
            val intent = if (!chatJid.endsWith("@g.us") && phone.isNotEmpty()) {
                Intent(Intent.ACTION_VIEW, Uri.parse("https://api.whatsapp.com/send?phone=$phone")).apply {
                    setPackage(pkg)
                    addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                }
            } else {
                context.packageManager.getLaunchIntentForPackage(pkg)?.apply {
                    addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                } ?: return false
            }
            context.startActivity(intent)
            true
        }.getOrDefault(false)
    }

    fun openMiuiAutostartIntent(context: Context): Boolean {
        val candidates = listOf(
            Intent().setClassName(
                "com.miui.securitycenter",
                "com.miui.permcenter.autostart.AutoStartManagementActivity"
            ),
            Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:${context.packageName}"))
        )
        for (intent in candidates) {
            intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            val ok = runCatching {
                context.startActivity(intent)
                true
            }.getOrDefault(false)
            if (ok) return true
        }
        return false
    }
}
