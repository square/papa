package papa.internal

import com.google.common.truth.Truth.assertThat
import org.junit.Test
import papa.FrameTimes

class WindowFrameHistoryTest {

  private val results = mutableListOf<FrameTimes>()

  /** Blocks posted with a delay, run by [runDelayed]. */
  private val delayed = mutableListOf<Pair<Long, () -> Unit>>()

  private fun window() = WindowFrameHistory { delayMillis, block -> delayed += delayMillis to block }

  private fun runDelayed() {
    val blocks = delayed.toList()
    delayed.clear()
    blocks.forEach { it.second() }
  }

  @Test
  fun `request matches the frame already reported for the draw`() {
    val window = window()
    window.onFrame(frame(intendedVsync = 100, drawStart = 105, renderThreadDone = 110))

    request(window to 104L, mainThreadDone = 107).start()

    val drawn = results.single() as FrameTimes.Drawn
    assertThat(drawn.mainThreadDoneUptime.inWholeNanoseconds).isEqualTo(107)
    assertThat(drawn.renderThreadDoneUptime.inWholeNanoseconds).isEqualTo(110)
    assertThat(drawn.windowFrames).hasSize(1)
  }

  @Test
  fun `request waits for the frame of the draw`() {
    val window = window()
    // Older frame, drawn before the draw the request is about.
    window.onFrame(frame(intendedVsync = 80, drawStart = 85, renderThreadDone = 90))

    request(window to 104L, mainThreadDone = 107).start()
    assertThat(results).isEmpty()

    window.onFrame(frame(intendedVsync = 100, drawStart = 105, renderThreadDone = 110))
    val drawn = results.single() as FrameTimes.Drawn
    assertThat(drawn.renderThreadDoneUptime.inWholeNanoseconds).isEqualTo(110)
  }

  @Test
  fun `render thread animation frames before the main thread was done are skipped`() {
    val window = window()
    request(window to 104L, mainThreadDone = 107).start()

    // Ripple frame RenderThread drew at the vsync of the main thread's frame.
    window.onFrame(renderThreadFrame(vsync = 100, renderThreadDone = 106))
    assertThat(results).isEmpty()

    window.onFrame(frame(intendedVsync = 100, drawStart = 105, renderThreadDone = 110))
    assertThat((results.single() as FrameTimes.Drawn).renderThreadDoneUptime.inWholeNanoseconds)
      .isEqualTo(110)
  }

  @Test
  fun `main thread frame redrawn by render thread on the next vsync`() {
    val window = window()
    request(window to 104L, mainThreadDone = 107).start()

    // RenderThread had already drawn a frame for vsync 100, so it drops the main thread's frame
    // and draws it on the next vsync instead.
    window.onFrame(renderThreadFrame(vsync = 100, renderThreadDone = 106))
    window.onFrame(renderThreadFrame(vsync = 116, renderThreadDone = 124))

    val drawn = results.single() as FrameTimes.Drawn
    assertThat(drawn.renderThreadDoneUptime.inWholeNanoseconds).isEqualTo(124)
    assertThat(drawn.intendedVsyncUptime.inWholeNanoseconds).isEqualTo(116)
  }

  @Test
  fun `main thread frame drawn with the next main thread frame`() {
    val window = window()
    request(window to 104L, mainThreadDone = 107).start()

    // RenderThread had already drawn a frame for vsync 100 and skipped the main thread's frame.
    window.onFrame(renderThreadFrame(vsync = 100, renderThreadDone = 106))
    window.onFrame(frame(intendedVsync = 116, drawStart = 118, renderThreadDone = 125))

    val drawn = results.single() as FrameTimes.Drawn
    assertThat(drawn.renderThreadDoneUptime.inWholeNanoseconds).isEqualTo(125)
  }

  @Test
  fun `later frame after dropped reports means the report is missing`() {
    val window = window()
    request(window to 104L, mainThreadDone = 107).start()

    window.onFrame(
      frame(intendedVsync = 116, drawStart = 118, renderThreadDone = 125, reportsDroppedBefore = true)
    )

    val missing = results.single() as FrameTimes.FrameMetricsMissing
    assertThat(missing.mainThreadDoneUptime.inWholeNanoseconds).isEqualTo(107)
  }

  @Test
  fun `window whose report was dropped counts as missing when other windows reported`() {
    val activity = window()
    val dialog = window()
    request(activity to 104L, dialog to 106L, mainThreadDone = 109).start()

    activity.onFrame(frame(intendedVsync = 100, drawStart = 105, renderThreadDone = 110))
    dialog.onFrame(
      frame(intendedVsync = 116, drawStart = 118, renderThreadDone = 125, reportsDroppedBefore = true)
    )

    val drawn = results.single() as FrameTimes.Drawn
    assertThat(drawn.renderThreadDoneUptime.inWholeNanoseconds).isEqualTo(110)
    assertThat(drawn.windowFrames).hasSize(1)
    assertThat(drawn.missingWindowCount).isEqualTo(1)
  }

  @Test
  fun `request waits for every window and combines the latest times`() {
    val activity = window()
    val dialog = window()
    request(activity to 104L, dialog to 106L, mainThreadDone = 109).start()

    activity.onFrame(frame(intendedVsync = 100, drawStart = 105, renderThreadDone = 110, present = 133))
    assertThat(results).isEmpty()
    dialog.onFrame(frame(intendedVsync = 100, drawStart = 107, renderThreadDone = 115, present = 150))

    val drawn = results.single() as FrameTimes.Drawn
    assertThat(drawn.renderThreadDoneUptime.inWholeNanoseconds).isEqualTo(115)
    assertThat(drawn.predictedPresentUptime.inWholeNanoseconds).isEqualTo(150)
    assertThat(drawn.windowFrames).hasSize(2)
    assertThat(drawn.missingWindowCount).isEqualTo(0)
  }

  @Test
  fun `window frames are in completion order and the chain flag follows the latest present`() {
    val activity = window()
    val dialog = window()
    request(activity to 104L, dialog to 106L, mainThreadDone = 109).start()

    dialog.onFrame(
      frame(intendedVsync = 100, drawStart = 107, renderThreadDone = 120, present = 150)
    )
    activity.onFrame(
      frame(
        intendedVsync = 100,
        drawStart = 105,
        renderThreadDone = 110,
        present = 133,
        reportsDroppedBefore = true
      )
    )

    val drawn = results.single() as FrameTimes.Drawn
    assertThat(drawn.windowFrames.map { it.renderThreadDoneUptime.inWholeNanoseconds })
      .containsExactly(110L, 120L)
      .inOrder()
    assertThat(drawn.windowFrames[0].isPresentPredictionChainBroken).isTrue()
    // The prediction comes from the dialog, whose chain isn't broken.
    assertThat(drawn.isPresentPredictionChainBroken).isFalse()
  }

  @Test
  fun `timeout completes with the windows reported so far`() {
    val activity = window()
    val dialog = window()
    val request = request(activity to 104L, dialog to 106L, mainThreadDone = 109)
    request.start()
    activity.onFrame(frame(intendedVsync = 100, drawStart = 105, renderThreadDone = 110))

    request.timeout()

    val drawn = results.single() as FrameTimes.Drawn
    assertThat(drawn.windowFrames).hasSize(1)
    assertThat(drawn.missingWindowCount).isEqualTo(1)
    // A late report doesn't complete the request again.
    dialog.onFrame(frame(intendedVsync = 100, drawStart = 107, renderThreadDone = 115))
    assertThat(results).hasSize(1)
  }

  @Test
  fun `timeout without any report is missing frame metrics`() {
    val window = window()
    val request = request(window to 104L, mainThreadDone = 107)
    request.start()

    request.timeout()

    val missing = results.single() as FrameTimes.FrameMetricsMissing
    assertThat(missing.mainThreadDoneUptime.inWholeNanoseconds).isEqualTo(107)
  }

  @Test
  fun `removed window gives up on its pending frame`() {
    val activity = window()
    val dialog = window()
    request(activity to 104L, dialog to 106L, mainThreadDone = 109).start()
    activity.onFrame(frame(intendedVsync = 100, drawStart = 105, renderThreadDone = 110))

    dialog.onWindowRemoved()

    val drawn = results.single() as FrameTimes.Drawn
    assertThat(drawn.windowFrames).hasSize(1)
    assertThat(drawn.missingWindowCount).isEqualTo(1)
  }

  @Test
  fun `frame reported before the removal still counts`() {
    val window = window()
    request(window to 104L, mainThreadDone = 107).start()

    window.onFrame(frame(intendedVsync = 100, drawStart = 105, renderThreadDone = 110))
    window.onWindowRemoved()

    assertThat(results.single()).isInstanceOf(FrameTimes.Drawn::class.java)
  }

  @Test
  fun `request for a draw of a removed window doesn't wait`() {
    val window = window()
    window.onWindowRemoved()

    request(window to 104L, mainThreadDone = 107).start()

    assertThat(results.single()).isInstanceOf(FrameTimes.FrameMetricsMissing::class.java)
  }

  @Test
  fun `window added again waits for its frames`() {
    val window = window()
    window.onWindowRemoved()
    window.onWindowAdded()

    request(window to 104L, mainThreadDone = 107).start()

    assertThat(results).isEmpty()
  }

  @Test
  fun `committed frame not reported within the timeout is missing`() {
    val window = window()
    request(window to 104L, mainThreadDone = 107).start()

    window.onFrameCommitted(drawUptimeNanos = 104)
    assertThat(results).isEmpty()
    assertThat(delayed.single().first).isEqualTo(500L)
    runDelayed()

    assertThat(results.single()).isInstanceOf(FrameTimes.FrameMetricsMissing::class.java)
  }

  @Test
  fun `committed frame reported within the timeout is drawn`() {
    val window = window()
    request(window to 104L, mainThreadDone = 107).start()
    window.onFrameCommitted(drawUptimeNanos = 104)

    window.onFrame(frame(intendedVsync = 100, drawStart = 105, renderThreadDone = 110))
    runDelayed()

    assertThat(results.single()).isInstanceOf(FrameTimes.Drawn::class.java)
  }

  @Test
  fun `request for an already committed draw times out from the request`() {
    val window = window()
    window.onFrameCommitted(drawUptimeNanos = 104)
    assertThat(delayed).isEmpty()

    request(window to 104L, mainThreadDone = 107).start()
    runDelayed()

    assertThat(results.single()).isInstanceOf(FrameTimes.FrameMetricsMissing::class.java)
  }

  @Test
  fun `commit of an earlier draw doesn't give up on a later draw`() {
    val window = window()
    request(window to 104L, mainThreadDone = 107).start()

    window.onFrameCommitted(drawUptimeNanos = 90)

    assertThat(delayed).isEmpty()
    assertThat(results).isEmpty()
  }

  private fun request(
    vararg windowDraws: Pair<WindowFrameHistory, Long>,
    mainThreadDone: Long
  ) = FrameRequest(windowDraws.toList(), mainThreadDone) { results += it }

  private fun frame(
    intendedVsync: Long,
    drawStart: Long,
    renderThreadDone: Long,
    present: Long = renderThreadDone + 20,
    reportsDroppedBefore: Boolean = false
  ) = renderedFrame(
    intendedVsyncNanos = intendedVsync,
    drawStartNanos = drawStart,
    renderThreadDoneNanos = renderThreadDone,
    predictedPresentNanos = present,
    reportsDroppedBefore = reportsDroppedBefore
  )

  /** hwui sets the main thread timestamps of frames RenderThread draws on its own to the vsync. */
  private fun renderThreadFrame(
    vsync: Long,
    renderThreadDone: Long
  ) = frame(intendedVsync = vsync, drawStart = vsync, renderThreadDone = renderThreadDone)
}
