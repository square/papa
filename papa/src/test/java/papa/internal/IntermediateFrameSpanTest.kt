package papa.internal

import com.google.common.truth.Truth.assertThat
import org.junit.Test

class IntermediateFrameSpanTest {

  private val span = IntermediateFrameSpan(startNanos = 1_000)

  @Test
  fun `counts the frames drawn between the start and the end`() {
    span.onFrame(frame(intendedVsync = 980, drawStart = 990))
    span.onFrame(frame(intendedVsync = 1_000, drawStart = 1_005))
    span.onFrame(frame(intendedVsync = 1_016, drawStart = 1_020))
    span.end(endNanos = 1_036)
    // The frame that showed the result.
    span.onFrame(frame(intendedVsync = 1_032, drawStart = 1_036))

    assertThat(span.toIntermediateFrames().count).isEqualTo(2)
  }

  @Test
  fun `frame drawn before the end but reported after it counts`() {
    span.end(endNanos = 1_036)
    span.onFrame(frame(intendedVsync = 1_016, drawStart = 1_020))

    assertThat(span.toIntermediateFrames().count).isEqualTo(1)
  }

  @Test
  fun `render thread frames are placed by their vsync`() {
    // A ripple frame RenderThread drew on its own, at a vsync after the start.
    span.onFrame(frame(intendedVsync = 1_016, drawStart = 1_016))
    // And one at a vsync before the start, even though it completed after it.
    span.onFrame(frame(intendedVsync = 984, drawStart = 984, renderThreadDone = 1_010))
    span.end(endNanos = 1_036)

    assertThat(span.toIntermediateFrames().count).isEqualTo(1)
  }

  @Test
  fun `janky frames and missed vsyncs exclude first draws`() {
    // Completed 24 ns after its 16 ns deadline: 2 vsyncs late.
    span.onFrame(frame(intendedVsync = 1_000, drawStart = 1_005, renderThreadDone = 1_040))
    // On time.
    span.onFrame(frame(intendedVsync = 1_048, drawStart = 1_050, renderThreadDone = 1_060))
    // A new window's first draw, 3 vsyncs late.
    span.onFrame(
      frame(intendedVsync = 1_064, drawStart = 1_070, renderThreadDone = 1_120, isFirstDraw = true)
    )
    span.end(endNanos = 2_000)

    val intermediateFrames = span.toIntermediateFrames()
    assertThat(intermediateFrames.count).isEqualTo(3)
    assertThat(intermediateFrames.jankyCount).isEqualTo(1)
    assertThat(intermediateFrames.missedVsyncCount).isEqualTo(2)
  }

  @Test
  fun `longest is the frame with the longest intended vsync to frame completed`() {
    span.onFrame(frame(intendedVsync = 1_000, drawStart = 1_005, renderThreadDone = 1_040))
    span.onFrame(
      frame(intendedVsync = 1_048, drawStart = 1_050, renderThreadDone = 1_120, isFirstDraw = true)
    )
    span.onFrame(frame(intendedVsync = 1_128, drawStart = 1_130, renderThreadDone = 1_140))
    span.end(endNanos = 2_000)

    val longest = span.toIntermediateFrames().longest!!
    assertThat(longest.intendedVsyncUptime.inWholeNanoseconds).isEqualTo(1_048)
    assertThat(longest.isFirstDraw).isTrue()
  }

  @Test
  fun `missing count sums the dropped reports`() {
    span.onFrame(frame(intendedVsync = 1_000, drawStart = 1_005, droppedReportsBefore = 2))
    span.onFrame(frame(intendedVsync = 1_064, drawStart = 1_070, droppedReportsBefore = 1))
    span.end(endNanos = 2_000)

    assertThat(span.toIntermediateFrames().missingCount).isEqualTo(3)
  }

  @Test
  fun `no frame means no longest frame`() {
    span.end(endNanos = 2_000)

    val intermediateFrames = span.toIntermediateFrames()
    assertThat(intermediateFrames.count).isEqualTo(0)
    assertThat(intermediateFrames.longest).isNull()
  }

  @Test
  fun `long running interaction keeps counting frames past the pending limit`() {
    repeat(1_000) { index ->
      val vsync = 1_000L + 16L * index
      span.onFrame(frame(intendedVsync = vsync, drawStart = vsync + 5))
    }
    span.end(endNanos = 1_000L + 16L * 1_000)

    assertThat(span.toIntermediateFrames().count).isEqualTo(1_000)
  }

  private fun frame(
    intendedVsync: Long,
    drawStart: Long,
    renderThreadDone: Long = drawStart + 8,
    isFirstDraw: Boolean = false,
    droppedReportsBefore: Int = 0
  ) = renderedFrame(
    intendedVsyncNanos = intendedVsync,
    drawStartNanos = drawStart,
    renderThreadDoneNanos = renderThreadDone,
    isFirstDraw = isFirstDraw,
    droppedReportsBefore = droppedReportsBefore
  )
}
