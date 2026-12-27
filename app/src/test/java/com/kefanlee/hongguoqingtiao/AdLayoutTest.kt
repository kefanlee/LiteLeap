package com.kefanlee.hongguoqingtiao

import android.graphics.Rect
import android.view.accessibility.AccessibilityNodeInfo
import com.kefanlee.hongguoqingtiao.AdLayout.Kind
import com.kefanlee.hongguoqingtiao.AdSkipService.ScanResult
import com.kefanlee.hongguoqingtiao.SkipPlanner.Action
import org.junit.After
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
@Suppress("DEPRECATION")
class AdLayoutTest {
    private val controller = Robolectric.buildService(AdSkipService::class.java).create()
    private val service = controller.get()
    private val portrait = Rect(0, 0, 1000, 2000)
    private val wide = Rect(0, 0, 2200, 1000)
    private val corner = Rect(820, 80, 980, 160)
    private val planner = SkipPlanner()

    @After fun tearDown() { controller.destroy() }

    private fun node(
        name: String, bounds: Rect, label: String? = null, id: String? = null, shown: Boolean = true
    ) = AccessibilityNodeInfo.obtain().apply {
        className = "android.view.$name"
        isEnabled = true
        isVisibleToUser = shown
        setBoundsInScreen(bounds)
        text = label
        if (id != null) viewIdResourceName = "com.phoenix.read:id/$id"
    }

    private fun scan(vararg children: AccessibilityNodeInfo, screen: Rect = portrait, rootBox: Rect = screen): ScanResult {
        val root = node("ViewPager", rootBox)
        children.forEach { shadowOf(root).addChild(it) }
        return service.findAdSignature(root, 900, service.windowFrame(root, screen))
    }

    private fun decide(scan: ScanResult, time: Long, visual: Boolean = true, wait: Int = 500) =
        planner.next(scan, time, visual, wait, 50).action

    private fun stream(id: String? = null) = node("TextureView", Rect(0, 0, 1000, 1860), id = id)
    private fun arrow() = node("ImageView", Rect(460, 1920, 508, 1968))

    @Test fun offsetLiveRootStillFindsTheOnscreenPlayerAndArrow() {
        val found = scan(stream("ttlive_player_render_view"), arrow(), rootBox = Rect(0, 1950, 1000, 3950))
        assertEquals(Kind.LIVE, found.visualKind)
        assertNull(decide(found, 0))
        assertNull(decide(found, 499))
        assertEquals(Action.SWIPE, decide(found, 500))
        assertNull(decide(found, 1599))
        assertEquals(Action.SWIPE, decide(found, 1600))
        assertNull(decide(ScanResult(), 3400))
    }

    @Test fun playableNeedsVisibleBottomCueAndRespectsToggle() {
        val game = scan(stream(), arrow())
        assertEquals(Kind.PLAYABLE, game.visualKind)
        assertNull(scan(stream()).visualKind)
        assertNull(scan(stream(), arrow().apply { isVisibleToUser = false }).visualKind)
        assertNull(scan(stream(), node("ImageView", Rect(420, 900, 480, 960))).visualKind)
        assertNull(decide(game, 0, visual = false))
        assertNull(decide(game, 4000, visual = false))
        assertNull(decide(game, 4500))
        assertEquals(Action.SWIPE, decide(game, 5000))
    }

    @Test fun textlessLandscapeWaitsForTheExpandedSidePanel() {
        fun landscape(panel: Rect) = scan(
            node("FrameLayout", wide, id = "container"),
            node("View", Rect(810, 0, 1390, 1000)),
            node("ImageView", Rect(68, 80, 100, 130)),
            node("ImageView", Rect(2070, 80, 2110, 120)),
            node("ViewGroup", panel), screen = wide
        )
        val locked = landscape(Rect(1500, 790, 2200, 1000))
        val ready = landscape(Rect(1500, 0, 2200, 1000))
        assertEquals(Kind.WIDE_WAIT, locked.visualKind)
        assertEquals(Kind.WIDE, ready.visualKind)
        assertNull(decide(locked, 0))
        assertNull(decide(locked, 9000))
        assertNull(decide(ready, 9200))
        assertEquals(Action.SWIPE, decide(ready, 9250))
    }

    @Test fun blankPlaybackAndEpisodeControlsNeverTriggerVisualSwipes() {
        for (found in listOf(scan(screen = wide), scan(stream()),
            scan(stream(), arrow(), node("TextView", corner, "选集")),
            scan(stream(), arrow(), node("TextView", corner, "微短剧备字", shown = false)))) {
            assertNull(found.visualKind)
            for (time in 0L..20_000L step 350L) assertNull(decide(found, time))
        }
    }

    @Test fun standaloneSkipControlsWorkWithoutAnAdChip() {
        val skip = node("TextView", corner, "跳过 5s").apply { isClickable = true }
        assertEquals(Action.CLICK, decide(scan(skip), 0))
        val sdk = node("ImageView", corner, id = "tt_splash_skip_btn")
        assertEquals(Action.CLICK, decide(scan(sdk), 1800))
        for (label in listOf("跳过片头", "跳过片尾", "跳过剧情", "5秒后跳过", "上滑查看详情")) {
            assertNull(decide(scan(node("TextView", corner, label)), 4000))
        }
        assertNull(decide(scan(node("TextView", corner, "跳过", shown = false)), 4400))
        assertNull(decide(scan(node("TextView", corner, "跳过").apply { isEnabled = false }), 5000))
    }

    @Test fun splitCountdownBlocksEvenWhenTheArrowAndAdDurationArePresent() {
        val tail = node("TextView", Rect(250, 1900, 760, 1970), "秒后可继续上滑观看短剧")
        val seconds = node("View", Rect(190, 1900, 245, 1970)).apply { contentDescription = "５" }
        val duration = node("TextView", corner, "广告 30s")
        val hint = node("TextView", Rect(250, 1900, 760, 1970), "∧ 上 滑 继 续 看 短 剧")
        val locked = scan(duration, seconds, tail, hint)
        assertEquals(5, locked.countdownSec)
        assertNull(decide(locked, 0))
        assertNull(decide(locked, 22_000))
        val ready = scan(duration, hint)
        assertTrue(ready.unlocked)
        assertNull(decide(ready, 22_100))
        assertEquals(Action.SWIPE, decide(ready, 22_150))
    }

    @Test fun disappearingCountdownCannotCauseAnEarlySwipeOnAChipAlone() {
        val ad = ScanResult().apply { adChip = true }
        assertNull(decide(ScanResult().apply { countdownSec = 5 }, 0))
        assertNull(decide(ad, 100))
        assertNull(decide(ad, 4900))
        assertEquals(Action.SWIPE, decide(ad, 5050))
    }

    @Test fun savedWaitAndRecentTouchAreRespectedAndRetriesAreBounded() {
        val game = scan(stream(), arrow())
        assertNull(decide(game, 0, wait = 3000))
        assertNull(decide(game, 2100, wait = 3000))
        planner.touch(2900)
        assertNull(decide(game, 3000, wait = 3000))
        assertEquals(Action.SWIPE, decide(game, 3450, wait = 3000))
        repeat(3) { assertEquals(Action.SWIPE, decide(game, 6000 + it * 2000L)) }
        assertNull(decide(game, 12_999))
        assertEquals(Action.SWIPE, decide(game, 13_000))
        assertNull(decide(game, 17_999))
        assertEquals(Action.SWIPE, decide(game, 18_000))
        assertNull(decide(game, 24_000))
        assertNull(decide(ScanResult(), 24_800))
        assertNull(decide(game, 25_000))
        assertEquals(Action.SWIPE, decide(game, 25_500))
    }

    @Test fun inlineAdTextIsNotACornerTimerAndTraditionalCountdownStillLocks() {
        val inline = scan(node("TextView", Rect(200, 500, 400, 590), "广告 0s"))
        assertEquals(-1, inline.countdownSec)
        assertNull(decide(inline, 0))
        assertNull(decide(inline, 1000))
        val timer = scan(stream(), arrow(), node("TextView", corner, "5秒後可继续上滑观看"))
        assertEquals(5, timer.countdownSec)
        assertNull(decide(timer, 2000))
        assertNull(decide(timer, 3000))
    }

    @Test fun recommendFeedTextlessGameCardIsDetectedWithoutFalseSwipingDrama() {
        val navTabs = arrayOf(
            node("TextView", Rect(160, 120, 280, 180), "关注"),
            node("TextView", Rect(300, 120, 420, 180), "漫剧"),
            node("TextView", Rect(450, 120, 600, 180), "真人剧"),
            node("TextView", Rect(640, 120, 760, 180), "推荐"),
            node("TextView", Rect(60, 1860, 200, 1950), "首页"),
            node("TextView", Rect(300, 1860, 440, 1950), "剧场"),
            node("TextView", Rect(560, 1860, 700, 1950), "商城"),
            node("TextView", Rect(820, 1860, 960, 1950), "我的")
        )
        val gameFeed = scan(stream(), *navTabs)
        assertEquals(Kind.FEED_PLAYABLE, gameFeed.visualKind)
        assertNull(planner.next(gameFeed, 0L, true, 300, 0, fast = true).action)
        assertEquals(Action.SWIPE, planner.next(gameFeed, 60L, true, 300, 0, fast = true).action)

        // Adding a normal drama title in the content area must prevent FEED_PLAYABLE classification.
        val dramaFeed = scan(stream(), *navTabs, node("TextView", Rect(40, 1500, 500, 1580), "霸总短剧第1集"))
        assertNull(dramaFeed.visualKind)
    }

    @Test fun recommendFeedDownloadAdsAndBottomLeftAdBadgeAreRecognized() {
        val bottomAd = scan(
            node("TextView", Rect(40, 1680, 120, 1730), "广告"),
            node("TextView", Rect(420, 1560, 680, 1620), "立即下载 >")
        )
        assertTrue(bottomAd.adChip)
        assertTrue(bottomAd.promoAd)

        val compliance = scan(
            node("TextView", Rect(40, 220, 800, 290), "版本号:V1.3.6|功能|权限|隐私|备案")
        )
        assertTrue(compliance.promoAd)

        // Split compliance nodes (版本号 + 权限 + 隐私 as separate TextViews)
        val splitCompliance = scan(
            node("TextView", Rect(40, 240, 300, 290), "版本号: V2.0.4.31"),
            node("TextView", Rect(420, 240, 500, 290), "权限"),
            node("TextView", Rect(540, 240, 620, 290), "隐私")
        )
        assertTrue(splitCompliance.promoAd)

        // Feed ad CTAs hit directly without requiring SurfaceView or top tabs
        val directCta = scan(node("TextView", Rect(460, 1540, 680, 1620), "领取福利"))
        assertTrue(directCta.promoAd)
        assertEquals("领取福利", directCta.promoAdText)
        assertTrue(scan(node("TextView", Rect(460, 1540, 680, 1620), "了解更多 >")).promoAd)
        assertTrue(scan(node("TextView", Rect(460, 1540, 680, 1620), "立即安装")).promoAd)
        assertTrue(scan(node("TextView", Rect(460, 1540, 680, 1620), "查看详情")).promoAd)

        // Explicitly exclude Mall/Profile pages instead of restricting ad detection
        val mallPage = scan(
            node("TextView", Rect(40, 140, 220, 200), "购物车"),
            node("TextView", Rect(460, 1540, 680, 1620), "查看详情")
        )
        assertFalse(mallPage.promoAd)
        val mallTabSelected = scan(
            node("TextView", Rect(560, 1860, 700, 1950), "商城").apply { isSelected = true },
            node("TextView", Rect(460, 1540, 680, 1620), "领取福利")
        )
        assertFalse(mallTabSelected.promoAd)
        val dramaWithDetail = scan(
            node("TextView", Rect(860, 1400, 980, 1480), "选集"),
            node("TextView", Rect(460, 1540, 680, 1620), "查看详情")
        )
        assertFalse(dramaWithDetail.promoAd)

        // Search results page with upcoming drama "立即预约" card must be excluded
        val searchResults = scan(
            node("EditText", Rect(130, 120, 820, 210), "租个精神小妹第二季"),
            node("TextView", Rect(850, 120, 960, 210), "搜索"),
            node("TextView", Rect(40, 260, 140, 320), "综合"),
            node("TextView", Rect(180, 260, 280, 320), "剧集"),
            node("TextView", Rect(320, 260, 420, 320), "视频"),
            node("TextView", Rect(70, 1300, 420, 1380), "立即预约")
        )
        assertFalse(searchResults.promoAd)
        val filterTabsOnly = scan(
            node("TextView", Rect(40, 260, 140, 320), "综合"),
            node("TextView", Rect(180, 260, 280, 320), "剧集"),
            node("TextView", Rect(70, 1300, 420, 1380), "立即预约")
        )
        assertFalse(filterTabsOnly.promoAd)

        // Magnifying glass icon (desc="搜索") on home recommend feed must NOT exclude ads
        val feedWithSearchIcon = scan(
            node("ImageView", Rect(880, 120, 960, 190)).apply { contentDescription = "搜索" },
            node("TextView", Rect(460, 1540, 680, 1620), "领取福利")
        )
        assertTrue(feedWithSearchIcon.promoAd)

        // Upcoming drama trailer page (同系列剧·预告 / 清屏 / 立即预约 / 67.3万人预约) must NEVER false-swipe
        val dramaTrailer = scan(
            node("TextView", Rect(110, 110, 480, 180), "同系列剧·预告"),
            node("TextView", Rect(700, 110, 820, 180), "1.25x"),
            node("TextView", Rect(860, 1820, 960, 1900), "清屏"),
            node("TextView", Rect(760, 1740, 960, 1810), "立即预约"),
            node("TextView", Rect(80, 1340, 320, 1410), "67.3万人预约")
        )
        assertFalse(dramaTrailer.promoAd)
        assertNull(dramaTrailer.visualKind)
    }

    @Test fun cachedEpisodeTextlessPlayableGameWithTopIconsIsDetected() {
        val cachedGame = scan(
            stream(),
            node("ImageView", Rect(36, 120, 110, 196), id = "back_btn").apply { contentDescription = "返回" },
            node("ImageView", Rect(900, 120, 964, 196), id = "more_btn").apply { contentDescription = "更多" }
        )
        assertEquals(Kind.PLAYABLE, cachedGame.visualKind)
        assertEquals(Action.SWIPE, planner.next(cachedGame, 0L, true, 300, 0, fast = true).action)

        // Playable mini-game exposing only ViewPager + 0 text nodes + bottom arrow or back icon (no SurfaceView/TextureView)
        val noSurfaceGame = scan(
            node("ImageView", Rect(36, 120, 110, 196)),
            node("ImageView", Rect(340, 1900, 660, 1960))
        )
        assertEquals(Kind.PLAYABLE, noSurfaceGame.visualKind)
    }
}
