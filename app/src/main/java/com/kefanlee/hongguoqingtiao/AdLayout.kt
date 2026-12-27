package com.kefanlee.hongguoqingtiao

import android.graphics.Rect

/** Collect geometry within a single window. No screenshot, pixel capture or remote lookup. */
internal class AdLayout(private val frame: Rect) {
    enum class Kind(val label: String) {
        LIVE("直播播放器与底部箭头"),
        PLAYABLE("试玩画面与底部箭头"),
        FEED_PLAYABLE("推荐流游戏或试玩画面"),
        WIDE("横屏推广侧栏已展开"),
        WIDE_WAIT("横屏推广卡片尚未展开"),
        EMBEDDED("内嵌推广画面")
    }

    private companion object {
        val NAV_TABS = setOf("首页", "剧场", "商城", "我的", "关注", "漫剧", "真人剧", "推荐", "短剧", "福利", "发现")
        val TOP_CHROME_DESCS = setOf("返回", "更多", "关闭")
    }

    private var pager = false
    private var hiddenEpisodes = false
    private var live = false
    private var web = false
    private var surfaceBottom = 0
    private var arrowTop = 0
    private var adContainer = false
    private var verticalCreative = false
    private var sidePanel = false
    private var smallCard = false
    private var leftIcon = false
    private var rightIcon = false
    private var navTabCount = 0
    private var contentTextCount = 0
    var program = false
        private set
    private val landscape = frame.width() > frame.height()

    fun observe(
        name: String?, id: String?, box: Rect, visible: Boolean, leaf: Boolean,
        text: String?, desc: String?
    ) {
        if (!visible) {
            if (text == "选集" || desc == "选集") hiddenEpisodes = true
            // The certification line can remain on the current episode even with controls hidden.
            if (!box.isEmpty && frame.contains(box.centerX(), box.centerY()) &&
                (text?.contains("剧备字") == true || desc?.contains("剧备字") == true)
            ) program = true
            return
        }
        if (isProgramControl(text) || isProgramControl(desc)) program = true
        val w = frame.width()
        val h = frame.height()
        val label = text ?: desc
        if (label != null) {
            val yRatio = (box.exactCenterY() - frame.top) / h
            val isOuterNav = label in NAV_TABS && (yRatio < 0.16f || yRatio > 0.86f)
            val isTopChrome = text == null && desc in TOP_CHROME_DESCS && yRatio < 0.18f
            if (isOuterNav) navTabCount++ else if (!isTopChrome) contentTextCount++
        }
        val full = box.width() >= w * .80f && box.height() >= h * .65f
        if (full) {
            if (name?.endsWith("ViewPager") == true || name?.endsWith("ViewPager2") == true) pager = true
            if (id == "container") adContainer = true
            val stream = id == "ttlive_player_render_view"
            val webView = name?.endsWith("WebView") == true
            if (stream) live = true
            if (webView) web = true
            if (stream || webView || name?.endsWith("TextureView") == true ||
                name?.endsWith("SurfaceView") == true || name?.endsWith("VideoView") == true
            ) surfaceBottom = box.bottom
        }
        val iconView = name?.endsWith("ImageView") == true || name?.endsWith("ImageButton") == true
        if (iconView && leaf && text == null && (desc == null || desc in TOP_CHROME_DESCS)) {
            val x = (box.exactCenterX() - frame.left) / w
            val y = (box.exactCenterY() - frame.top) / h
            if (desc == null && x in 0.20f..0.80f && y > .82f && box.height() <= h * .10f &&
                box.width() <= w * .38f && box.width().toFloat() / box.height() in .40f..8.0f
            ) arrowTop = box.top
            if (y < .23f && box.height() < h * .13f && box.width() < w * .20f) {
                if (x < .18f) leftIcon = true
                if (x > .82f) rightIcon = true
            }
        }
        if (!landscape) return
        // A portrait creative is centered between the back icon and a separate promotion panel.
        if (box.height() >= h * .82f && box.width() in (w * .15f).toInt()..(w * .44f).toInt() &&
            kotlin.math.abs(box.centerX() - frame.centerX()) <= w * .08f
        ) verticalCreative = true
        if (box.left >= frame.left + w * .55f && box.width() >= w * .22f &&
            box.right >= frame.right - w * .03f
        ) {
            if (box.height() >= h * .7f) sidePanel = true
            if (box.top >= frame.top + h * .62f && box.height() >= h * .12f) smallCard = true
        }
    }

    fun classify(textCount: Int, chip: Boolean): Kind? {
        if (program) return null
        if (landscape && adContainer && verticalCreative && (chip || (pager && leftIcon && rightIcon))) {
            if (sidePanel) return Kind.WIDE
            if (smallCard) return Kind.WIDE_WAIT
        }
        // 首页推荐流中：仅顶部/底部导航栏可读，中间内容区无任何可读文字（正常短剧必有剧名/互动控件），
        // 且存在全屏画布/播放器/分页容器 -> 自绘小游戏或试玩广告卡片。
        if (!landscape && navTabCount >= 4 && contentTextCount == 0 && (surfaceBottom > 0 || pager)) {
            return Kind.FEED_PLAYABLE
        }
        val bodyTexts = if (navTabCount >= 4) contentTextCount else minOf(textCount, contentTextCount)
        // 剧集/离线缓存播放器内嵌的自绘试玩小游戏：整屏 0 可读文字节点，仅顶栏图标、底部提示图标或画布可见
        // （部分小游戏不暴露 TextureView/SurfaceView，仅暴露 ViewPager + 顶栏/底部 ImageView）。
        if (!landscape && bodyTexts == 0 && (surfaceBottom > 0 || pager)) {
            if (arrowTop > 0 && live) return Kind.LIVE
            if (arrowTop > 0 || leftIcon || rightIcon) return Kind.PLAYABLE
            if ((live || web || hiddenEpisodes) && pager) return Kind.EMBEDDED
        }
        if (bodyTexts > 5 || surfaceBottom == 0) return null
        val arrow = arrowTop >= surfaceBottom - frame.height() * .015f && arrowTop > 0
        if (arrow && live) return Kind.LIVE
        if (arrow && (pager || hiddenEpisodes || chip)) return Kind.PLAYABLE
        if ((live || web) && hiddenEpisodes && pager && bodyTexts <= 2) return Kind.EMBEDDED
        return null
    }

    private fun isProgramControl(value: String?): Boolean =
        value != null && (value == "选集" || value == "全屏观看" || value.contains("剧备字") ||
            value.startsWith("剧评") || value.startsWith("全部剧评") || value == "写剧评")
}
