package com.lkjhg.bandbox.feature.remote

import com.lkjhg.bandbox.feature.remote.GestureRecorder.AbortReason
import com.lkjhg.bandbox.feature.remote.GestureRecorder.MotionAction
import com.lkjhg.bandbox.feature.remote.GestureRecorder.PointerSample
import com.lkjhg.bandbox.feature.remote.GestureRecorder.RawPointerSample
import com.lkjhg.bandbox.feature.remote.GestureRecorder.RecorderState
import com.lkjhg.bandbox.feature.remote.GestureRecorder.StartRefusal
import com.lkjhg.bandbox.feature.remote.GestureRecorder.StartResult
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

class GestureRecorderTest {

    @get:Rule
    val tempFolder = TemporaryFolder()

    private class FakeClock(var nowMs: Long = 1_000L) {
        fun get(): Long = nowMs
    }

    private fun testTarget(
        rotation: Int = GestureEngine.Rotation.ROTATION_0,
        packageName: String? = null,
        scope: CaptureScope = CaptureScope.IN_APP_PASS_THROUGH,
    ): MacroTarget = MacroTarget(
        targetId = if (packageName == null) GestureMacroTimeline.BUILTIN_TEST_TARGET_ID else "pkg:$packageName",
        displayName = if (packageName == null) "伴侣触控测试页" else "示例应用",
        packageName = packageName,
        rotation = rotation,
        widthPx = 1080,
        heightPx = 2400,
        scope = scope,
    )

    @Test
    fun captureScopeHonestyEncodesVerifiedVsUnverified() {
        assertTrue(CaptureScope.IN_APP_PASS_THROUGH.isVerified)
        assertFalse(CaptureScope.CROSS_APP_UNVERIFIED.isVerified)
        val crossLimitations = CaptureScope.CROSS_APP_UNVERIFIED.limitations.joinToString("\n")
        assertTrue(crossLimitations.contains("FLAG_WATCH_OUTSIDE_TOUCH"))
        assertTrue(crossLimitations.contains("onMotionEvent"))
        assertTrue(crossLimitations.contains("TouchInteractionController"))
        assertTrue(crossLimitations.contains("MediaProjection"))
    }

    @Test
    fun refusesCrossAppUnverifiedWithoutFakingCapture() {
        val clock = FakeClock()
        val recorder = GestureRecorder(clock = clock::get, overlayAvailable = { true })

        val result = recorder.startRecording(testTarget(scope = CaptureScope.CROSS_APP_UNVERIFIED))
        assertTrue(result is StartResult.Refused)
        assertEquals(StartRefusal.CROSS_APP_UNSUPPORTED, (result as StartResult.Refused).reason)
        assertEquals(RecorderState.IDLE, recorder.snapshot.value.state)
        assertFalse(recorder.isRecordingOrPaused)
    }

    @Test
    fun refusesStartWhenOverlayUnavailableOrNotExplicitOrPlaybackActive() {
        val clock = FakeClock()
        var overlayReady = false
        var playing = false
        val recorder = GestureRecorder(
            clock = clock::get,
            overlayAvailable = { overlayReady },
            playbackActive = { playing },
        )

        val notExplicit = recorder.startRecording(testTarget(), explicitUserAction = false)
        assertEquals(StartRefusal.USER_CONFIRMATION_REQUIRED, (notExplicit as StartResult.Refused).reason)

        val noOverlay = recorder.startRecording(testTarget(), overlayReady = true)
        assertEquals(StartRefusal.OVERLAY_UNAVAILABLE, (noOverlay as StartResult.Refused).reason)

        overlayReady = true
        playing = true
        val conflict = recorder.startRecording(testTarget(), overlayReady = true)
        assertEquals(StartRefusal.PLAYBACK_ACTIVE, (conflict as StartResult.Refused).reason)

        val paramOverlayFalse = recorder.startRecording(testTarget(), overlayReady = false)
        assertEquals(StartRefusal.PLAYBACK_ACTIVE, (paramOverlayFalse as StartResult.Refused).reason)

        playing = false
        val paramOverlayFalseOnly = recorder.startRecording(testTarget(), overlayReady = false)
        assertEquals(StartRefusal.OVERLAY_UNAVAILABLE, (paramOverlayFalseOnly as StartResult.Refused).reason)
        assertEquals(RecorderState.IDLE, recorder.snapshot.value.state)
    }

    @Test
    fun tracksSingleAndMultiPointerGesturesWithAccurateOffsets() {
        val clock = FakeClock(1_000L)
        val recorder = GestureRecorder(clock = clock::get)

        assertEquals(StartResult.Started, recorder.startRecording(testTarget(), nowMs = 1_000L))
        assertTrue(recorder.isRecordingOrPaused)
        assertFalse(recorder.canStartPlayback())
        assertFalse(recorder.canDispatchRemoteCommand())

        // Step 1: tap at 1200..1260 (waitBefore = 200ms, duration = 60ms)
        assertTrue(recorder.feedMotionFrame(MotionAction.DOWN, 0, listOf(PointerSample(0, 0.5f, 0.5f)), 1_200L))
        assertTrue(recorder.feedMotionFrame(MotionAction.UP, 0, listOf(PointerSample(0, 0.5f, 0.5f)), 1_260L))

        // Step 2: staggered 2-finger pinch-out starting at 1560 (waitBefore = 300ms)
        assertTrue(recorder.feedMotionFrame(MotionAction.DOWN, 0, listOf(PointerSample(0, 0.4f, 0.5f)), 1_560L))
        assertTrue(
            recorder.feedMotionFrame(
                MotionAction.POINTER_DOWN,
                1,
                listOf(PointerSample(0, 0.4f, 0.5f), PointerSample(1, 0.6f, 0.5f)),
                1_580L,
            ),
        )
        assertTrue(
            recorder.feedMotionFrame(
                MotionAction.MOVE,
                0,
                listOf(PointerSample(0, 0.25f, 0.5f), PointerSample(1, 0.75f, 0.5f)),
                1_760L,
            ),
        )
        assertTrue(
            recorder.feedMotionFrame(
                MotionAction.POINTER_UP,
                1,
                listOf(PointerSample(0, 0.2f, 0.5f), PointerSample(1, 0.8f, 0.5f)),
                1_810L,
            ),
        )
        assertTrue(
            recorder.feedMotionFrame(
                MotionAction.UP,
                0,
                listOf(PointerSample(0, 0.2f, 0.5f)),
                1_860L,
            ),
        )

        val draft = recorder.stop(nowMs = 1_960L)
        assertNotNull(draft)
        draft!!
        assertEquals(RecorderState.REVIEWING, recorder.snapshot.value.state)
        assertFalse(recorder.isRecordingOrPaused)
        assertEquals(0, draft.discardedIncompleteCount)
        assertEquals(960L, draft.activeElapsedMs)
        assertEquals(2, draft.stepCount)

        val tap = draft.steps[0]
        assertEquals(200L, tap.waitBeforeMs)
        assertEquals(60L, tap.durationMs)
        assertEquals(MacroStrokeKind.TAP, tap.strokes[0].kind)

        val pinch = draft.steps[1]
        assertTrue(pinch.isMultiTouch)
        assertEquals(300L, pinch.waitBeforeMs)
        assertEquals(2, pinch.strokes.size)
        assertEquals(0L, pinch.strokes[0].startOffsetMs)
        assertEquals(300L, pinch.strokes[0].durationMs)
        assertEquals(20L, pinch.strokes[1].startOffsetMs)
        assertEquals(230L, pinch.strokes[1].durationMs)
        assertEquals(300L, pinch.durationMs)
        assertEquals(0.2f, pinch.strokes[0].points.last().nx, 0.0001f)
        assertEquals(0.8f, pinch.strokes[1].points.last().nx, 0.0001f)
        assertEquals(860L, draft.totalDurationMs)
    }

    @Test
    fun pauseStrictlyExcludesDurationInputsAndIncompleteStroke() {
        val clock = FakeClock(1_000L)
        val recorder = GestureRecorder(clock = clock::get)
        assertEquals(StartResult.Started, recorder.startRecording(testTarget(), nowMs = 1_000L))

        // Step 1: 1200..1260
        recorder.feedMotionFrame(MotionAction.DOWN, 0, listOf(PointerSample(0, 0.5f, 0.5f)), 1_200L)
        recorder.feedMotionFrame(MotionAction.UP, 0, listOf(PointerSample(0, 0.5f, 0.5f)), 1_260L)

        // Start a dangling finger right before pausing; pause must discard it!
        recorder.feedMotionFrame(MotionAction.DOWN, 0, listOf(PointerSample(0, 0.1f, 0.1f)), 1_400L)
        assertTrue(recorder.pause(nowMs = 1_500L))
        assertEquals(RecorderState.PAUSED, recorder.snapshot.value.state)
        assertTrue(recorder.isRecordingOrPaused)
        assertEquals(500L, recorder.currentActiveElapsedMs(nowMs = 9_999L))
        assertEquals(1, recorder.snapshot.value.discardedIncompleteCount)

        // Inputs during pause MUST be ignored.
        assertFalse(recorder.feedMotionFrame(MotionAction.DOWN, 0, listOf(PointerSample(0, 0.3f, 0.3f)), 3_000L))
        assertFalse(recorder.feedMotionFrame(MotionAction.UP, 0, listOf(PointerSample(0, 0.3f, 0.3f)), 3_050L))

        // Resume after 5 seconds pause (1500..6500).
        assertTrue(recorder.resume(nowMs = 6_500L))
        assertEquals(RecorderState.RECORDING, recorder.snapshot.value.state)

        // Step 2: 200ms after resume -> waitBeforeMs = (1500 - 1260) + 200 = 440ms.
        recorder.feedMotionFrame(MotionAction.DOWN, 0, listOf(PointerSample(0, 0.2f, 0.3f)), 6_700L)
        recorder.feedMotionFrame(MotionAction.UP, 0, listOf(PointerSample(0, 0.8f, 0.3f)), 6_900L)

        val draft = recorder.stop(nowMs = 7_000L)!!
        assertEquals(1_000L, draft.activeElapsedMs)
        assertEquals(2, draft.stepCount)
        assertEquals(440L, draft.steps[1].waitBeforeMs)
        assertEquals(200L, draft.steps[1].durationMs)
    }

    @Test
    fun stopAndCancelDiscardIncompleteStrokes() {
        val recorder = GestureRecorder(clock = { 1_000L })
        recorder.startRecording(testTarget(), nowMs = 1_000L)

        // Cancelled gesture is discarded.
        recorder.feedMotionFrame(MotionAction.DOWN, 0, listOf(PointerSample(0, 0.5f, 0.5f)), 1_100L)
        recorder.feedMotionFrame(MotionAction.CANCEL, 0, emptyList(), 1_150L)

        // Valid step.
        recorder.feedMotionFrame(MotionAction.DOWN, 0, listOf(PointerSample(0, 0.4f, 0.4f)), 1_200L)
        recorder.feedMotionFrame(MotionAction.UP, 0, listOf(PointerSample(0, 0.4f, 0.4f)), 1_250L)

        // Incomplete gesture when stop() is called.
        recorder.feedMotionFrame(MotionAction.DOWN, 0, listOf(PointerSample(0, 0.9f, 0.9f)), 1_300L)
        val draft = recorder.stop(nowMs = 1_350L)!!
        assertEquals(1, draft.stepCount)
        assertEquals(2, draft.discardedIncompleteCount)
    }

    @Test
    fun rawPointerFrameRejectsOutOfBoundsWithoutClamping() {
        val recorder = GestureRecorder(clock = { 0L })
        recorder.startRecording(testTarget(), nowMs = 0L)

        // Out-of-bounds DOWN must be rejected (never clamped to 0/1).
        assertFalse(
            recorder.feedRawPointerFrame(
                action = MotionAction.DOWN,
                actionPointerId = 0,
                pointersPx = listOf(RawPointerSample(0, -5f, 100f)),
                surfaceWidthPx = 1000,
                surfaceHeightPx = 2000,
                eventTimeMs = 100L,
            ),
        )
        assertTrue(
            recorder.feedRawPointerFrame(
                action = MotionAction.DOWN,
                actionPointerId = 0,
                pointersPx = listOf(RawPointerSample(0, 999f, 0f)),
                surfaceWidthPx = 1000,
                surfaceHeightPx = 2000,
                eventTimeMs = 200L,
            ),
        )
        assertTrue(
            recorder.feedRawPointerFrame(
                action = MotionAction.UP,
                actionPointerId = 0,
                pointersPx = listOf(RawPointerSample(0, 999f, 1999f)),
                surfaceWidthPx = 1000,
                surfaceHeightPx = 2000,
                eventTimeMs = 300L,
            ),
        )

        val draft = recorder.stop(nowMs = 400L)!!
        assertEquals(1, draft.stepCount)
        val pts = draft.steps[0].strokes[0].points
        assertEquals(1f, pts.first().nx, 0.0001f)
        assertEquals(0f, pts.first().ny, 0.0001f)
        assertEquals(1f, pts.last().nx, 0.0001f)
        assertEquals(1f, pts.last().ny, 0.0001f)
    }

    @Test
    fun safetyAbortsDiscardDraftAndNeverAutoResume() {
        var notifiedReason: AbortReason? = null
        val recorder = GestureRecorder(clock = { 100L })
        recorder.setOnAbortedListener { reason, _ -> notifiedReason = reason }

        val scenarios: List<Pair<() -> Unit, AbortReason>> = listOf(
            Pair({ recorder.onDisconnected() }, AbortReason.DISCONNECTED),
            Pair({ recorder.onScreenLockedOrOff() }, AbortReason.SCREEN_LOCKED_OR_OFF),
            Pair({ recorder.onRotationChanged(GestureEngine.Rotation.ROTATION_90) }, AbortReason.ROTATION_CHANGED),
            Pair({ recorder.onOverlayRevoked() }, AbortReason.OVERLAY_UNAVAILABLE),
            Pair({ recorder.onPermissionRevoked() }, AbortReason.PERMISSION_REVOKED),
            Pair({ recorder.onAbnormalExit() }, AbortReason.ABNORMAL_EXIT),
        )

        for ((trigger, expected) in scenarios) {
            notifiedReason = null
            assertEquals(StartResult.Started, recorder.startRecording(testTarget(), nowMs = 100L))
            recorder.feedMotionFrame(MotionAction.DOWN, 0, listOf(PointerSample(0, 0.5f, 0.5f)), 150L)
            recorder.feedMotionFrame(MotionAction.UP, 0, listOf(PointerSample(0, 0.5f, 0.5f)), 200L)
            trigger()
            val snap = recorder.snapshot.value
            assertEquals(RecorderState.ABORTED, snap.state)
            assertEquals(expected, snap.lastAbortReason)
            assertEquals(expected, notifiedReason)
            assertNull(snap.draft)
            assertEquals(0, snap.stepCount)
            assertEquals(0L, snap.activeElapsedMs)
            assertFalse(recorder.resume(nowMs = 300L))
            assertFalse(recorder.isRecordingOrPaused)
        }

        // Target switch abort only triggers when expected packageName is set.
        assertEquals(
            StartResult.Started,
            recorder.startRecording(testTarget(packageName = "com.example.target"), nowMs = 100L),
        )
        recorder.onTargetChanged("com.example.target")
        assertEquals(RecorderState.RECORDING, recorder.snapshot.value.state)
        recorder.onTargetChanged("com.example.other")
        assertEquals(RecorderState.ABORTED, recorder.snapshot.value.state)
        assertEquals(AbortReason.TARGET_SWITCHED, recorder.snapshot.value.lastAbortReason)
    }

    @Test
    fun timelineEditingHelpersStayImmutableAndValidateBounds() {
        val recorder = GestureRecorder(clock = { 100L })
        recorder.startRecording(testTarget(), nowMs = 100L)
        recorder.feedMotionFrame(MotionAction.DOWN, 0, listOf(PointerSample(0, 0.2f, 0.2f)), 150L)
        recorder.feedMotionFrame(MotionAction.UP, 0, listOf(PointerSample(0, 0.2f, 0.2f)), 200L)
        recorder.feedMotionFrame(MotionAction.DOWN, 0, listOf(PointerSample(0, 0.5f, 0.5f)), 500L)
        recorder.feedMotionFrame(MotionAction.UP, 0, listOf(PointerSample(0, 0.5f, 0.5f)), 1_050L)

        val initial = recorder.stop(nowMs = 1_100L)!!
        assertEquals(2, initial.stepCount)
        assertEquals(MacroStrokeKind.LONG_PRESS, initial.steps[1].strokes[0].kind)

        val afterWait = recorder.updateDraftWait(initial.steps[0].stepId, 1_000L)!!
        assertEquals(1_000L, afterWait.steps[0].waitBeforeMs)
        assertEquals(50L, initial.steps[0].waitBeforeMs)

        // Invalid coordinate rejected without clamping.
        assertNull(recorder.updateDraftPoint(initial.steps[0].stepId, 0, 0, 1.2f, 0.5f))
        assertNull(recorder.updateDraftPoint(initial.steps[0].stepId, 0, 0, Float.NaN, 0.5f))

        val afterPoint = recorder.updateDraftPoint(initial.steps[0].stepId, 0, 0, 0.3f, 0.4f)!!
        assertEquals(0.3f, afterPoint.steps[0].strokes[0].points[0].nx, 0.0001f)
        assertEquals(0.4f, afterPoint.steps[0].strokes[0].points[0].ny, 0.0001f)

        val afterDelete = recorder.deleteDraftStep(initial.steps[0].stepId)!!
        assertEquals(1, afterDelete.stepCount)
        assertEquals(850L, afterDelete.totalDurationMs)

        val macro = recorder.buildMacroFromDraft("  查看照片\n详情  ", nowMs = 2_000L)
        assertNotNull(macro)
        assertEquals("查看照片详情", macro!!.name)
        assertTrue(GestureMacroTimeline.validateMacro(macro).ok)

        val summary = macro.toSummary()
        assertEquals(1, summary.stepCount)
        assertEquals("查看照片详情", summary.name)

        recorder.finishReview()
        assertEquals(RecorderState.IDLE, recorder.snapshot.value.state)
        assertNull(recorder.snapshot.value.draft)
    }

    @Test
    fun storePersistsAtomicallyClearsTempFilesAndRejectsTraversal() {
        val dir = tempFolder.newFolder("remote_macros")
        File(dir, "stale.json.tmp").writeText("partial")
        File(dir, ".draft-crash").writeText("temp")
        File(dir, "broken.json").writeText("{not-valid")

        val store = GestureMacroStore(dir)
        assertFalse(File(dir, "stale.json.tmp").exists())
        assertFalse(File(dir, ".draft-crash").exists())
        assertTrue(store.macros.value.isEmpty())

        val macro = GestureMacro(
            id = "mc-test-01",
            name = "双指放大演示",
            target = testTarget(packageName = "com.example.gallery"),
            steps = listOf(
                MacroStep(
                    stepId = "st-1",
                    waitBeforeMs = 150L,
                    label = "打开",
                    strokes = listOf(
                        MacroStroke(
                            pointerId = 0,
                            startOffsetMs = 0L,
                            points = listOf(
                                TouchPoint(0.5f, 0.5f, 0L),
                                TouchPoint(0.5f, 0.5f, 60L),
                            ),
                            durationMs = 60L,
                        ),
                    ),
                ),
            ),
            createdAtMs = 1_000L,
            updatedAtMs = 1_000L,
        )

        val saveRes = store.save(macro)
        assertTrue(saveRes is GestureMacroStore.SaveResult.Ok)
        assertFalse(File(dir, "mc-test-01.json.tmp").exists())

        // Reload in a new store instance.
        val reloaded = GestureMacroStore(dir)
        val fetched = reloaded.get("mc-test-01")
        assertNotNull(fetched)
        assertEquals("双指放大演示", fetched!!.name)
        assertEquals(1, fetched.stepCount)
        assertEquals("打开", fetched.steps[0].label)

        // Summaries must stay lightweight (no coords / packageName fields).
        assertEquals(1, reloaded.summaries().size)
        assertEquals("mc-test-01", reloaded.summaries()[0].id)

        // Rename & delete.
        val renamed = reloaded.rename("mc-test-01", "新名称", nowMs = 2_000L)
        assertTrue(renamed is GestureMacroStore.SaveResult.Ok)
        assertEquals("新名称", reloaded.get("mc-test-01")?.name)

        // Path traversal rejected.
        assertNull(reloaded.get("../evil"))
        assertFalse(reloaded.delete("../evil"))
        assertTrue(reloaded.save(macro.copy(id = "../evil")) is GestureMacroStore.SaveResult.Error)

        assertTrue(reloaded.delete("mc-test-01"))
        assertNull(reloaded.get("mc-test-01"))
    }
}
