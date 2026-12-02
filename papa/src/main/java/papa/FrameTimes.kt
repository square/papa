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
   * At least one window drew in the frame that showed the interaction's result. When several
   * windows drew, each uptime is the latest across these windows.
   */
  data class Drawn(
    /**
     * The vsync the frame was scheduled for (FrameMetrics.INTENDED_VSYNC_TIMESTAMP). This is
     * when the frame should have started.
     */
    val intendedVsyncUptime: Duration,
    /**
     * When the main thread was done with the frame, right after Choreographer#doFrame.
     * RenderThread is usually still drawing the frame at this point. This is what
     * `InteractionUpdated.FrameRendered.frameRenderedUptime` reported before PAPA 0.37, useful
     * to compare with older measurements.
     */
    val mainThreadDoneUptime: Duration,
    /**
     * When RenderThread was done with the frame: it had issued the GPU commands and handed the
     * buffer to the display system (swap buffers). Exact up to API 30. From API 31 it misses any
     * time the main thread waited for RenderThread to pick up the frame, so it can be a little
     * early when RenderThread was still busy with the previous frame.
     */
    val renderThreadDoneUptime: Duration,
    /**
     * FrameMetrics' frame completed time (INTENDED_VSYNC_TIMESTAMP + TOTAL_DURATION). Up to API
     * 30 this is the same as [renderThreadDoneUptime]. From API 31 it is the later of
     * [renderThreadDoneUptime] and the GPU finishing the frame.
     */
    val frameCompletedUptime: Duration,
    /** The display's refresh period when the frame was rendered. */
    val refreshPeriod: Duration,
    /**
     * Prediction of the hardware vsync at which the display presented the frame, i.e. when the
     * frame started to show on screen.
     *
     * For each frame of a window, this is the first hardware vsync at which SurfaceFlinger could
     * latch the frame's buffer, i.e. the first one at or after
     * `frameCompleted + Display.presentationDeadlineNanos`, minus a little slack for buffers
     * queued right as SurfaceFlinger wakes up. A window presents at most one buffer per vsync,
     * so the prediction is also at least one refresh period after the window's previous one.
     * This was calibrated against the present fences reported by SurfaceFlinger on real
     * devices.
     *
     * SurfaceFlinger only latches a buffer once the GPU is done drawing it. From API 31,
     * [frameCompletedUptime] includes the GPU finishing the frame. Up to API 30, FrameMetrics
     * doesn't report when the GPU finished, so the prediction can be one vsync early for frames
     * the GPU finishes late.
     */
    val predictedPresentUptime: Duration,
    /**
     * True when FrameMetrics reports were dropped right before this frame. Then the prediction
     * can't take into account frames still queued ahead of this one, and
     * [predictedPresentUptime] may be early.
     */
    val isPresentPredictionChainBroken: Boolean,
    /** How many windows drew in this frame and had their FrameMetrics reported. */
    val windowCount: Int,
    /**
     * How many windows drew in this frame but had their FrameMetrics report dropped by the
     * platform, or not received within 5 seconds. Usually 0. When it isn't, the uptimes only
     * cover the [windowCount] reported windows, and the missing windows may have finished
     * their frame later.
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
