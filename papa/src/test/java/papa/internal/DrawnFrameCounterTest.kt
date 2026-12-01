package papa.internal

import com.google.common.truth.Truth.assertThat
import org.junit.Test

class DrawnFrameCounterTest {

  private val counter = DrawnFrameCounter()

  @Test
  fun `no frame drawn since mark`() {
    val mark = counter.mark()

    assertThat(counter.framesDrawnSince(mark)).isEqualTo(0)
  }

  @Test
  fun `windows drawing in the same frame count once`() {
    val mark = counter.mark()

    drawFrame(windows = 3)

    assertThat(counter.framesDrawnSince(mark)).isEqualTo(1)
  }

  @Test
  fun `each frame with a draw counts`() {
    val mark = counter.mark()

    drawFrame()
    drawFrame()
    drawFrame()

    assertThat(counter.framesDrawnSince(mark)).isEqualTo(3)
  }

  @Test
  fun `frame already drawing when marked counts if a window drew after the mark`() {
    // Window A draws, then the interaction starts, then window B draws, in the same frame.
    assertThat(counter.onWindowDrew()).isTrue()
    val mark = counter.mark()
    assertThat(counter.onWindowDrew()).isFalse()
    counter.onFrameEnd()

    assertThat(counter.framesDrawnSince(mark)).isEqualTo(1)
  }

  @Test
  fun `frame already drawing when marked does not count if no window drew after the mark`() {
    counter.onWindowDrew()
    val mark = counter.mark()
    counter.onFrameEnd()

    assertThat(counter.framesDrawnSince(mark)).isEqualTo(0)
    drawFrame()
    assertThat(counter.framesDrawnSince(mark)).isEqualTo(1)
  }

  @Test
  fun `frame drawn before the mark does not count`() {
    drawFrame()
    val mark = counter.mark()

    assertThat(counter.framesDrawnSince(mark)).isEqualTo(0)
    drawFrame()
    assertThat(counter.framesDrawnSince(mark)).isEqualTo(1)
  }

  @Test
  fun `long interactions keep counting`() {
    drawFrame()
    val mark = counter.mark()

    repeat(1000) { drawFrame() }

    assertThat(counter.framesDrawnSince(mark)).isEqualTo(1000)
  }

  @Test
  fun `frame already drawing when marked still counts after many frames`() {
    counter.onWindowDrew()
    val mark = counter.mark()
    counter.onWindowDrew()
    counter.onFrameEnd()

    repeat(1000) { drawFrame() }

    assertThat(counter.framesDrawnSince(mark)).isEqualTo(1001)
  }

  private fun drawFrame(windows: Int = 1) {
    repeat(windows) { counter.onWindowDrew() }
    counter.onFrameEnd()
  }
}
