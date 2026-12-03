package papa

import kotlin.time.Duration

/**
 * When the frame that showed an interaction's result was rendered, read from the FrameMetrics
 * of the windows that drew in that frame.
 *
 * All uptimes are [System.nanoTime] based, like [SentEvent.uptime].
 */
sealed interface FrameTimes {

  /**
   * At least one window drew in the frame that showed the interaction's result. [windowFrames]
   * has the frame of each of these windows, and the uptimes here combine them.
   */
  data class Drawn(
    /**
     * The earliest [WindowFrame.intendedVsyncUptime] of [windowFrames]: the vsync the frame was
     * scheduled for.
     */
    val intendedVsyncUptime: Duration,
    /**
     * When the main thread was done with the frame, right after Choreographer#doFrame.
     * RenderThread is usually still drawing the frame at this point. This is what
     * `InteractionUpdated.FrameRendered.frameRenderedUptime` reported before PAPA 0.37, useful
     * to compare with older measurements.
     */
    val mainThreadDoneUptime: Duration,
    /** The latest [WindowFrame.renderThreadDoneUptime] of [windowFrames]. */
    val renderThreadDoneUptime: Duration,
    /** The latest [WindowFrame.frameCompletedUptime] of [windowFrames]. */
    val frameCompletedUptime: Duration,
    /**
     * The latest [WindowFrame.predictedPresentUptime] of [windowFrames]: when the last of these
     * windows started to show the frame on screen.
     */
    val predictedPresentUptime: Duration,
    /**
     * [WindowFrame.isPresentPredictionChainBroken] of the window that [predictedPresentUptime]
     * comes from.
     */
    val isPresentPredictionChainBroken: Boolean,
    /**
     * The frame of each window that drew in this frame and had its FrameMetrics reported, in the
     * order they completed. Never empty.
     */
    val windowFrames: List<WindowFrame>,
    /**
     * How many windows drew in this frame but had their FrameMetrics report dropped by the
     * platform, or not received within 5 seconds. Usually 0. When it isn't, the uptimes only
     * cover [windowFrames], and the missing windows may have finished their frame later.
     */
    val missingWindowCount: Int
  ) : FrameTimes

  /**
   * Windows drew in the frame that showed the interaction's result, but none of their
   * FrameMetrics reports for that frame arrived: dropped by the platform because PAPA's frame
   * metrics thread fell behind, or not received within 5 seconds. Only the main thread time is
   * known.
   */
  data class FrameMetricsMissing(
    /** See [Drawn.mainThreadDoneUptime]. */
    val mainThreadDoneUptime: Duration
  ) : FrameTimes

  /**
   * No hardware accelerated window drew in the frame after the interaction finished, so there's
   * no rendering time to report. For example, nothing changed on screen, the change only removed
   * a window, or the app was in the background. This is worth reporting as an error: the
   * interaction was marked as done, but nothing was displayed.
   *
   * When a window added since the interaction started hadn't drawn yet, PAPA waits for its first
   * frame before concluding NotDrawn. Up to API 28 a new window only draws in its second
   * traversal, and a window added during a traversal has its first traversal in the next frame.
   */
  data class NotDrawn(
    /**
     * When the main thread was done with the frame after the interaction finished, or with the
     * last frame PAPA waited for a new window to draw in. Same clock as
     * [Drawn.mainThreadDoneUptime], but no window drew in that frame.
     */
    val mainThreadDoneUptime: Duration
  ) : FrameTimes
}
