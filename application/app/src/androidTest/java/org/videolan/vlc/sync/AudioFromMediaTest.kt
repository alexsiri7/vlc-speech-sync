/*
 * ************************************************************************
 *  AudioFromMediaTest.kt
 * *************************************************************************
 * Copyright © 2026 VLC authors and VideoLAN
 *
 * This program is free software; you can redistribute it and/or modify
 * it under the terms of the GNU General Public License as published by
 * the Free Software Foundation; either version 2 of the License, or
 * (at your option) any later version.
 *
 * This program is distributed in the hope that it will be useful,
 * but WITHOUT ANY WARRANTY; without even the implied warranty of
 * MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE.  See the
 * GNU General Public License for more details.
 *
 * You should have received a copy of the GNU General Public License
 * along with this program; if not, write to the Free Software
 * Foundation, Inc., 51 Franklin Street, Fifth Floor, Boston MA 02110-1301, USA.
 * **************************************************************************
 */

package org.videolan.vlc.sync

import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.SystemClock
import android.view.KeyEvent
import androidx.core.net.toUri
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.rule.GrantPermissionRule
import androidx.test.runner.lifecycle.ActivityLifecycleMonitorRegistry
import androidx.test.runner.lifecycle.Stage
import androidx.test.uiautomator.By
import androidx.test.uiautomator.BySelector
import androidx.test.uiautomator.Configurator
import androidx.test.uiautomator.UiDevice
import androidx.test.uiautomator.Until
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.videolan.tools.Settings
import org.videolan.vlc.PlaybackService
import org.videolan.vlc.R
import org.videolan.vlc.StartActivity
import org.videolan.vlc.gui.video.VideoPlayerActivity
import java.io.File
import java.util.regex.Pattern
import kotlin.math.abs

private const val VIDEO = "/speech.mkv"
private const val SILENT_VIDEO = "/silence.mkv"
private const val LATE_SUBTITLES = "/late_2s.srt"
private const val EARLY_SUBTITLES = "/early_2s.srt"
private const val FIRST_SPEECH_MS = 20_900L

/** The player's clock moves back and forth by this much on a slow emulator. */
private const val CLOCK_JITTER_MS = 3_000L

private const val MAX_ARROW_PRESSES = 12

/**
 * Syncs subtitles with speech, on streams and local files.
 */
@RunWith(AndroidJUnit4::class)
class AudioFromMediaTest {
    /** The player asks for it before it opens any media, streams included. */
    @Rule
    @JvmField
    val storagePermission: GrantPermissionRule = GrantPermissionRule.grant("android.permission.READ_EXTERNAL_STORAGE")

    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val context = instrumentation.targetContext
    private val device = UiDevice.getInstance(instrumentation)
    private lateinit var server: StreamServer

    private val service get() = checkNotNull(PlaybackService.instance) { "The player is not running" }

    @Before
    fun openStream() {
        server = StreamServer(listOf(VIDEO, SILENT_VIDEO, LATE_SUBTITLES, EARLY_SUBTITLES).associateWith(::asset))
        openStreamFromAnotherApp()
    }

    @After
    fun closeStream() {
        PlaybackService.instance?.run { instrumentation.runOnMainSync { stop() } }
        server.close()
    }

    @Test
    fun firstSync_requestsNoPermissionAndPlaybackContinues() {
        startSync()

        assertPlaybackContinuesInPlayer()
        val permissions = context.packageManager.getPackageInfo(context.packageName, PackageManager.GET_PERMISSIONS).requestedPermissions.orEmpty()
        assertFalse(permissions.contains("android.permission.RECORD_AUDIO"))
    }

    @Test
    fun streamThatCannotBeOpenedAgain_isReportedAndLeftAsItWas() {
        val delay = service.spuDelay
        server.refusedPath = VIDEO
        startSync()

        val told = device.wait(Until.hasObject(By.text(Pattern.compile("(?is).*stream can( ?no|['’])t be synced.*"))), 30_000)
        assertTrue("The viewer is not told that this stream cannot be synced", told)
        assertPlaybackContinuesInPlayer()
        assertEquals(delay, service.spuDelay)
    }

    @Test
    fun streamHandedOffFromAnotherApp_isSyncedSteppedAndCancelled() = assertSyncedSteppedAndCancelled(-2_000_000, -12_000_000)

    @Test
    fun streamWithEarlySubtitles_isSyncedSteppedAndCancelled() {
        openAnotherStream(VIDEO, EARLY_SUBTITLES)
        assertSyncedSteppedAndCancelled(2_000_000, -8_000_000)
    }

    @Test
    fun streamWithoutSpeech_isReportedAndLeftAsItWas() {
        openAnotherStream(SILENT_VIDEO, LATE_SUBTITLES)
        assertNoSpeechFound()
    }

    @Test
    fun localFile_isSyncedSteppedAndCancelled() {
        openLocalFile(VIDEO, LATE_SUBTITLES)
        assertSyncedSteppedAndCancelled(-2_000_000, -12_000_000)
    }

    @Test
    fun localFileWithEarlySubtitles_isSyncedSteppedAndCancelled() {
        openLocalFile(VIDEO, EARLY_SUBTITLES)
        assertSyncedSteppedAndCancelled(2_000_000, -8_000_000)
    }

    @Test
    fun localFileWithoutSpeech_isReportedAndLeftAsItWas() {
        openLocalFile(SILENT_VIDEO, LATE_SUBTITLES)
        assertNoSpeechFound()
    }

    @Test
    fun remoteOnly_syncsStepsConfirmsAndCancels() = assertSyncedFromPlayback(
            // Android can use up the first key press after a touch to leave its touch mode
            showPlayerControls = {
                waitFor(10_000) {
                    device.pressDPadDown()
                    device.wait(Until.hasObject(control("player_overlay_tracks")), 1_000)
                }
            },
            select = ::selectByRemote,
            assertFocusOn = { assertTrue("The focus is not on $it", device.wait(Until.hasObject(control(it).focused(true)), 5_000)) }
    )

    @Test
    fun touchOnly_syncsStepsConfirmsAndCancels() = assertSyncedFromPlayback(
            showPlayerControls = { device.click(device.displayWidth / 2, device.displayHeight / 2) },
            select = { find(it).click() }
    )

    /** Everything a viewer does, from the open video to the end of a sync, with one way of input. */
    private fun assertSyncedFromPlayback(showPlayerControls: () -> Unit, select: (BySelector) -> Unit, assertFocusOn: (String) -> Unit = {}) {
        // The test seeks, which the stream does not support
        openLocalFile(VIDEO, LATE_SUBTITLES)
        withLastingPlayerControls {
            showPlayerControls()
            select(control("player_overlay_tracks"))
            select(control("track_more").hasAncestor(control("subtitle_tracks")))
            select(By.focusable(true).hasChild(By.text(context.getString(R.string.spu_delay))))
            find(control("speech_sync_start"))

            syncFromTheStart(select)
            assertFocusOn("speech_sync_confirm")
            select(control("speech_sync_next"))
            assertChosenLine("Second line", -12_000_000)
            assertFocusOn("speech_sync_next")
            select(control("speech_sync_previous"))
            assertChosenLine("First line", -2_000_000)
            assertFocusOn("speech_sync_previous")
            select(control("speech_sync_confirm"))
            find(control("speech_sync_start"))
            val confirmedDelay = service.spuDelay
            assertDelay("the confirm", -2_000_000)

            syncFromTheStart(select)
            // The first line gives the confirmed delay again, so a cancel from there would prove nothing
            select(control("speech_sync_next"))
            assertChosenLine("Second line", -12_000_000)
            select(control("speech_sync_cancel"))
            assertTrue("Delay after the cancel: ${service.spuDelay} us", waitFor(5_000) { service.spuDelay == confirmedDelay })
        }
    }

    private fun syncFromTheStart(select: (BySelector) -> Unit) {
        instrumentation.runOnMainSync { service.seek(0) }
        check(waitFor(10_000) { service.getTime() < FIRST_SPEECH_MS }) { "The video did not go back to its start" }
        select(control("speech_sync_start"))
        assertChosenLine("First line", -2_000_000, 60_000)
    }

    /**
     * Keeps the player's controls on screen: on a slow device they hide before UiAutomator finds them.
     * They update all the time, so UiAutomator must not wait long for a quiet screen, or the video ends first.
     */
    private fun withLastingPlayerControls(block: () -> Unit) {
        val hudDelay = Settings.videoHudDelay
        val configurator = Configurator.getInstance()
        val idleTimeout = configurator.waitForIdleTimeout
        Settings.videoHudDelay = -1
        configurator.waitForIdleTimeout = 1_000
        try {
            block()
        } finally {
            Settings.videoHudDelay = hudDelay
            configurator.waitForIdleTimeout = idleTimeout
        }
    }

    /** Moves the focus onto [target] with the arrow keys, wherever the layout of this screen puts it, then presses OK. */
    private fun selectByRemote(target: BySelector) {
        repeat(MAX_ARROW_PRESSES) {
            val to = find(target).visibleBounds
            val from = device.findObject(By.focused(true).pkg(context.packageName))?.visibleBounds
            if (from == to) {
                device.pressDPadCenter()
                return
            }
            device.pressKeyCode(when {
                from == null || to.top >= from.bottom -> KeyEvent.KEYCODE_DPAD_DOWN
                to.bottom <= from.top -> KeyEvent.KEYCODE_DPAD_UP
                to.centerX() < from.centerX() -> KeyEvent.KEYCODE_DPAD_LEFT
                else -> KeyEvent.KEYCODE_DPAD_RIGHT
            })
        }
        throw AssertionError("The arrow keys do not reach $target")
    }

    private fun assertSyncedSteppedAndCancelled(firstLineDelayUs: Long, secondLineDelayUs: Long) {
        val delay = service.spuDelay
        startSync()

        assertChosenLine("First line", firstLineDelayUs, 60_000)
        press("speech_sync_next")
        assertChosenLine("Second line", secondLineDelayUs)
        press("speech_sync_previous")
        assertChosenLine("First line", firstLineDelayUs)
        press("speech_sync_cancel")
        assertTrue("Delay after the cancel: ${service.spuDelay} us", waitFor(5_000) { service.spuDelay == delay })
    }

    private fun assertNoSpeechFound() {
        val delay = service.spuDelay
        startSync()

        assertTrue("The viewer is not told that no speech was found", device.wait(Until.hasObject(By.text("No speech found")), 60_000))
        assertEquals(delay, service.spuDelay)
    }

    private fun press(control: String) = find(control(control)).click()

    private fun control(name: String) = By.res(context.packageName, name)

    private fun find(target: BySelector) = checkNotNull(device.wait(Until.findObject(target), 10_000)) { "Not on screen: $target" }

    private fun assertChosenLine(text: String, delayUs: Long, timeoutMs: Long = 20_000) {
        assertTrue("The line \"$text\" is not shown", device.wait(Until.hasObject(By.text(text)), timeoutMs))
        assertDelay("\"$text\"", delayUs)
    }

    private fun assertDelay(after: String, delayUs: Long) =
            assertTrue("Delay after $after: ${service.spuDelay} us", abs(service.spuDelay - delayUs) <= 200_000)

    private fun asset(path: String) = instrumentation.context.assets.open("speech_sync$path").use { it.readBytes() }

    private fun openStreamFromAnotherApp() = openInPlayer(server.url(VIDEO).toUri(), server.url(LATE_SUBTITLES)) { setPackage(context.packageName) }

    private fun openAnotherStream(video: String, subtitles: String) {
        closePlayer()
        // From the start, or the player resumes where it was closed
        openInPlayer(server.url(video).toUri(), server.url(subtitles)) { setPackage(context.packageName).putExtra("from_start", true) }
    }

    private fun openLocalFile(video: String, subtitles: String) {
        val folder = checkNotNull(context.getExternalFilesDir(null))
        val (videoFile, subtitlesFile) = listOf(video, subtitles).map { path -> File(folder, path).apply { writeBytes(asset(path)) } }
        closePlayer()
        // An explicit component, or Android refuses a file address. From the start, or the player resumes where the last run ended.
        openInPlayer(Uri.fromFile(videoFile), subtitlesFile.path) { setClass(context, StartActivity::class.java).putExtra("from_start", true) }
    }

    private fun closePlayer() {
        instrumentation.runOnMainSync { service.stop() }
        check(waitFor(30_000) { resumedPlayer() == null }) { "The last video is still on screen" }
    }

    private fun openInPlayer(video: Uri, subtitles: String, target: Intent.() -> Unit) {
        context.startActivity(Intent(Intent.ACTION_VIEW).apply {
            target()
            setDataAndType(video, "video/*")
            putExtra("subtitles_location", subtitles)
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        })
        check(waitFor(300_000) { PlaybackService.instance?.run { isPlaying && getTime() > 0 && spuTrack != "-1" } == true }) {
            "The video did not start with its subtitles"
        }
    }

    /** Presses the control that starts a sync, in the player's subtitle delay panel. */
    private fun startSync() {
        val player = checkNotNull(resumedPlayer()) { "The video player is not on screen" }
        instrumentation.runOnMainSync { player.delayDelegate.showSubsDelaySetting() }
        check(device.wait(Until.hasObject(By.res(context.packageName, "delay_textinfo")), 30_000)) { "The subtitle delay panel did not open" }
        val start = device.wait(Until.findObject(By.res(context.packageName, "speech_sync_start")), 5_000)
        assertNotNull("The subtitle delay panel has no speech_sync_start control", start)
        start.click()
        check(service.getTime() < FIRST_SPEECH_MS) { "The sync started too late to hear the first line" }
    }

    /** The player, unless something is in front of it: a permission prompt pauses it. */
    private fun resumedPlayer(): VideoPlayerActivity? {
        var player: VideoPlayerActivity? = null
        instrumentation.runOnMainSync {
            player = ActivityLifecycleMonitorRegistry.getInstance().getActivitiesInStage(Stage.RESUMED).filterIsInstance<VideoPlayerActivity>().singleOrNull()
        }
        return player
    }

    /** Playback runs on without stopping or jumping, and no permission prompt or other app takes over the screen. */
    private fun assertPlaybackContinuesInPlayer() {
        val startedAt = SystemClock.elapsedRealtime()
        val startTime = service.getTime()
        var lastTime = startTime
        while (SystemClock.elapsedRealtime() - startedAt < 10_000) {
            assertNotNull("Something took over the screen from the player", resumedPlayer())
            assertTrue("Playback stopped", service.isPlaying)
            val time = service.getTime()
            val played = SystemClock.elapsedRealtime() - startedAt
            assertTrue("Playback jumped back from $lastTime to $time ms", time >= lastTime - CLOCK_JITTER_MS)
            assertTrue("Playback jumped from $startTime to $time ms in $played ms", time - startTime <= played + CLOCK_JITTER_MS)
            lastTime = maxOf(lastTime, time)
            SystemClock.sleep(250)
        }
        assertTrue("Playback only advanced from $startTime to $lastTime ms in 10 s", lastTime - startTime >= 5_000)
    }

    private fun waitFor(timeoutMs: Long, condition: () -> Boolean): Boolean {
        val end = SystemClock.elapsedRealtime() + timeoutMs
        while (!condition()) {
            if (SystemClock.elapsedRealtime() > end) return false
            SystemClock.sleep(200)
        }
        return true
    }
}
