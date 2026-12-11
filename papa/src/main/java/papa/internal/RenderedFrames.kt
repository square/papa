package papa.internal

import android.content.Context
import android.hardware.display.DisplayManager
import android.os.Build
import android.os.Handler
import android.os.HandlerThread
import android.view.Choreographer
import android.view.Display
import android.view.FrameMetrics
import android.view.View
import android.view.ViewTreeObserver
import android.view.Window
import android.view.WindowManager
import androidx.annotation.RequiresApi
import curtains.Curtains
import curtains.OnRootViewsChangedListener
import curtains.phoneWindow
import papa.Choreographers
import papa.FrameTimes
import papa.Handlers
import papa.IntermediateFrames
import papa.MainThreadActivity
import papa.OnFrameRenderedListener
import java.util.WeakHashMap
import kotlin.math.min
import kotlin.time.Duration

/**
 * When a frame drawn at the end of an interaction was rendered.
 *
 * Every window gets an [ViewTreeObserver.OnDrawListener], which records on the main thread when
 * each window last drew and counts the frames in which any window drew. Every window also gets
 * a FrameMetrics listener, on a dedicated thread, which keeps the recent frames of each
 * window and predicts when they were presented. That listener has to see every frame of a window
 * because the present prediction of a frame depends on the previous one. Neither listener
 * schedules any frame: a window that doesn't draw costs nothing.
 *
 * The one exception: when an interaction finishes and a window added since it started hasn't
 * drawn yet, the interaction's result is that window's first frame, so PAPA waits for it (see
 * [onFrameRendered]).
 */
internal object RenderedFrames {

  private var installed = false

  /** Main thread only. */
  private val windows = WeakHashMap<Window, TrackedWindow>()

  /** Main thread only. */
  private val frameCounter = DrawnFrameCounter()

  /**
   * When the first window drew in the current frame, Long.MIN_VALUE if no window drew in it yet.
   * Main thread only.
   */
  private var currentFrameFirstDrawUptimeNanos = Long.MIN_VALUE

  /**
   * How many finished interactions are waiting for the frame showing their result. While there
   * are any, PAPA watches when RenderThread commits the frames of each window, see
   * [watchFrameCommit]. Main thread only.
   */
  private var resultFramesPending = 0

  private val frameMetricsHandler by lazy {
    val thread = HandlerThread("papa-frame-metrics")
    thread.start()
    Handler(thread.looper)
  }

  /** Frame metrics thread only. */
  private val displayTimings = mutableMapOf<Int, DisplayTiming>()

  /**
   * The latest frames of all windows, for the interactions starting after their trigger to find
   * the frames drawn since. Frame metrics thread only.
   */
  private val recentFrames = ArrayDeque<RenderedFrame>()

  /** The interactions collecting their intermediate frames. Frame metrics thread only. */
  private val openSpans = mutableListOf<IntermediateFrameSpan>()

  /** Set on the main thread before the first FrameMetrics listener is registered. */
  @Volatile
  private var displayManager: DisplayManager? = null

  private val rootViewsChangedListener = OnRootViewsChangedListener { rootView, added ->
    if (added) {
      track(rootView, attachedUptimeNanos = System.nanoTime())
    } else {
      rootView.phoneWindow?.let { windows[it] }?.let { trackedWindow ->
        trackedWindow.isAttached = false
        frameMetricsHandler.post { trackedWindow.history.onWindowRemoved() }
      }
    }
  }

  /**
   * Starts tracking windows. Idempotent, must be called from the main thread.
   */
  fun install() {
    Handlers.checkOnMainThread()
    if (installed) {
      return
    }
    installed = true
    Curtains.onRootViewsChangedListeners += rootViewsChangedListener
    for (rootView in Curtains.rootViews) {
      // Already attached, possibly drawn: never waited for.
      track(rootView, attachedUptimeNanos = Long.MIN_VALUE)
    }
  }

  /**
   * Marks the start of an interaction's measurements, for [onFrameRendered] to count the frames
   * drawn since. Main thread only.
   */
  fun frameMark(): DrawnFrameCounter.Mark = frameCounter.mark()

  /**
   * Starts collecting the frames drawn since [startMark] for an interaction that just started,
   * including the frames drawn between [startMark] and now. Pass the result to [onFrameRendered]
   * once the interaction finished, or to [cancelIntermediateFrames] if it's canceled. Main thread
   * only.
   */
  fun openIntermediateFrames(startMark: InteractionStartMark): IntermediateFrameSpan {
    val span = IntermediateFrameSpan(startMark.uptimeNanos)
    frameMetricsHandler.post {
      for (frame in recentFrames) {
        span.onFrame(frame)
      }
      openSpans += span
    }
    return span
  }

  /**
   * Called on the main thread when an interaction finishes, at [finishUptimeNanos], before
   * [onFrameRendered]. Returns from when window draws can show its result, to pass to
   * [onFrameRendered].
   *
   * That's [finishUptimeNanos], unless the interaction finishes during a frame in which a window
   * already drew, e.g. from View.onDraw(), when the result is being drawn: that window's
   * OnDrawListener, which records when it drew, runs at the start of its draw, before the finish.
   * Then all the windows that drew in that frame count, as they're presented together.
   */
  fun onInteractionFinished(finishUptimeNanos: Long): Long {
    Handlers.checkOnMainThread()
    resultFramesPending++
    return if (currentFrameFirstDrawUptimeNanos != Long.MIN_VALUE) {
      currentFrameFirstDrawUptimeNanos
    } else {
      finishUptimeNanos
    }
  }

  fun cancelIntermediateFrames(span: IntermediateFrameSpan) {
    frameMetricsHandler.post {
      openSpans -= span
    }
  }

  /**
   * Called on the main thread right after the frame that should show an interaction's result,
   * with [startMark] where its measurements start and [resultDrawsStartUptimeNanos] from when
   * window draws can show its result (see [onInteractionFinished]).
   * [onFrameTimes] is called on the main thread with the times of the frame that showed the
   * result, the number of frames drawn since [startMark] (including that frame), the frames
   * collected by [intermediateFrames] before it and what the main thread did since [startMark]
   * up to the end of that frame, once the FrameMetrics of that frame arrived (or
   * right after a hop to the frame metrics thread, if no window drew).
   *
   * If a window added since [startMark] hasn't drawn yet, its first frame is part of
   * the result, so this first waits for the end of the frame it draws in. That frame comes at most
   * [maxFramesToFirstDraw] frames later: a window added during a traversal has its first
   * traversal in the next frame, and up to API 28 a new window skips drawing in its first
   * traversal (ViewRootImpl only draws when the surface isn't new). A window that doesn't draw by
   * then, e.g. because a pre draw listener cancels its draw, isn't waited for any longer.
   */
  fun onFrameRendered(
    startMark: InteractionStartMark,
    intermediateFrames: IntermediateFrameSpan,
    resultDrawsStartUptimeNanos: Long,
    mainThreadDoneUptime: Duration,
    onFrameTimes: (
      frameTimes: FrameTimes,
      frameCount: Int,
      intermediateFrames: IntermediateFrames,
      mainThread: MainThreadActivity
    ) -> Unit
  ) {
    Handlers.checkOnMainThread()
    awaitFirstDrawOfNewWindows(
      startUptimeNanos = startMark.uptimeNanos,
      mainThreadDoneUptime = mainThreadDoneUptime,
      framesLeft = maxFramesToFirstDraw
    ) { lastMainThreadDoneUptime ->
      reportFrameTimes(
        resultDrawsStartUptimeNanos,
        lastMainThreadDoneUptime,
        startMark,
        intermediateFrames,
        onFrameTimes
      )
    }
  }

  private val maxFramesToFirstDraw = if (Build.VERSION.SDK_INT <= 28) 2 else 1

  private fun awaitFirstDrawOfNewWindows(
    startUptimeNanos: Long,
    mainThreadDoneUptime: Duration,
    framesLeft: Int,
    onDone: (mainThreadDoneUptime: Duration) -> Unit
  ) {
    val firstDrawPending = windows.any { (window, trackedWindow) ->
      trackedWindow.isFirstDrawPending(window, startUptimeNanos)
    }
    if (!firstDrawPending || framesLeft == 0) {
      onDone(mainThreadDoneUptime)
      return
    }
    // This runs at the end of a frame, possibly still within its main thread message, so this
    // explicitly waits for the next frame rather than for the end of the current one.
    Choreographer.getInstance().postFrameCallback {
      // When compiling with Java11 we get AbstractMethodError at runtime when this is a lambda.
      @Suppress("ObjectLiteralToLambda")
      Choreographers.postOnCurrentFrameRendered(object : OnFrameRenderedListener {
        override fun onFrameRendered(frameRenderedUptime: Duration) {
          awaitFirstDrawOfNewWindows(startUptimeNanos, frameRenderedUptime, framesLeft - 1, onDone)
        }
      })
    }
  }

  private fun reportFrameTimes(
    resultDrawsStartUptimeNanos: Long,
    mainThreadDoneUptime: Duration,
    startMark: InteractionStartMark,
    span: IntermediateFrameSpan,
    onFrameTimes: (
      frameTimes: FrameTimes,
      frameCount: Int,
      intermediateFrames: IntermediateFrames,
      mainThread: MainThreadActivity
    ) -> Unit
  ) {
    resultFramesPending--
    val frameCount = frameCounter.framesDrawnSince(startMark.frameMark)
    val mainThread = startMark.mainThreadActivitySince()
    val windowDraws = windows.values.mapNotNull { window ->
      window.lastDrawUptimeNanos.takeIf { it >= resultDrawsStartUptimeNanos }
        ?.let { window.history to it }
    }
    val mainThreadDoneNanos = mainThreadDoneUptime.inWholeNanoseconds
    fun deliver(frameTimes: FrameTimes) {
      openSpans -= span
      val intermediateFrames = span.toIntermediateFrames()
      Handlers.mainThreadHandler.post {
        onFrameTimes(frameTimes, frameCount, intermediateFrames, mainThread)
      }
    }
    if (windowDraws.isEmpty()) {
      frameMetricsHandler.post {
        span.end(mainThreadDoneNanos)
        deliver(FrameTimes.NotDrawn(mainThreadDoneUptime))
      }
      return
    }
    // The frame that showed the result was drawn at or after the earliest of these draws.
    val resultDrawNanos = windowDraws.minOf { it.second }
    frameMetricsHandler.post {
      span.end(resultDrawNanos)
      lateinit var timeout: Runnable
      val request = FrameRequest(windowDraws, mainThreadDoneNanos) { frameTimes ->
        frameMetricsHandler.removeCallbacks(timeout)
        deliver(frameTimes)
      }
      timeout = Runnable { request.timeout() }
      frameMetricsHandler.postDelayed(timeout, FRAME_METRICS_TIMEOUT_MILLIS)
      request.start()
    }
  }

  /** Frame metrics thread only. */
  private fun onFrameReported(frame: RenderedFrame) {
    recentFrames.addLast(frame)
    if (recentFrames.size > RECENT_FRAMES_MAX) {
      recentFrames.removeFirst()
    }
    for (span in openSpans) {
      span.onFrame(frame)
    }
  }

  private fun onWindowDrew(drawUptimeNanos: Long) {
    if (frameCounter.onWindowDrew()) {
      currentFrameFirstDrawUptimeNanos = drawUptimeNanos
      // All windows draw within the same Choreographer#doFrame main thread message.
      Handlers.onCurrentMainThreadMessageFinished {
        frameCounter.onFrameEnd()
        currentFrameFirstDrawUptimeNanos = Long.MIN_VALUE
      }
    }
  }

  private fun track(rootView: View, attachedUptimeNanos: Long) {
    // Windows with their own UI thread aren't supported.
    if (!Handlers.isOnMainThread) {
      return
    }
    val window = rootView.phoneWindow ?: return
    val trackedWindow = windows.getOrPut(window) {
      TrackedWindow().also { trackedWindow ->
        registerDisplayListener(rootView.context)
        // Registered once per window: the decor view registers it again every time it's
        // attached.
        window.addOnFrameMetricsAvailableListener(
          trackedWindow.createFrameMetricsListener(),
          frameMetricsHandler
        )
      }
    }
    trackedWindow.isAttached = true
    frameMetricsHandler.post { trackedWindow.history.onWindowAdded() }
    trackedWindow.attachedUptimeNanos = attachedUptimeNanos
    // A root view gets a new ViewTreeObserver every time it's attached, so these listeners are
    // added every time the root view is added.
    if (Build.VERSION.SDK_INT >= 29) {
      rootView.viewTreeObserver.addOnPreDrawListener {
        if (resultFramesPending > 0 && Handlers.isOnMainThread && rootView.isHardwareAccelerated) {
          watchFrameCommit(rootView, trackedWindow)
        }
        true
      }
    }
    rootView.viewTreeObserver.addOnDrawListener {
      // FrameMetrics only reports frames of hardware accelerated windows.
      if (Handlers.isOnMainThread && rootView.isHardwareAccelerated &&
        trackedWindow.rendersFrame(rootView)
      ) {
        val drawUptimeNanos = System.nanoTime()
        trackedWindow.lastDrawUptimeNanos = drawUptimeNanos
        trackedWindow.pendingFrameCommit?.let { frameCommit ->
          frameCommit.drawUptimeNanos = drawUptimeNanos
          trackedWindow.pendingFrameCommit = null
        }
        onWindowDrew(drawUptimeNanos)
      }
    }
  }

  /**
   * Called before [rootView] draws, while an interaction waits for the frame showing its result:
   * tells the window's [WindowFrameHistory] when RenderThread committed the frame of that draw.
   * The callback has to be registered before the draw: ViewRootImpl collects the frame commit
   * callbacks before it runs the OnDrawListeners.
   */
  @RequiresApi(29)
  private fun watchFrameCommit(rootView: View, trackedWindow: TrackedWindow) {
    val frameCommit = FrameCommit()
    trackedWindow.pendingFrameCommit = frameCommit
    rootView.viewTreeObserver.registerFrameCommitCallback {
      val drawUptimeNanos = frameCommit.drawUptimeNanos
      if (drawUptimeNanos != Long.MIN_VALUE) {
        frameMetricsHandler.post { trackedWindow.history.onFrameCommitted(drawUptimeNanos) }
      }
    }
  }

  private class FrameCommit {
    /** When the window drew the frame, Long.MIN_VALUE if it didn't. Main thread only. */
    var drawUptimeNanos = Long.MIN_VALUE
  }

  private fun registerDisplayListener(context: Context) {
    if (displayManager != null) {
      return
    }
    val displayManager =
      context.applicationContext.getSystemService(Context.DISPLAY_SERVICE) as DisplayManager
    this.displayManager = displayManager
    displayManager.registerDisplayListener(
      object : DisplayManager.DisplayListener {
        override fun onDisplayAdded(displayId: Int) = Unit

        override fun onDisplayRemoved(displayId: Int) {
          displayTimings.remove(displayId)
        }

        override fun onDisplayChanged(displayId: Int) {
          displayTimings.remove(displayId)
        }
      },
      frameMetricsHandler
    )
  }

  /**
   * Called on the frame metrics thread. Display getters can make a binder call, so their values
   * are cached until the display changes.
   */
  private fun Display.timing(): DisplayTiming = displayTimings.getOrPut(displayId) {
    val refreshRate = refreshRate.takeIf { it > 0f } ?: 60f
    DisplayTiming(
      refreshPeriodNanos = (1_000_000_000.0 / refreshRate).toLong(),
      appVsyncOffsetNanos = appVsyncOffsetNanos,
      presentationDeadlineNanos = presentationDeadlineNanos
    )
  }

  private class TrackedWindow {
    /** Main thread only. */
    var lastDrawUptimeNanos = Long.MIN_VALUE

    /** Main thread only. */
    var isAttached = false

    /** See [watchFrameCommit]. Main thread only. */
    var pendingFrameCommit: FrameCommit? = null

    /**
     * Whether the draw that [rootView] is starting renders a frame, which gets a FrameMetrics
     * report. Up to API 29, ViewRootImpl only hands a frame to RenderThread if a view was
     * invalidated, the window draws for the first time, or it has to redraw everything, e.g.
     * after a resize, which invalidates the root view. A window that traverses for a layout that
     * changes nothing runs its OnDrawListeners but renders nothing. From API 30, it does render a
     * frame then.
     */
    fun rendersFrame(rootView: View): Boolean {
      return Build.VERSION.SDK_INT >= 30 ||
        rootView.isDirty ||
        lastDrawUptimeNanos <= attachedUptimeNanos
    }

    /**
     * When the window's root view was last added, Long.MIN_VALUE if it already was when PAPA
     * started tracking windows. Main thread only.
     */
    var attachedUptimeNanos = Long.MIN_VALUE

    /**
     * Whether this window was added after [startUptimeNanos] and is about to draw its first
     * frame: it's attached, visible and hardware accelerated, but hasn't drawn since it was added.
     */
    fun isFirstDrawPending(window: Window, startUptimeNanos: Long): Boolean {
      if (!isAttached ||
        attachedUptimeNanos <= startUptimeNanos ||
        lastDrawUptimeNanos > attachedUptimeNanos
      ) {
        return false
      }
      val rootView = window.peekDecorView() ?: return false
      // View.isHardwareAccelerated is false until the window's first traversal attaches it. The
      // root view has the layout params the window was added with, which aren't always
      // Window.attributes (Dialog.show added a copy up to API 27).
      val layoutParams = rootView.layoutParams as? WindowManager.LayoutParams ?: return false
      val hardwareAccelerated =
        layoutParams.flags and WindowManager.LayoutParams.FLAG_HARDWARE_ACCELERATED != 0
      return rootView.visibility == View.VISIBLE && hardwareAccelerated
    }

    /** Frame metrics thread only. */
    val history = WindowFrameHistory { delayMillis, block ->
      frameMetricsHandler.postDelayed(block, delayMillis)
    }

    /** Frame metrics thread only. */
    private val presentPredictor = PresentPredictor()

    /** Frame metrics thread only. */
    private var lastTiming: DisplayTiming? = null

    fun createFrameMetricsListener() = object : Window.OnFrameMetricsAvailableListener {
      override fun onFrameMetricsAvailable(
        window: Window,
        frameMetrics: FrameMetrics,
        dropCountSinceLastInvocation: Int
      ) {
        onFrameMetrics(window, frameMetrics, dropCountSinceLastInvocation)
      }
    }

    private fun onFrameMetrics(
      window: Window,
      metrics: FrameMetrics,
      dropCountSinceLastInvocation: Int
    ) {
      val reportedNanos = System.nanoTime()
      val intendedVsyncNanos = metrics.getMetric(FrameMetrics.INTENDED_VSYNC_TIMESTAMP)
      val vsyncNanos = metrics.getMetric(FrameMetrics.VSYNC_TIMESTAMP)
      val startDelayNanos = metrics.getMetric(FrameMetrics.UNKNOWN_DELAY_DURATION)
      val inputHandlingNanos = metrics.getMetric(FrameMetrics.INPUT_HANDLING_DURATION)
      val animationNanos = metrics.getMetric(FrameMetrics.ANIMATION_DURATION)
      val layoutMeasureNanos = metrics.getMetric(FrameMetrics.LAYOUT_MEASURE_DURATION)
      val drawNanos = metrics.getMetric(FrameMetrics.DRAW_DURATION)
      val syncNanos = metrics.getMetric(FrameMetrics.SYNC_DURATION)
      val commandIssueNanos = metrics.getMetric(FrameMetrics.COMMAND_ISSUE_DURATION)
      val swapBuffersNanos = metrics.getMetric(FrameMetrics.SWAP_BUFFERS_DURATION)
      // Each duration is the difference between two timestamps of the frame, so these sums are
      // the timestamps themselves. For frames that RenderThread drew on its own, hwui sets all
      // the main thread timestamps to the vsync time.
      val drawStartNanos = intendedVsyncNanos +
        startDelayNanos +
        inputHandlingNanos +
        animationNanos +
        layoutMeasureNanos
      val frameCompletedNanos = intendedVsyncNanos + metrics.getMetric(FrameMetrics.TOTAL_DURATION)

      val previousFrame = history.lastFrame
      // Some versions report the same frame twice (b/206956036).
      if (previousFrame != null &&
        previousFrame.intendedVsyncNanos == intendedVsyncNanos &&
        previousFrame.frameCompletedNanos == frameCompletedNanos
      ) {
        return
      }

      val renderThreadDoneNanos = if (Build.VERSION.SDK_INT < 31) {
        // Up to API 30, the frame is completed when swap buffers returns.
        frameCompletedNanos
      } else {
        // From API 31 the frame completes when both swap buffers and the GPU are done.
        // SYNC_DURATION starts when RenderThread picks up the frame, which isn't reported. This
        // assumes it did as soon as the main thread queued it, or for frames that RenderThread
        // drew on its own, at their vsync.
        val syncStartNanos = if (drawStartNanos > vsyncNanos) {
          drawStartNanos + drawNanos
        } else {
          vsyncNanos
        }
        min(
          frameCompletedNanos,
          syncStartNanos + syncNanos + commandIssueNanos + swapBuffersNanos
        )
      }

      // The window's display, or if the window was detached since it drew, the last known one.
      val timing = window.peekDecorView()?.display?.timing()
        ?: lastTiming
        ?: displayManager?.getDisplay(Display.DEFAULT_DISPLAY)?.timing()
        ?: return
      lastTiming = timing

      val gpuNanos: Long?
      val deadlineNanos: Long
      if (Build.VERSION.SDK_INT >= 31) {
        gpuNanos = metrics.getMetric(FrameMetrics.GPU_DURATION)
        deadlineNanos = metrics.getMetric(FrameMetrics.DEADLINE)
          .takeIf { it > 0 }
          ?: timing.refreshPeriodNanos
      } else {
        gpuNanos = null
        deadlineNanos = timing.refreshPeriodNanos
      }

      val chainBroken = dropCountSinceLastInvocation > 0
      val predictedPresentNanos = presentPredictor.predict(
        intendedVsyncNanos = intendedVsyncNanos,
        frameCompletedNanos = frameCompletedNanos,
        display = timing,
        chainBroken = chainBroken
      )
      val frame = RenderedFrame(
        windowTitle = window.attributes.title,
        isFirstDraw = metrics.getMetric(FrameMetrics.FIRST_DRAW_FRAME) == 1L,
        intendedVsyncNanos = intendedVsyncNanos,
        vsyncNanos = vsyncNanos,
        startDelayNanos = startDelayNanos,
        inputHandlingNanos = inputHandlingNanos,
        animationNanos = animationNanos,
        layoutMeasureNanos = layoutMeasureNanos,
        drawStartNanos = drawStartNanos,
        drawNanos = drawNanos,
        syncNanos = syncNanos,
        commandIssueNanos = commandIssueNanos,
        swapBuffersNanos = swapBuffersNanos,
        renderThreadDoneNanos = renderThreadDoneNanos,
        gpuNanos = gpuNanos,
        frameCompletedNanos = frameCompletedNanos,
        deadlineNanos = deadlineNanos,
        refreshPeriodNanos = timing.refreshPeriodNanos,
        predictedPresentNanos = predictedPresentNanos,
        droppedReportsBefore = dropCountSinceLastInvocation,
        reportedNanos = reportedNanos
      )
      onFrameReported(frame)
      history.onFrame(frame)
    }
  }

  private const val FRAME_METRICS_TIMEOUT_MILLIS = 5_000L

  /** Enough frames of all windows to cover the time between a trigger and its interaction. */
  private const val RECENT_FRAMES_MAX = 64
}
