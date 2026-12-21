package com.kefanlee.hongguoqingtiao

import android.graphics.Bitmap
import android.graphics.Canvas
import android.os.Looper
import android.view.View
import android.widget.SeekBar
import android.widget.TextView
import androidx.core.view.isVisible
import com.google.android.material.bottomnavigation.BottomNavigationView
import com.google.android.material.materialswitch.MaterialSwitch
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.File
import java.time.Duration

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "zh-rCN-w390dp-h844dp-xhdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class MainActivityTest {
    @Before fun disconnectedService() {
        val app = org.robolectric.RuntimeEnvironment.getApplication()
        Prefs.setDisclaimerAccepted(app, true)
        UpdateReminders(app).checked(System.currentTimeMillis())
        AdSkipService.running.value = false
        AdSkipService.state.value = AdSkipService.State.IDLE
        AdSkipService.skipCount.value = 0
        AdSkipService.todaySkipCount.value = 0
        AdSkipService.countdownRemain.value = -1
    }

    @Test fun firstLaunchRequiresDisclaimerAgreement() {
        val app = org.robolectric.RuntimeEnvironment.getApplication()
        Prefs.setDisclaimerAccepted(app, false)
        val controller = Robolectric.buildActivity(MainActivity::class.java).setup()
        val activity = controller.get()
        val dialog = org.robolectric.shadows.ShadowDialog.getLatestDialog()
        assertTrue(dialog.isShowing)
        assertFalse(shadowOf(dialog).isCancelable)
        val msg = dialog.findViewById<TextView>(R.id.sheetMessage)!!.text
        assertTrue(msg.contains("仅供个人学习"))
        assertTrue(msg.contains("举报售卖者"))
        assertTrue(msg.contains(GitHubReleases.REPO_URL))

        dialog.findViewById<View>(R.id.sheetSecondary)!!.performClick()
        shadowOf(Looper.getMainLooper()).idle()
        assertFalse(Prefs.isDisclaimerAccepted(app))
        assertTrue(activity.isFinishing)
        controller.pause().stop().destroy()

        val second = Robolectric.buildActivity(MainActivity::class.java).setup()
        val agreeDialog = org.robolectric.shadows.ShadowDialog.getLatestDialog()
        assertTrue(agreeDialog.isShowing)
        agreeDialog.findViewById<View>(R.id.sheetPrimary)!!.performClick()
        shadowOf(Looper.getMainLooper()).idle()
        assertTrue(Prefs.isDisclaimerAccepted(app))
        assertFalse(agreeDialog.isShowing)
        second.pause().stop().destroy()
    }

    private fun render(activity: MainActivity, name: String) {
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(500))
        val root = activity.findViewById<View>(android.R.id.content)
        val image = Bitmap.createBitmap(root.width, root.height, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(image)
        canvas.drawColor(activity.getColor(R.color.canvas))
        root.draw(canvas)
        val previews = File("build/previews").apply { mkdirs() }
        File(previews, "$name.png").outputStream().use { image.compress(Bitmap.CompressFormat.PNG, 100, it) }
        image.recycle()
    }

    @Test fun automaticRemindersAreThrottledAndRecoverFromClockChanges() {
        val policy = UpdateReminders(org.robolectric.RuntimeEnvironment.getApplication())
        val now = 1_800_000_000_000L
        val twoMin = 2 * 60_000L
        val hour = 3_600_000L
        policy.checked(now)
        assertFalse(policy.due(now + twoMin - 1))
        assertTrue(policy.due(now + twoMin))
        assertTrue(policy.due(now - 1))
        policy.prompted("1.0.2", now)
        assertFalse(policy.shouldPrompt("1.0.2", now + 23 * hour))
        assertTrue(policy.shouldPrompt("1.0.2", now + 24 * hour))
        assertTrue(policy.shouldPrompt("1.0.3", now + hour))
        policy.setAutoPromptEnabled(false)
        assertFalse(policy.shouldPrompt("1.0.4", now + 48 * hour))
        assertFalse(policy.shouldNotify("1.0.4", now + 48 * hour))
        policy.setAutoPromptEnabled(true)
        assertTrue(policy.shouldPrompt("1.0.4", now + 48 * hour))
    }

    @Test fun dismissUpdatePermanentlyMutesAutoPromptsButKeepsManualCheck() {
        val controller = Robolectric.buildActivity(MainActivity::class.java).setup()
        val activity = controller.get()
        val release = GitHubReleases.Release("999.0.0", "新版说明", "", 1, null)
        val updates = activity.updates
        assertTrue(UpdateReminders(activity).isAutoPromptEnabled())

        updates.onChecked(release, requested = false)
        val dialog = org.robolectric.shadows.ShadowDialog.getLatestDialog()
        assertTrue(dialog.isShowing)
        assertEquals(activity.getString(R.string.update_never),
            dialog.findViewById<TextView>(R.id.sheetTertiary)!!.text.toString())
        dialog.findViewById<View>(R.id.sheetTertiary)!!.performClick()
        shadowOf(Looper.getMainLooper()).idle()

        assertFalse(UpdateReminders(activity).isAutoPromptEnabled())
        updates.onChecked(release.copy(version = "999.1.0"), requested = false)
        assertFalse(org.robolectric.shadows.ShadowDialog.getLatestDialog().isShowing)
        updates.onChecked(release.copy(version = "999.1.0"), requested = true)
        assertTrue(org.robolectric.shadows.ShadowDialog.getLatestDialog().isShowing)
        org.robolectric.shadows.ShadowDialog.getLatestDialog().dismiss()
        controller.pause().stop().destroy()
    }

    @Test fun foregroundUpdateShowsNotesAndManualChecksCanPromptAgain() {
        val controller = Robolectric.buildActivity(MainActivity::class.java).setup()
        val activity = controller.get()
        val release = GitHubReleases.Release("999.0.0", "新版说明", "", 1, null)
        val updates = activity.updates
        updates.onChecked(release.copy(version = BuildConfig.VERSION_NAME), requested = false)
        assertFalse(org.robolectric.shadows.ShadowDialog.getLatestDialog()?.isShowing == true)
        updates.onChecked(release, requested = false)
        val dialog = org.robolectric.shadows.ShadowDialog.getLatestDialog()
        assertTrue(dialog.isShowing)
        assertTrue(dialog.findViewById<TextView>(R.id.sheetMessage)!!.text.contains("新版说明"))
        assertEquals(activity.getString(R.string.update_confirm),
            dialog.findViewById<TextView>(R.id.sheetPrimary)!!.text.toString())
        dialog.dismiss()
        shadowOf(Looper.getMainLooper()).idle()
        updates.onChecked(release, requested = false)
        assertFalse(org.robolectric.shadows.ShadowDialog.getLatestDialog().isShowing)
        updates.onChecked(release, requested = true)
        assertTrue(org.robolectric.shadows.ShadowDialog.getLatestDialog().isShowing)
        org.robolectric.shadows.ShadowDialog.getLatestDialog().dismiss()
        controller.pause().stop().destroy()
    }

    @Test fun launcherIcon() {
        val controller = Robolectric.buildActivity(MainActivity::class.java).setup()
        val icon = requireNotNull(controller.get().getDrawable(R.mipmap.ic_launcher))
        val image = Bitmap.createBitmap(320, 320, Bitmap.Config.ARGB_8888)
        icon.setBounds(0, 0, image.width, image.height)
        icon.draw(Canvas(image))
        val previews = File("build/previews").apply { mkdirs() }
        File(previews, "launcher.png").outputStream().use { image.compress(Bitmap.CompressFormat.PNG, 100, it) }
        val tile = controller.get().getColor(R.color.icon_tile)
        val top = image.getPixel(160, 32)
        assertTrue(kotlin.math.abs(android.graphics.Color.red(top) - android.graphics.Color.red(tile)) <= 12)
        assertTrue(kotlin.math.abs(android.graphics.Color.green(top) - android.graphics.Color.green(tile)) <= 12)
        assertTrue(kotlin.math.abs(android.graphics.Color.blue(top) - android.graphics.Color.blue(tile)) <= 12)
        val center = image.getPixel(160, 160)
        assertTrue(android.graphics.Color.red(center) > android.graphics.Color.green(center) + 60)
        image.recycle()
        controller.pause().stop().destroy()
    }

    @Test fun standaloneNavigationAndSettings() {
        val controller = Robolectric.buildActivity(MainActivity::class.java).setup()
        val activity = controller.get()
        val nav = activity.findViewById<BottomNavigationView>(R.id.navigation)
        render(activity, "home")
        assertFalse(activity.findViewById<View>(R.id.btnTestSwipe).isEnabled)
        assertFalse(activity.findViewById<View>(R.id.btnTogglePause).isEnabled)
        assertFalse(activity.findViewById<View>(R.id.btnStopService).isEnabled)
        assertEquals(activity.getString(R.string.status_off), activity.findViewById<TextView>(R.id.statusPill).text)
        assertFalse(Prefs.isFeedbackButtonEnabled(activity))
        activity.findViewById<View>(R.id.rowAuto).performClick()
        assertFalse(Prefs.isAutoSwipeEnabled(activity))
        nav.selectedItemId = R.id.navRules
        render(activity, "rules")
        assertTrue(activity.findViewById<View>(R.id.pageRules).isVisible)
        assertFalse(activity.findViewById<View>(R.id.pageHome).isVisible)
        activity.findViewById<View>(R.id.rowSkipStrategy).performClick()
        val strategySheet = org.robolectric.shadows.ShadowDialog.getLatestDialog()
        assertTrue(strategySheet.isShowing)
        val delayBar = strategySheet.findViewById<SeekBar>(R.id.delayBar)!!
        val fallbackBar = strategySheet.findViewById<SeekBar>(R.id.fallbackBar)!!
        assertEquals(0, delayBar.progress)
        assertEquals(1, fallbackBar.progress)
        assertTrue(strategySheet.findViewById<MaterialSwitch>(R.id.switchFastSkip)!!.isChecked)
        assertFalse(delayBar.isEnabled)
        assertFalse(fallbackBar.isEnabled)
        strategySheet.findViewById<MaterialSwitch>(R.id.switchFastSkip)!!.performClick()
        assertFalse(Prefs.isFastSkipEnabled(activity))
        assertTrue(delayBar.isEnabled)
        assertTrue(fallbackBar.isEnabled)
        strategySheet.findViewById<MaterialSwitch>(R.id.switchVisualFallback)!!.performClick()
        assertFalse(Prefs.isVisualAdFallbackEnabled(activity))
        strategySheet.dismiss()

        nav.selectedItemId = R.id.navTools
        render(activity, "tools")
        assertTrue(activity.findViewById<View>(R.id.rowUpdate).isShown)
        activity.findViewById<View>(R.id.rowUpdate).performClick()
        val updateSheet = org.robolectric.shadows.ShadowDialog.getLatestDialog()
        assertTrue(updateSheet.isShowing)
        updateSheet.findViewById<View>(R.id.btnReleases)!!.performClick()
        assertEquals(GitHubReleases.PAGE, shadowOf(activity).nextStartedActivity.dataString)

        activity.findViewById<View>(R.id.rowAboutLegal).performClick()
        val legalSheet = org.robolectric.shadows.ShadowDialog.getLatestDialog()
        legalSheet.findViewById<View>(R.id.sheetPrimary)!!.performClick()
        assertEquals(GitHubReleases.REPO_URL, shadowOf(activity).nextStartedActivity.dataString)

        AdSkipService.clearLogs(activity)
        repeat(120) { AdSkipService.appendLogExternal("log-$it") }
        shadowOf(Looper.getMainLooper()).idle()
        assertEquals(100, AdSkipService.logs.value.size)
        activity.findViewById<View>(R.id.rowLogs).performClick()
        val logDialog = org.robolectric.shadows.ShadowDialog.getLatestDialog()
        assertTrue(logDialog.isShowing)
        logDialog.dismiss()
        AdSkipService.clearLogs(activity)

        activity.findViewById<View>(R.id.rowFeedback).performClick()
        val fbSheet = org.robolectric.shadows.ShadowDialog.getLatestDialog()
        fbSheet.findViewById<MaterialSwitch>(R.id.switchFeedback)!!.performClick()
        assertTrue(Prefs.isFeedbackButtonEnabled(activity))
        fbSheet.findViewById<View>(R.id.btnGitHubIssue)!!.performClick()
        assertEquals(GitHubReleases.ISSUES_URL, shadowOf(activity).nextStartedActivity.dataString)

        controller.recreate()
        val restored = controller.get()
        assertTrue(restored.findViewById<View>(R.id.pageTools).isVisible)
        assertTrue(Prefs.isFeedbackButtonEnabled(restored))
        restored.onBackPressedDispatcher.onBackPressed()
        assertTrue(restored.findViewById<View>(R.id.pageHome).isVisible)
        assertFalse(restored.findViewById<MaterialSwitch>(R.id.switchAuto).isChecked)
        controller.pause().stop().destroy()
    }

    @Test
    @Config(qualifiers = "zh-rCN-w390dp-h844dp-night-xhdpi")
    fun darkModeServiceTransitions() {
        val controller = Robolectric.buildActivity(MainActivity::class.java).setup()
        val activity = controller.get()
        AdSkipService.running.value = true
        AdSkipService.skipCount.value = 128
        AdSkipService.todaySkipCount.value = 18
        render(activity, "night")
        val status = activity.findViewById<TextView>(R.id.statusPill)
        assertEquals(activity.getString(R.string.status_on), status.text)
        assertEquals("18", activity.findViewById<TextView>(R.id.todayCountText).text.toString())
        assertEquals("128", activity.findViewById<TextView>(R.id.countText).text.toString())
        assertTrue(activity.findViewById<View>(R.id.btnTogglePause).isEnabled)
        assertTrue(activity.findViewById<View>(R.id.btnStopService).isEnabled)
        activity.findViewById<View>(R.id.btnTogglePause).performClick()
        assertEquals(activity.getString(R.string.status_paused), status.text)
        activity.findViewById<View>(R.id.btnPrimary).performClick()
        assertTrue(Prefs.isAutoSwipeEnabled(activity))
        AdSkipService.state.value = AdSkipService.State.AD_COUNTDOWN
        AdSkipService.countdownRemain.value = 4
        shadowOf(Looper.getMainLooper()).idle()
        assertEquals(activity.getString(R.string.state_countdown_fmt, 4),
            activity.findViewById<TextView>(R.id.stateText).text)
        controller.pause().stop().destroy()
    }

    @Test
    @Config(qualifiers = "zh-rCN-w320dp-h568dp-mdpi")
    fun narrowScreen() {
        val controller = Robolectric.buildActivity(MainActivity::class.java).setup()
        val activity = controller.get()
        render(activity, "compact")
        val title = activity.findViewById<TextView>(R.id.pageTitle)
        assertEquals(1, title.lineCount)
        assertTrue(activity.findViewById<View>(R.id.pageHome).canScrollVertically(1))
        controller.pause().stop().destroy()
    }

    @Test
    @Config(qualifiers = "zh-rCN-w1024dp-h720dp-land-mdpi")
    fun landscapeTablet() {
        val controller = Robolectric.buildActivity(MainActivity::class.java).setup()
        val activity = controller.get()
        render(activity, "tablet")
        assertEquals(620, activity.findViewById<View>(R.id.contentColumn).width)
        controller.pause().stop().destroy()
    }
}
