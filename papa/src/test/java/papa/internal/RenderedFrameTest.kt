package papa.internal

import com.google.common.truth.Truth.assertThat
import org.junit.Test

class RenderedFrameTest {

  @Test
  fun `frame completed by its deadline missed no vsync`() {
    val frame = frameCompletedAfterVsync(16)

    assertThat(frame.missedVsyncCount).isEqualTo(0)
  }

  @Test
  fun `frame completed right after its deadline missed one vsync`() {
    val frame = frameCompletedAfterVsync(17)

    assertThat(frame.missedVsyncCount).isEqualTo(1)
  }

  @Test
  fun `frame completed one period after its deadline missed one vsync`() {
    val frame = frameCompletedAfterVsync(32)

    assertThat(frame.missedVsyncCount).isEqualTo(1)
  }

  @Test
  fun `main thread busy for several periods past the intended vsync missed several vsyncs`() {
    val frame = frameCompletedAfterVsync(100)

    assertThat(frame.missedVsyncCount).isEqualTo(6)
  }

  @Test
  fun `window frame has the window title and the missed vsyncs`() {
    val windowFrame = renderedFrame(
      intendedVsyncNanos = 1_000,
      drawStartNanos = 1_005,
      renderThreadDoneNanos = 1_040,
      windowTitle = "com.example/com.example.MainActivity"
    ).toWindowFrame()

    assertThat(windowFrame.windowTitle).isEqualTo("com.example/com.example.MainActivity")
    assertThat(windowFrame.missedVsyncCount).isEqualTo(2)
    assertThat(windowFrame.layoutMeasure.inWholeNanoseconds).isEqualTo(5)
  }

  @Test
  fun `window frame has when its report arrived`() {
    val windowFrame = renderedFrame(
      intendedVsyncNanos = 1_000,
      drawStartNanos = 1_005,
      renderThreadDoneNanos = 1_040,
      reportedNanos = 1_090
    ).toWindowFrame()

    assertThat(windowFrame.reportedUptime.inWholeNanoseconds).isEqualTo(1_090)
  }

  private fun frameCompletedAfterVsync(nanos: Long) = renderedFrame(
    intendedVsyncNanos = 1_000,
    drawStartNanos = 1_001,
    renderThreadDoneNanos = 1_000 + nanos,
    deadlineNanos = 16,
    refreshPeriodNanos = 16
  )
}
