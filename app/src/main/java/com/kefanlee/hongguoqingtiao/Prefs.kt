package com.kefanlee.hongguoqingtiao

import android.content.Context

/** 轻量配置存储 */
object Prefs {
    private const val FILE = "qingtiao_prefs"

    /** 红果短剧（红果免费短剧）官方包名 */
    const val DEFAULT_TARGET = "com.phoenix.read"

    /** 红果免费漫剧官方包名（红果系同款应用，广告样式一致） */
    const val TARGET_MANJU = "com.kylin.read"

    /** 默认监测应用：红果短剧 + 红果免费漫剧（两者一起适配） */
    val DEFAULT_TARGETS: Set<String> = setOf(DEFAULT_TARGET, TARGET_MANJU)

    private const val KEY_TARGETS = "target_packages"
    private const val KEY_AUTO = "auto_swipe"
    private const val KEY_DELAY = "extra_delay_ms"
    private const val KEY_FALLBACK = "fallback_wait_ms"
    private const val KEY_COUNT = "skip_count"
    private const val KEY_TODAY_COUNT = "today_skip_count"
    private const val KEY_TODAY_DATE = "today_skip_date"
    private const val KEY_FB_BTN = "feedback_button"
    private const val KEY_FB_Y = "feedback_btn_y"
    private const val KEY_FB_ALPHA = "feedback_btn_alpha"
    private const val KEY_VISUAL_FALLBACK = "visual_ad_fallback"
    private const val KEY_FAST_SKIP = "fast_skip"
    private const val KEY_HIDE_RECENTS = "hide_from_recents"
    private const val KEY_KEEP_ALIVE_NOTIFY = "keep_alive_notify"
    private const val KEY_DISCLAIMER_ACCEPTED = "disclaimer_accepted"
    private const val KEY_ADBLOCK = "adblock_enabled"
    private const val KEY_ADBLOCK_COUNT = "adblock_blocked_count"
    private const val KEY_ADBLOCK_CUSTOM = "adblock_custom_domains"
    private const val KEY_LOGS = "recent_logs"
    private const val KEY_THEME_MODE = "theme_mode"

    const val THEME_SYSTEM = 0
    const val THEME_LIGHT = 1
    const val THEME_DARK = 2

    private fun sp(ctx: Context) = ctx.getSharedPreferences(FILE, Context.MODE_PRIVATE)

    fun getTargetPackages(ctx: Context): Set<String> =
        sp(ctx).getStringSet(KEY_TARGETS, DEFAULT_TARGETS)?.toSet() ?: DEFAULT_TARGETS

    fun setTargetPackages(ctx: Context, v: Set<String>) =
        sp(ctx).edit().putStringSet(KEY_TARGETS, v).apply()

    fun isAutoSwipeEnabled(ctx: Context) = sp(ctx).getBoolean(KEY_AUTO, true)

    fun setAutoSwipeEnabled(ctx: Context, v: Boolean) =
        sp(ctx).edit().putBoolean(KEY_AUTO, v).apply()

    fun getExtraDelayMs(ctx: Context) = sp(ctx).getInt(KEY_DELAY, 0)

    fun setExtraDelayMs(ctx: Context, v: Int) = sp(ctx).edit().putInt(KEY_DELAY, v).apply()

    /** 无倒计时广告的兜底等待时长（毫秒），到点后开始尝试上滑 */
    fun getFallbackWaitMs(ctx: Context) = sp(ctx).getInt(KEY_FALLBACK, 300)

    fun setFallbackWaitMs(ctx: Context, v: Int) = sp(ctx).edit().putInt(KEY_FALLBACK, v).apply()

    fun getSkipCount(ctx: Context) = sp(ctx).getInt(KEY_COUNT, 0)

    fun setSkipCount(ctx: Context, v: Int) = sp(ctx).edit().putInt(KEY_COUNT, v).apply()

    private fun todayKey(): String =
        java.text.SimpleDateFormat("yyyy-MM-dd", java.util.Locale.US).format(java.util.Date())

    /** 今日跳过次数（按本地日期自动归零） */
    fun getTodaySkipCount(ctx: Context): Int {
        val p = sp(ctx)
        return if (p.getString(KEY_TODAY_DATE, null) == todayKey()) p.getInt(KEY_TODAY_COUNT, 0) else 0
    }

    fun incrementTodaySkipCount(ctx: Context): Int {
        val today = todayKey()
        val p = sp(ctx)
        val next = if (p.getString(KEY_TODAY_DATE, null) == today) p.getInt(KEY_TODAY_COUNT, 0) + 1 else 1
        p.edit().putString(KEY_TODAY_DATE, today).putInt(KEY_TODAY_COUNT, next).apply()
        return next
    }

    /** 一键反馈悬浮按钮开关（仅在红果前台时显示） */
    fun isFeedbackButtonEnabled(ctx: Context) = sp(ctx).getBoolean(KEY_FB_BTN, false)

    fun setFeedbackButtonEnabled(ctx: Context, v: Boolean) =
        sp(ctx).edit().putBoolean(KEY_FB_BTN, v).apply()

    /** 反馈按钮纵向位置（屏高百分比） */
    fun getFeedbackBtnYPercent(ctx: Context) = sp(ctx).getInt(KEY_FB_Y, 42)

    fun setFeedbackBtnYPercent(ctx: Context, v: Int) =
        sp(ctx).edit().putInt(KEY_FB_Y, v.coerceIn(2, 96)).apply()

    /** 反馈悬浮球整体透明度百分比（0..100，默认 45% 减少刷剧遮挡） */
    fun getFeedbackBtnAlphaPercent(ctx: Context) =
        sp(ctx).getInt(KEY_FB_ALPHA, 45).coerceIn(0, 100)

    fun setFeedbackBtnAlphaPercent(ctx: Context, v: Int) =
        sp(ctx).edit().putInt(KEY_FB_ALPHA, v.coerceIn(0, 100)).apply()

    /** 画面型广告兜底：屏幕几乎读不到文字时自动尝试上滑（默认开启，可在设置中关闭） */
    fun isVisualAdFallbackEnabled(ctx: Context) =
        sp(ctx).getBoolean(KEY_VISUAL_FALLBACK, true)

    fun setVisualAdFallbackEnabled(ctx: Context, v: Boolean) =
        sp(ctx).edit().putBoolean(KEY_VISUAL_FALLBACK, v).apply()

    /** 快速跳过模式：提高扫描频率、缩短手势与重试等待（默认开启） */
    fun isFastSkipEnabled(ctx: Context) = sp(ctx).getBoolean(KEY_FAST_SKIP, true)

    fun setFastSkipEnabled(ctx: Context, v: Boolean) =
        sp(ctx).edit().putBoolean(KEY_FAST_SKIP, v).apply()

    /** 从系统最近任务卡片隐藏，防止清后台时顺手划掉无障碍进程 */
    fun isHideFromRecentsEnabled(ctx: Context) = sp(ctx).getBoolean(KEY_HIDE_RECENTS, false)

    fun setHideFromRecentsEnabled(ctx: Context, v: Boolean) =
        sp(ctx).edit().putBoolean(KEY_HIDE_RECENTS, v).apply()

    /** 保活常驻通知：挂极简静默前台通知降低进程被系统回收概率 */
    fun isKeepAliveNotificationEnabled(ctx: Context) = sp(ctx).getBoolean(KEY_KEEP_ALIVE_NOTIFY, false)

    fun setKeepAliveNotificationEnabled(ctx: Context, v: Boolean) =
        sp(ctx).edit().putBoolean(KEY_KEEP_ALIVE_NOTIFY, v).apply()

    /** 首次进入免责声明同意状态：未同意前禁止使用应用与跳过服务 */
    fun isDisclaimerAccepted(ctx: Context) = sp(ctx).getBoolean(KEY_DISCLAIMER_ACCEPTED, false)

    fun setDisclaimerAccepted(ctx: Context, v: Boolean) =
        sp(ctx).edit().putBoolean(KEY_DISCLAIMER_ACCEPTED, v).apply()

    /** 广告请求拦截（本地 VPN / DNS 过滤）：默认关闭，需用户手动开启并授权系统 VPN */
    fun isAdBlockEnabled(ctx: Context) = sp(ctx).getBoolean(KEY_ADBLOCK, false)

    fun setAdBlockEnabled(ctx: Context, v: Boolean) =
        sp(ctx).edit().putBoolean(KEY_ADBLOCK, v).apply()

    /** 累计拦截次数（跨进程重启保留） */
    fun getAdBlockBlockedCount(ctx: Context) = sp(ctx).getInt(KEY_ADBLOCK_COUNT, 0)

    fun setAdBlockBlockedCount(ctx: Context, v: Int) =
        sp(ctx).edit().putInt(KEY_ADBLOCK_COUNT, v.coerceAtLeast(0)).apply()

    /** 自定义拦截域名（支持子域名后缀匹配） */
    fun getCustomAdDomains(ctx: Context): Set<String> =
        sp(ctx).getStringSet(KEY_ADBLOCK_CUSTOM, emptySet())?.toSet() ?: emptySet()

    fun setCustomAdDomains(ctx: Context, v: Set<String>) =
        sp(ctx).edit().putStringSet(KEY_ADBLOCK_CUSTOM, v).apply()

    /** 最近 100 条运行日志（跨进程重启保留，便于随时查看） */
    fun getSavedLogs(ctx: Context): List<String> =
        sp(ctx).getString(KEY_LOGS, null)
            ?.split('\n')
            ?.filter { it.isNotBlank() }
            ?.takeLast(AdSkipService.MAX_LOG_ENTRIES)
            ?: emptyList()

    fun saveLogs(ctx: Context, lines: List<String>) {
        val text = lines.takeLast(AdSkipService.MAX_LOG_ENTRIES).joinToString("\n")
        sp(ctx).edit().putString(KEY_LOGS, text).apply()
    }

    /** 界面主题模式：0=跟随系统，1=浅色，2=深色 */
    fun getThemeMode(ctx: Context): Int = sp(ctx).getInt(KEY_THEME_MODE, THEME_SYSTEM)

    fun setThemeMode(ctx: Context, mode: Int) =
        sp(ctx).edit().putInt(KEY_THEME_MODE, mode).apply()
}
