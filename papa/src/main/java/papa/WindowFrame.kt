package papa

import kotlin.time.Duration

/**
 * One frame of one window, read from the window's FrameMetrics report. All uptimes are
 * [System.nanoTime] based, like [SentEvent.uptime].
 *
 * The main thread runs [startDelay], [inputHandling], [animation], [layoutMeasure] and [draw], one
 * after the other. Then RenderThread runs [sync], [commandIssue] and [swapBuffers], and the GPU
 * draws the frame ([gpu]). FrameMetrics doesn't report the time between [draw] and [sync], when
 * RenderThread was still busy with the previous frame.
 */
data class WindowFrame(
  /**
   * The window's title in WindowManager (WindowManager.LayoutParams.title), as listed by
   * `adb shell dumpsys window`. Empty if the window has none.
   */
  val windowTitle: String,
  /**
   * FrameMetrics.FIRST_DRAW_FRAME: the window's first frame since it was added or became visible.
   * Expected to be slow: the platform doesn't count these frames as janky.
   */
  val isFirstDraw: Boolean,
  /**
   * False when RenderThread drew this frame on its own: for a RenderThread animation such as a
   * ripple, or to draw on the next vsync a main thread frame that it couldn't draw on its own
   * vsync. The main thread stages are then 0.
   */
  val isDrawnByMainThread: Boolean,
  /**
   * FrameMetrics.INTENDED_VSYNC_TIMESTAMP: the vsync the frame was scheduled for, i.e. the first
   * vsync after the frame was requested. When the main thread was still busy at that vsync, the
   * frame started later but this doesn't change: the wait is in [startDelay].
   */
  val intendedVsyncUptime: Duration,
  /**
   * FrameMetrics.UNKNOWN_DELAY_DURATION: from [intendedVsyncUptime] to when the main thread
   * started the frame. More than a few hundred microseconds means the main thread was running
   * something else at the vsync.
   */
  val startDelay: Duration,
  /**
   * FrameMetrics.INPUT_HANDLING_DURATION: the Choreographer input callbacks, which dispatch
   * batched touch moves. Other input events (e.g. a tap's down and up) are dispatched as soon as
   * they arrive, outside of frames, so they don't count here.
   */
  val inputHandling: Duration,
  /**
   * FrameMetrics.ANIMATION_DURATION: the Choreographer animation callbacks: animators,
   * Choreographer.postFrameCallback, and Compose recomposition.
   */
  val animation: Duration,
  /**
   * FrameMetrics.LAYOUT_MEASURE_DURATION: from the start of the traversals to when this window
   * started drawing: measure, layout and pre draw listeners. Windows that draw in the same frame
   * share the traversals, so this includes the traversals of the windows that drew before this
   * one.
   */
  val layoutMeasure: Duration,
  /** FrameMetrics.DRAW_DURATION: recording the display lists (View.draw, Compose draw). */
  val draw: Duration,
  /**
   * FrameMetrics.SYNC_DURATION: RenderThread copying the display lists and uploading new bitmaps
   * to the GPU. The main thread waits for it.
   */
  val sync: Duration,
  /** FrameMetrics.COMMAND_ISSUE_DURATION: issuing the draw commands to the GPU driver. */
  val commandIssue: Duration,
  /** FrameMetrics.SWAP_BUFFERS_DURATION: handing the buffer to the display system. */
  val swapBuffers: Duration,
  /**
   * When RenderThread was done with the frame: it had issued the GPU commands and handed the
   * buffer to the display system (swap buffers). Exact up to API 30. From API 31 it misses any
   * time the main thread waited for RenderThread to pick up the frame, so it can be a little
   * early when RenderThread was still busy with the previous frame.
   */
  val renderThreadDoneUptime: Duration,
  /**
   * FrameMetrics.GPU_DURATION: from when RenderThread submitted the commands to when the GPU was
   * done drawing the frame. Null below API 31.
   */
  val gpu: Duration?,
  /**
   * FrameMetrics' frame completed time (INTENDED_VSYNC_TIMESTAMP + TOTAL_DURATION). Up to API 30
   * this is the same as [renderThreadDoneUptime]. From API 31 it is the later of
   * [renderThreadDoneUptime] and the GPU being done with the frame.
   */
  val frameCompletedUptime: Duration,
  /**
   * How long after [intendedVsyncUptime] the frame had to complete to be presented when the
   * system planned: FrameMetrics.DEADLINE from API 31, one refresh period of the display before.
   */
  val deadline: Duration,
  /**
   * How many vsyncs late the frame completed, compared with [deadline], using the refresh period
   * of the display at that frame: 0 when it completed in time. A main thread busy at the
   * intended vsync counts. A frame that misses its deadline doesn't always miss a refresh of the
   * display (buffers queued ahead can absorb it), but this is what `dumpsys gfxinfo` counts as a
   * janky frame.
   */
  val missedVsyncCount: Int,
  /**
   * Prediction of the hardware vsync at which the display presented the frame, i.e. when the
   * frame started to show on screen.
   *
   * This is the first hardware vsync at which SurfaceFlinger could latch the frame's buffer, i.e.
   * the first one at or after `frameCompleted + Display.presentationDeadlineNanos`, minus a
   * little slack for buffers queued right as SurfaceFlinger wakes up. A window presents at most
   * one buffer per vsync, so the prediction is also at least one refresh period after the
   * window's previous one. This was calibrated against the present fences reported by
   * SurfaceFlinger on real devices.
   *
   * SurfaceFlinger only latches a buffer once the GPU is done drawing it. From API 31,
   * [frameCompletedUptime] includes the GPU finishing the frame. Up to API 30, FrameMetrics
   * doesn't report when the GPU finished, so the prediction can be one vsync early for frames
   * the GPU finishes late.
   */
  val predictedPresentUptime: Duration,
  /**
   * True when FrameMetrics reports of this window were dropped right before this frame. Then
   * the prediction can't take into account frames still queued ahead of this one, and
   * [predictedPresentUptime] may be early.
   */
  val isPresentPredictionChainBroken: Boolean,
  /**
   * When PAPA received the frame's FrameMetrics report, on its frame metrics thread. The time
   * from [frameCompletedUptime] to this is how long Android took to deliver the report. Up to
   * API 30, RenderThread sends the report when it's done with the frame, so it usually arrives
   * within a few milliseconds. From API 31, RenderThread sends it once SurfaceFlinger reports it
   * took the frame's buffer, which usually takes a few frames. Reports also arrive later when
   * the frame metrics thread is busy, e.g. with the reports of other windows.
   */
  val reportedUptime: Duration
)
