package papa.internal

import kotlin.math.max

/**
 * A display's vsync timing, from [android.view.Display]. Hardware vsyncs come
 * [appVsyncOffsetNanos] before the app's vsyncs, every [refreshPeriodNanos].
 */
internal class DisplayTiming(
  val refreshPeriodNanos: Long,
  val appVsyncOffsetNanos: Long,
  /** How long before a hardware vsync a buffer must be done to be presented at it. */
  val presentationDeadlineNanos: Long
) {
  /**
   * The first hardware vsync at or after [timeNanos], on the grid of the vsync a frame was
   * scheduled for.
   */
  fun firstHardwareVsyncAtOrAfter(
    intendedVsyncNanos: Long,
    timeNanos: Long
  ): Long {
    val gridStartNanos = intendedVsyncNanos - appVsyncOffsetNanos
    val periods = -(gridStartNanos - timeNanos).floorDiv(refreshPeriodNanos)
    return gridStartNanos + periods * refreshPeriodNanos
  }
}

/**
 * Predicts when the display presents each frame of one window, see
 * [papa.FrameTimes.Drawn.predictedPresentUptime]. Must be given every frame of the window, in
 * order.
 */
internal class PresentPredictor {

  private var previousPresentNanos: Long? = null

  fun predict(
    intendedVsyncNanos: Long,
    frameCompletedNanos: Long,
    display: DisplayTiming,
    chainBroken: Boolean,
    latchSlackNanos: Long = LATCH_SLACK_NANOS
  ): Long {
    val earliestNanos = display.firstHardwareVsyncAtOrAfter(
      intendedVsyncNanos,
      frameCompletedNanos + display.presentationDeadlineNanos - latchSlackNanos
    )
    val previous = previousPresentNanos
    val presentNanos = if (previous != null && !chainBroken) {
      max(earliestNanos, previous + display.refreshPeriodNanos)
    } else {
      earliestNanos
    }
    previousPresentNanos = presentNanos
    return presentNanos
  }

  companion object {
    /**
     * How long after the presentation deadline a frame can complete and still be presented at
     * the next vsync. SurfaceFlinger computes the deadline as `period - sfVsyncOffset + 1 ms`, so
     * a frame completed by the deadline is queued 1 ms before SurfaceFlinger wakes up to latch
     * buffers. In practice buffers queued up to ~0.5 ms after it wakes up still make it.
     */
    const val LATCH_SLACK_NANOS = 1_500_000L
  }
}
