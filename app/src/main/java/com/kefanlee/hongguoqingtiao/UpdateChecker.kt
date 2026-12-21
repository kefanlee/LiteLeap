package com.kefanlee.hongguoqingtiao

import android.Manifest
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Typeface
import android.net.Uri
import android.os.Build
import android.provider.Settings
import android.text.SpannableStringBuilder
import android.text.Spanned
import android.text.style.StyleSpan
import android.widget.Button
import android.widget.TextView
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.core.app.NotificationCompat
import androidx.core.content.ContextCompat
import androidx.core.content.FileProvider
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.withResumed
import com.google.android.material.bottomsheet.BottomSheetBehavior
import com.google.android.material.bottomsheet.BottomSheetDialog
import com.google.android.material.materialswitch.MaterialSwitch
import com.google.android.material.progressindicator.LinearProgressIndicator
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File

/** Automatic checks run in the foreground or lazily in the service. Manual checks always bypass reminder limits. */
internal class UpdateReminders(context: Context) {
    private val prefs = context.getSharedPreferences("update_reminders", Context.MODE_PRIVATE)

    fun isAutoPromptEnabled() = prefs.getBoolean("autoPrompt", true)

    fun setAutoPromptEnabled(enabled: Boolean) {
        prefs.edit().putBoolean("autoPrompt", enabled).apply()
    }

    fun due(now: Long) = now - prefs.getLong("checked", 0L) !in 0L until 2 * 60_000L

    fun backgroundDue(now: Long) = now - prefs.getLong("checked", 0L) !in 0L until 30 * 60_000L

    fun checked(now: Long) {
        prefs.edit().putLong("checked", now).apply()
    }

    fun shouldPrompt(version: String, now: Long) =
        isAutoPromptEnabled() && (
            prefs.getString("promptedVersion", null) != version ||
                now - prefs.getLong("promptedAt", 0L) !in 0L until 24 * 60 * 60_000L
        )

    fun prompted(version: String, now: Long) {
        prefs.edit().putString("promptedVersion", version).putLong("promptedAt", now).apply()
    }

    fun shouldNotify(version: String, now: Long) =
        isAutoPromptEnabled() && (
            prefs.getString("notifiedVersion", null) != version ||
                now - prefs.getLong("notifiedAt", 0L) !in 0L until 24 * 60 * 60_000L
        )

    fun notified(version: String, now: Long) {
        prefs.edit().putString("notifiedVersion", version).putLong("notifiedAt", now).apply()
    }
}

internal object UpdateNotifier {
    const val EXTRA_CHECK_UPDATE = "extra_check_update"
    const val ACTION_MUTE_UPDATE = "com.kefanlee.hongguoqingtiao.ACTION_MUTE_UPDATE"
    private const val CHANNEL_ID = "update_notice"
    private const val NOTIFICATION_ID = 2001

    fun notifyAvailable(context: Context, release: GitHubReleases.Release) {
        if (Build.VERSION.SDK_INT >= 33 &&
            ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS) !=
            PackageManager.PERMISSION_GRANTED
        ) return
        val nm = context.getSystemService(NotificationManager::class.java) ?: return
        if (Build.VERSION.SDK_INT >= 26) {
            nm.createNotificationChannel(
                NotificationChannel(
                    CHANNEL_ID,
                    context.getString(R.string.update_channel_name),
                    NotificationManager.IMPORTANCE_DEFAULT
                )
            )
        }
        val flags = PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        val openIntent = Intent(context, MainActivity::class.java).apply {
            putExtra(EXTRA_CHECK_UPDATE, true)
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP)
        }
        val openPi = PendingIntent.getActivity(context, 1, openIntent, flags)
        val muteIntent = Intent(context, UpdateMuteReceiver::class.java).apply {
            action = ACTION_MUTE_UPDATE
        }
        val mutePi = PendingIntent.getBroadcast(context, 2, muteIntent, flags)
        val notification = NotificationCompat.Builder(context, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_stat_shield)
            .setContentTitle(context.getString(R.string.update_notification_title, release.version))
            .setContentText(context.getString(R.string.update_notification_text))
            .setAutoCancel(true)
            .setContentIntent(openPi)
            .addAction(0, context.getString(R.string.update_never), mutePi)
            .build()
        nm.notify(NOTIFICATION_ID, notification)
    }

    fun cancel(context: Context) {
        context.getSystemService(NotificationManager::class.java)?.cancel(NOTIFICATION_ID)
    }
}

class UpdateMuteReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent?) {
        if (intent?.action != UpdateNotifier.ACTION_MUTE_UPDATE) return
        UpdateReminders(context).setAutoPromptEnabled(false)
        UpdateNotifier.cancel(context)
    }
}

internal class UpdateChecker(private val activity: AppCompatActivity) {
    private val reminders = UpdateReminders(activity)
    private var busy = false
    private var manual = false
    private var dialogVisible = false
    private var button: Button? = null
    private var autoSwitch: MaterialSwitch? = null
    private var syncingSwitch = false
    private val permission = activity.registerForActivityResult(
        ActivityResultContracts.StartActivityForResult()
    ) {
        val apk = File(activity.cacheDir, GitHubReleases.APK_PATH)
        if (apk.isFile && canInstall()) install(apk) else failure(R.string.update_install_failed)
    }

    /** 打开「版本与更新」二级底部抽屉 */
    fun showSettingsSheet() {
        SheetDialogs.showCustom(
            context = activity,
            layoutRes = R.layout.sheet_update_settings,
            onDismiss = {
                button = null
                autoSwitch = null
            }
        ) { dialog, root ->
            root.findViewById<TextView>(R.id.version).text =
                activity.getString(R.string.version_label, BuildConfig.VERSION_NAME)
            val sw = root.findViewById<MaterialSwitch>(R.id.switchAutoUpdate)
            val btn = root.findViewById<Button>(R.id.btnCheckUpdate)
            autoSwitch = sw
            button = btn
            syncSwitch()
            sw.setOnCheckedChangeListener { _, checked ->
                if (syncingSwitch) return@setOnCheckedChangeListener
                reminders.setAutoPromptEnabled(checked)
                if (!checked) UpdateNotifier.cancel(activity)
            }
            btn.isEnabled = !busy
            btn.setText(if (busy) R.string.update_checking else R.string.btn_check_update)
            btn.setOnClickListener {
                dialog.dismiss()
                checkNow()
            }
            root.findViewById<Button>(R.id.btnReleases).setOnClickListener {
                dialog.dismiss()
                openReleases()
            }
        }
    }

    fun syncSwitch() {
        syncingSwitch = true
        autoSwitch?.isChecked = reminders.isAutoPromptEnabled()
        syncingSwitch = false
    }

    fun checkNow() {
        manual = true
        button?.isEnabled = false
        button?.setText(R.string.update_checking)
        if (!busy) check()
    }

    /** 冷启动每次必查：只要未关闭自动提醒，打开 App 立即检查一次新版本 */
    fun checkOnLaunch() {
        syncSwitch()
        if (!reminders.isAutoPromptEnabled()) return
        if (!busy && !dialogVisible) check()
    }

    /** App 停留前台期间每 15 分钟自动复查一次，发版后无需重开即可弹出提示 */
    fun startForegroundPolling() {
        activity.lifecycleScope.launch {
            while (true) {
                kotlinx.coroutines.delay(15 * 60_000L)
                if (reminders.isAutoPromptEnabled() && !busy && !dialogVisible) {
                    check()
                }
            }
        }
    }

    fun checkOnOpen() {
        syncSwitch()
        if (!reminders.isAutoPromptEnabled()) return
        if (!busy && !dialogVisible && reminders.due(System.currentTimeMillis())) check()
    }

    private fun check() {
        busy = true
        activity.lifecycleScope.launch {
            try {
                val release = withContext(Dispatchers.IO) { GitHubReleases.latest() }
                activity.lifecycle.withResumed { onChecked(release, manual) }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                AdSkipService.appendLogExternal("检查更新失败：${e.javaClass.simpleName}")
                if (manual) activity.lifecycle.withResumed { failure(R.string.update_failed) }
            } finally {
                manual = false
                busy = false
                button?.setText(R.string.btn_check_update)
                button?.isEnabled = true
            }
        }
    }

    internal fun onChecked(release: GitHubReleases.Release?, requested: Boolean) {
        val now = System.currentTimeMillis()
        reminders.checked(now)
        if (release == null) {
            if (requested) toast(activity.getString(R.string.update_none))
        } else if (!GitHubReleases.isNewer(release.version, BuildConfig.VERSION_NAME)) {
            if (requested) toast(activity.getString(R.string.update_current, BuildConfig.VERSION_NAME))
        } else if (!dialogVisible && (requested || reminders.shouldPrompt(release.version, now))) {
            UpdateNotifier.cancel(activity)
            confirm(release)
            reminders.prompted(release.version, now)
        }
    }

    private fun confirm(release: GitHubReleases.Release) {
        val subtitle = activity.getString(R.string.update_detail_short, BuildConfig.VERSION_NAME, release.version)
        val notes: CharSequence = release.notes
            .takeIf { it.isNotBlank() }
            ?.let { formatReleaseNotes(it, release.version) }
            ?.takeIf { it.isNotBlank() }
            ?: activity.getString(R.string.update_detail, BuildConfig.VERSION_NAME)
        SheetDialogs.show(
            context = activity,
            title = activity.getString(R.string.update_available_fmt, release.version),
            subtitle = subtitle,
            message = notes,
            primary = SheetDialogs.Action(activity.getString(R.string.update_confirm)) {
                download(release)
            },
            secondary = SheetDialogs.Action(activity.getString(R.string.update_later)),
            tertiary = SheetDialogs.Action(activity.getString(R.string.update_never)) {
                reminders.setAutoPromptEnabled(false)
                UpdateNotifier.cancel(activity)
                syncSwitch()
                toast(activity.getString(R.string.update_muted))
            },
            onDismiss = { dialogVisible = false }
        )
        dialogVisible = true
    }

    private fun download(release: GitHubReleases.Release) {
        busy = true
        button?.isEnabled = false
        var job: Job? = null
        val dialog = BottomSheetDialog(activity)
        val view = activity.layoutInflater.inflate(R.layout.sheet_download, null)
        view.findViewById<TextView>(R.id.downloadTitle).text =
            activity.getString(R.string.update_downloading, release.version)
        val statusView = view.findViewById<TextView>(R.id.downloadStatus)
        val bar = view.findViewById<LinearProgressIndicator>(R.id.downloadProgress)
        statusView.setText(R.string.update_connecting)
        view.findViewById<Button>(R.id.btnCancelDownload).setOnClickListener {
            job?.cancel()
            dialog.dismiss()
        }
        dialog.setContentView(view)
        dialog.setCancelable(false)
        dialog.setCanceledOnTouchOutside(false)
        dialog.setOnShowListener {
            val sheet = dialog.findViewById<android.view.View>(com.google.android.material.R.id.design_bottom_sheet)
            sheet?.setBackgroundColor(android.graphics.Color.TRANSPARENT)
            dialog.behavior.apply {
                maxWidth = (520 * activity.resources.displayMetrics.density).toInt()
                state = BottomSheetBehavior.STATE_EXPANDED
                skipCollapsed = true
                isDraggable = false
            }
        }
        dialog.show()
        job = activity.lifecycleScope.launch {
            try {
                val apk = withContext(Dispatchers.IO) {
                    GitHubReleases.download(activity.applicationContext, release) { done, total ->
                        val pct = if (total > 0) ((done * 100L) / total).toInt().coerceIn(0, 100) else 0
                        val doneMb = done / (1024.0 * 1024.0)
                        val totalMb = total / (1024.0 * 1024.0)
                        activity.runOnUiThread {
                            if (bar.isIndeterminate) {
                                bar.isIndeterminate = false
                                bar.max = 100
                            }
                            bar.setProgressCompat(pct, true)
                            statusView.text = activity.getString(
                                R.string.update_progress_fmt, doneMb, totalMb, pct
                            )
                        }
                    }
                }
                activity.lifecycle.withResumed { install(apk) }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                val detail = e.message?.take(80)?.let { "：$it" }.orEmpty()
                AdSkipService.appendLogExternal("更新下载失败：${e.javaClass.simpleName}$detail")
                activity.lifecycle.withResumed { failure(R.string.update_invalid) }
            } finally {
                dialog.dismiss()
                button?.isEnabled = true
                busy = false
            }
        }
    }

    private fun canInstall() = Build.VERSION.SDK_INT < 26 || activity.packageManager.canRequestPackageInstalls()

    private fun install(apk: File) {
        try {
            if (Build.VERSION.SDK_INT >= 26 && !canInstall()) {
                toast(activity.getString(R.string.update_permission))
                permission.launch(Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES,
                    Uri.parse("package:${activity.packageName}")))
                return
            }
            val uri = FileProvider.getUriForFile(activity, "${activity.packageName}.fileprovider", apk)
            activity.startActivity(Intent(Intent.ACTION_VIEW).apply {
                setDataAndType(uri, "application/vnd.android.package-archive")
                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_ACTIVITY_NEW_TASK)
            })
        } catch (_: Exception) {
            failure(R.string.update_install_failed)
        }
    }

    private fun failure(message: Int) {
        SheetDialogs.show(
            context = activity,
            title = activity.getString(R.string.update_failed_title),
            message = activity.getString(message),
            primary = SheetDialogs.Action(activity.getString(R.string.update_open)) { openReleases() },
            secondary = SheetDialogs.Action(activity.getString(android.R.string.cancel))
        )
    }

    private fun openReleases() {
        try {
            activity.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(GitHubReleases.PAGE)))
        } catch (_: Exception) {
            toast(activity.getString(R.string.update_no_browser))
        }
    }

    private fun toast(message: String) = Toast.makeText(activity, message, Toast.LENGTH_LONG).show()

    companion object {
        private val HEADING_REGEX = Regex("""^#{1,6}\s+(.+)$""")
        private val BULLET_REGEX = Regex("""^\s*[-*•]\s+(.+)$""")
        private val LINK_REGEX = Regex("""\[([^\]]+)\]\([^)]+\)""")
        private val BOLD_REGEX = Regex("""\*\*([^*]+)\*\*""")

        /** 将 GitHub Release 的 Markdown 日志整理为干净的原生富文本（去 # / ** / ` 等原始符号）。 */
        internal fun formatReleaseNotes(raw: String, version: String = ""): CharSequence {
            val out = SpannableStringBuilder()
            val lines = raw.replace("\r\n", "\n").lines()
            var skippedTopTitle = false
            for (line in lines) {
                val trimmed = line.trim()
                if (trimmed.isEmpty()) continue
                val heading = HEADING_REGEX.matchEntire(trimmed)?.groupValues?.get(1)?.trim()
                if (heading != null) {
                    if (!skippedTopTitle && out.isEmpty() && version.isNotEmpty() && heading.contains(version)) {
                        skippedTopTitle = true
                        continue
                    }
                    if (out.isNotEmpty()) out.append("\n\n")
                    val start = out.length
                    appendInlineMarkdown(out, heading)
                    out.setSpan(StyleSpan(Typeface.BOLD), start, out.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
                    continue
                }
                if (out.isNotEmpty()) out.append('\n')
                val bullet = BULLET_REGEX.matchEntire(trimmed)?.groupValues?.get(1)
                if (bullet != null) {
                    out.append("• ")
                    appendInlineMarkdown(out, bullet)
                } else {
                    appendInlineMarkdown(out, trimmed)
                }
            }
            return out
        }

        private fun appendInlineMarkdown(out: SpannableStringBuilder, text: String) {
            val cleaned = LINK_REGEX.replace(text, "$1").replace("`", "")
            var cursor = 0
            for (match in BOLD_REGEX.findAll(cleaned)) {
                if (match.range.first > cursor) out.append(cleaned, cursor, match.range.first)
                val start = out.length
                out.append(match.groupValues[1])
                out.setSpan(StyleSpan(Typeface.BOLD), start, out.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
                cursor = match.range.last + 1
            }
            if (cursor < cleaned.length) out.append(cleaned, cursor, cleaned.length)
        }
    }
}
