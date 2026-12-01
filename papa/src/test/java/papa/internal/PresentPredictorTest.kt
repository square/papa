package papa.internal

import com.google.common.truth.Truth.assertThat
import org.junit.Test

class PresentPredictorTest {

  // 60 Hz, hardware vsync 1 ms before the app vsync, 1 period presentation deadline.
  private val display = DisplayTiming(
    refreshPeriodNanos = PERIOD,
    appVsyncOffsetNanos = 1.ms,
    presentationDeadlineNanos = PERIOD
  )

  @Test
  fun `hardware vsync grid is offset from the intended vsync`() {
    val intendedVsync = 1_000.ms

    assertThat(display.firstHardwareVsyncAtOrAfter(intendedVsync, intendedVsync))
      .isEqualTo(intendedVsync - 1.ms + PERIOD)
    assertThat(display.firstHardwareVsyncAtOrAfter(intendedVsync, intendedVsync - 1.ms))
      .isEqualTo(intendedVsync - 1.ms)
    assertThat(display.firstHardwareVsyncAtOrAfter(intendedVsync, intendedVsync - 2.ms))
      .isEqualTo(intendedVsync - 1.ms)
    assertThat(display.firstHardwareVsyncAtOrAfter(intendedVsync, intendedVsync + 3 * PERIOD))
      .isEqualTo(intendedVsync - 1.ms + 4 * PERIOD)
  }

  @Test
  fun `frame is presented at the first hardware vsync after its presentation deadline`() {
    val intendedVsync = 1_000.ms
    val hardwareVsync = intendedVsync - 1.ms

    val present = PresentPredictor().predict(
      intendedVsyncNanos = intendedVsync,
      frameCompletedNanos = intendedVsync + 6.ms,
      display = display,
      chainBroken = false,
      latchSlackNanos = 0
    )

    // Completed at +6 ms, plus a 16.7 ms deadline: past the next hardware vsync, so the one after.
    assertThat(present).isEqualTo(hardwareVsync + 2 * PERIOD)
  }

  @Test
  fun `latch slack lets a frame completed slightly late make the vsync`() {
    val intendedVsync = 1_000.ms
    val hardwareVsync = intendedVsync - 1.ms
    // Done 1 ms after the latest time that makes hardwareVsync + 2 periods.
    val frameCompleted = hardwareVsync + PERIOD + 1.ms

    val withoutSlack = PresentPredictor()
      .predict(intendedVsync, frameCompleted, display, chainBroken = false, latchSlackNanos = 0)
    val withSlack = PresentPredictor()
      .predict(intendedVsync, frameCompleted, display, chainBroken = false, latchSlackNanos = 1.5.ms)

    assertThat(withoutSlack).isEqualTo(hardwareVsync + 3 * PERIOD)
    assertThat(withSlack).isEqualTo(hardwareVsync + 2 * PERIOD)
  }

  @Test
  fun `frames queued behind each other are presented one vsync apart`() {
    val predictor = PresentPredictor()
    val firstVsync = 1_000.ms
    // Two frames scheduled one vsync apart, both completing in the same period.
    val first = predictor.predict(firstVsync, firstVsync + 14.ms, display, chainBroken = false, latchSlackNanos = 0)
    val second = predictor.predict(
      firstVsync + PERIOD,
      firstVsync + 15.ms,
      display,
      chainBroken = false,
      latchSlackNanos = 0
    )

    assertThat(second).isEqualTo(first + PERIOD)
  }

  @Test
  fun `broken chain ignores the previous frame`() {
    val predictor = PresentPredictor()
    val firstVsync = 1_000.ms
    val first = predictor.predict(firstVsync, firstVsync + 14.ms, display, chainBroken = false, latchSlackNanos = 0)
    val second = predictor.predict(
      firstVsync + PERIOD,
      firstVsync + 15.ms,
      display,
      chainBroken = true,
      latchSlackNanos = 0
    )

    assertThat(second).isEqualTo(first)
  }

  @Test
  fun `idle window predicts from its own frame`() {
    val predictor = PresentPredictor()
    predictor.predict(1_000.ms, 1_006.ms, display, chainBroken = false, latchSlackNanos = 0)
    val later = predictor.predict(2_000.ms, 2_006.ms, display, chainBroken = false, latchSlackNanos = 0)

    assertThat(later).isEqualTo(2_000.ms - 1.ms + 2 * PERIOD)
  }

  private companion object {
    const val PERIOD = 16_666_667L
    val Int.ms: Long get() = this * 1_000_000L
    val Double.ms: Long get() = (this * 1_000_000L).toLong()
  }
}
