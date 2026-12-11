package papa.internal

import papa.FrameTimes
import papa.WindowFrame
import kotlin.time.Duration.Companion.nanoseconds

/**
 * One frame of one window, from its FrameMetrics. Uptimes are [System.nanoTime] nanos, see
 * [WindowFrame] for what each value is.
 */
internal class RenderedFrame(
  /** WindowManager.LayoutParams.title, read when the frame was reported. */
  val windowTitle: CharSequence?,
  val isFirstDraw: Boolean,
  val intendedVsyncNanos: Long,
  /** FrameMetrics.VSYNC_TIMESTAMP: the frame time used by animations. */
  val vsyncNanos: Long,
  val startDelayNanos: Long,
  val inputHandlingNanos: Long,
  val animationNanos: Long,
  val layoutMeasureNanos: Long,
  /**
   * When the main thread started drawing this window (FrameMetrics DRAW_START). For frames that
   * RenderThread drew on its own, hwui sets it to [vsyncNanos].
   */
  val drawStartNanos: Long,
  val drawNanos: Long,
  val syncNanos: Long,
  val commandIssueNanos: Long,
  val swapBuffersNanos: Long,
  val renderThreadDoneNanos: Long,
  /** Null below API 31. */
  val gpuNanos: Long?,
  val frameCompletedNanos: Long,
  val deadlineNanos: Long,
  val refreshPeriodNanos: Long,
  val predictedPresentNanos: Long,
  /** How many FrameMetrics reports of this window were dropped right before this frame. */
  val droppedReportsBefore: Int,
  /** When the frame's FrameMetrics report reached the frame metrics thread. */
  val reportedNanos: Long
) {
  /** Whether FrameMetrics reports were dropped right before this frame. */
  val reportsDroppedBefore: Boolean
    get() = droppedReportsBefore > 0

  /**
   * Whether the main thread drew this frame. Otherwise RenderThread drew it on its own: to run a
   * RenderThread animation (e.g. a ripple), or to draw on the next vsync a frame from the main
   * thread that it couldn't draw on its vsync because it had already drawn a frame for that
   * vsync.
   */
  val drawnByMainThread: Boolean
    get() = drawStartNanos > vsyncNanos

  /**
   * When the main thread drew this frame, or its vsync if RenderThread drew it on its own. Used
   * to tell whether a frame came before or after a main thread time.
   */
  val spanKeyNanos: Long
    get() = if (drawnByMainThread) drawStartNanos else vsyncNanos

  /** From the intended vsync to frame completed (FrameMetrics.TOTAL_DURATION). */
  val durationNanos: Long
    get() = frameCompletedNanos - intendedVsyncNanos

  /** See [WindowFrame.missedVsyncCount]. */
  val missedVsyncCount: Int
    get() {
      val lateNanos = frameCompletedNanos - intendedVsyncNanos - deadlineNanos
      if (lateNanos <= 0 || refreshPeriodNanos <= 0) {
        return 0
      }
      val missed = (lateNanos + refreshPeriodNanos - 1) / refreshPeriodNanos
      return missed.coerceAtMost(Int.MAX_VALUE.toLong()).toInt()
    }

  fun toWindowFrame() = WindowFrame(
    windowTitle = windowTitle?.toString() ?: "",
    isFirstDraw = isFirstDraw,
    isDrawnByMainThread = drawnByMainThread,
    intendedVsyncUptime = intendedVsyncNanos.nanoseconds,
    startDelay = startDelayNanos.nanoseconds,
    inputHandling = inputHandlingNanos.nanoseconds,
    animation = animationNanos.nanoseconds,
    layoutMeasure = layoutMeasureNanos.nanoseconds,
    draw = drawNanos.nanoseconds,
    sync = syncNanos.nanoseconds,
    commandIssue = commandIssueNanos.nanoseconds,
    swapBuffers = swapBuffersNanos.nanoseconds,
    renderThreadDoneUptime = renderThreadDoneNanos.nanoseconds,
    gpu = gpuNanos?.nanoseconds,
    frameCompletedUptime = frameCompletedNanos.nanoseconds,
    deadline = deadlineNanos.nanoseconds,
    missedVsyncCount = missedVsyncCount,
    predictedPresentUptime = predictedPresentNanos.nanoseconds,
    isPresentPredictionChainBroken = reportsDroppedBefore,
    reportedUptime = reportedNanos.nanoseconds
  )
}

/**
 * Recent FrameMetrics reports of one window, and the requests waiting for one of its frames.
 * Confined to the frame metrics thread.
 */
internal class WindowFrameHistory(
  /** Runs a block on the frame metrics thread after a delay. */
  private val postDelayed: (delayMillis: Long, block: () -> Unit) -> Unit
) {

  private val recentFrames = ArrayDeque<RenderedFrame>()

  private val pendingMatches = mutableListOf<PendingMatch>()

  /**
   * Whether the window was removed. Android destroys the renderer of a window before the removal
   * is observed, which stops its FrameMetrics reports: any report still on its way was posted to
   * the frame metrics thread before the removal, and was processed before this was set.
   */
  private var isRemoved = false

  /** The latest draw whose frame RenderThread committed, see [onFrameCommitted]. */
  private var committedDrawUptimeNanos = Long.MIN_VALUE

  private class PendingMatch(
    val request: FrameRequest,
    val drawUptimeNanos: Long
  )

  val lastFrame: RenderedFrame?
    get() = recentFrames.lastOrNull()

  fun onFrame(frame: RenderedFrame) {
    recentFrames.addLast(frame)
    if (recentFrames.size > RECENT_FRAMES_MAX) {
      recentFrames.removeFirst()
    }
    if (pendingMatches.isEmpty()) {
      return
    }
    val iterator = pendingMatches.iterator()
    while (iterator.hasNext()) {
      val pendingMatch = iterator.next()
      val resolution = frame.resolve(pendingMatch.request, pendingMatch.drawUptimeNanos)
      if (resolution != null) {
        iterator.remove()
        pendingMatch.request.onWindowResolved(this, resolution.frame)
      }
    }
  }

  /**
   * Finds the frame for this window's draw at [drawUptimeNanos], now or once its FrameMetrics
   * report arrives, and passes it to [FrameRequest.onWindowResolved] (null if the report for
   * that draw is missing).
   */
  fun match(
    request: FrameRequest,
    drawUptimeNanos: Long
  ) {
    for (frame in recentFrames) {
      val resolution = frame.resolve(request, drawUptimeNanos)
      if (resolution != null) {
        request.onWindowResolved(this, resolution.frame)
        return
      }
    }
    if (isRemoved) {
      request.onWindowResolved(this, null)
      return
    }
    pendingMatches += PendingMatch(request, drawUptimeNanos)
    if (drawUptimeNanos <= committedDrawUptimeNanos) {
      giveUpAfterCommitTimeout(drawUptimeNanos)
    }
  }

  fun onWindowAdded() {
    isRemoved = false
  }

  /** Gives up on the frames that haven't been reported yet: their reports won't come. */
  fun onWindowRemoved() {
    isRemoved = true
    giveUpOnDraws(upToUptimeNanos = Long.MAX_VALUE)
  }

  /**
   * RenderThread committed the frame of the draw at [drawUptimeNanos] (and of any earlier draw),
   * so its FrameMetrics report comes right away up to API 30, and from API 31 once
   * SurfaceFlinger reports it took the frame's buffer, which takes a few frames.
   * From API 31, SurfaceFlinger never reports a frame if the window is hidden first, e.g. by
   * Dialog.hide() right after it drew, so this gives up on these draws if their report
   * hasn't arrived [POST_COMMIT_TIMEOUT_MILLIS] after the commit.
   */
  fun onFrameCommitted(drawUptimeNanos: Long) {
    if (drawUptimeNanos <= committedDrawUptimeNanos) {
      return
    }
    committedDrawUptimeNanos = drawUptimeNanos
    if (pendingMatches.any { it.drawUptimeNanos <= drawUptimeNanos }) {
      giveUpAfterCommitTimeout(drawUptimeNanos)
    }
  }

  private fun giveUpAfterCommitTimeout(committedDrawUptimeNanos: Long) {
    postDelayed(POST_COMMIT_TIMEOUT_MILLIS) {
      giveUpOnDraws(upToUptimeNanos = committedDrawUptimeNanos)
    }
  }

  private fun giveUpOnDraws(upToUptimeNanos: Long) {
    val givenUp = pendingMatches.filter { it.drawUptimeNanos <= upToUptimeNanos }
    pendingMatches -= givenUp.toSet()
    for (pendingMatch in givenUp) {
      pendingMatch.request.onWindowResolved(this, null)
    }
  }

  private class Resolution(val frame: RenderedFrame?)

  /**
   * Frames are reported in order. The frame that rendered the draw at [drawUptimeNanos] is the
   * first frame after it that is either:
   * - drawn by the main thread at or after [drawUptimeNanos], before the main thread was done
   * with the frame: the frame of that draw.
   * - drawn by the main thread after that, or drawn by RenderThread on its own for a later vsync.
   * The frame of that draw was never drawn: RenderThread had already drawn a frame for that
   * vsync (e.g. for a ripple), so it drew the main thread's changes with the next frame instead.
   * Unless FrameMetrics reports were dropped before this frame, in which case the report for the
   * draw is missing.
   *
   * RenderThread frames for vsyncs before the main thread was done with the frame came before the
   * main thread's changes. Returns null for these and any older frames.
   */
  private fun RenderedFrame.resolve(
    request: FrameRequest,
    drawUptimeNanos: Long
  ): Resolution? {
    val drewLater = if (drawnByMainThread) {
      if (drawStartNanos < drawUptimeNanos) {
        return null
      }
      if (drawStartNanos <= request.mainThreadDoneNanos) {
        return Resolution(this)
      }
      true
    } else {
      intendedVsyncNanos >= request.mainThreadDoneNanos
    }
    return when {
      !drewLater -> null
      reportsDroppedBefore -> Resolution(null)
      else -> Resolution(this)
    }
  }

  fun cancel(request: FrameRequest) {
    pendingMatches.removeAll { it.request === request }
  }

  private companion object {
    const val RECENT_FRAMES_MAX = 16

    /**
     * How long after RenderThread committed a frame its FrameMetrics report can still arrive.
     * Usually a few frames: the report waits for the GPU to finish the frame and SurfaceFlinger
     * to take its buffer, so this leaves room for frames the GPU is slow to finish.
     */
    const val POST_COMMIT_TIMEOUT_MILLIS = 500L
  }
}

/**
 * Waits for the FrameMetrics of every window that drew in a frame, then combines them into
 * [FrameTimes]. Confined to the frame metrics thread.
 */
internal class FrameRequest(
  /** The windows that drew in the frame, and when each did. */
  private val windowDraws: List<Pair<WindowFrameHistory, Long>>,
  /** When the main thread was done with the frame. */
  val mainThreadDoneNanos: Long,
  private val onFrameTimes: (FrameTimes) -> Unit
) {

  private val unresolvedWindows = windowDraws.mapTo(mutableSetOf()) { it.first }
  private val frames = mutableListOf<RenderedFrame>()
  private var done = false

  fun start() {
    check(windowDraws.isNotEmpty())
    for ((window, drawUptimeNanos) in windowDraws) {
      if (done) {
        return
      }
      window.match(this, drawUptimeNanos)
    }
  }

  fun onWindowResolved(
    window: WindowFrameHistory,
    frame: RenderedFrame?
  ) {
    if (done || !unresolvedWindows.remove(window)) {
      return
    }
    if (frame != null) {
      frames += frame
    }
    if (unresolvedWindows.isEmpty()) {
      complete()
    }
  }

  /**
   * Gives up on the windows whose frame hasn't been reported yet.
   */
  fun timeout() {
    if (done) {
      return
    }
    for (window in unresolvedWindows) {
      window.cancel(this)
    }
    unresolvedWindows.clear()
    complete()
  }

  val isDone: Boolean
    get() = done

  private fun complete() {
    done = true
    val frameTimes = if (frames.isEmpty()) {
      FrameTimes.FrameMetricsMissing(mainThreadDoneNanos.nanoseconds)
    } else {
      val lastPresented = frames.maxBy { it.predictedPresentNanos }
      FrameTimes.Drawn(
        intendedVsyncUptime = frames.minOf { it.intendedVsyncNanos }.nanoseconds,
        mainThreadDoneUptime = mainThreadDoneNanos.nanoseconds,
        renderThreadDoneUptime = frames.maxOf { it.renderThreadDoneNanos }.nanoseconds,
        frameCompletedUptime = frames.maxOf { it.frameCompletedNanos }.nanoseconds,
        predictedPresentUptime = lastPresented.predictedPresentNanos.nanoseconds,
        isPresentPredictionChainBroken = lastPresented.reportsDroppedBefore,
        windowFrames = frames.sortedBy { it.frameCompletedNanos }.map { it.toWindowFrame() },
        missingWindowCount = windowDraws.size - frames.size
      )
    }
    onFrameTimes(frameTimes)
  }
}
