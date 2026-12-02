package papa.internal

import android.content.Context
import android.hardware.display.DisplayManager
import android.os.Build
import android.os.Handler
import android.os.HandlerThread
import android.view.Display
import android.view.FrameMetrics
import android.view.View
import android.view.ViewTreeObserver
import android.view.Window
import curtains.Curtains
import curtains.OnRootViewAddedListener
import curtains.phoneWindow
import papa.FrameTimes
import papa.Handlers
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
 */
internal object RenderedFrames {

  private var installed = false

  /** Main thread only. */
  private val windows = WeakHashMap<Window, TrackedWindow>()

  /** Main thread only. */
  private val frameCounter = DrawnFrameCounter()

  private val frameMetricsHandler by lazy {
    val thread = HandlerThread("papa-frame-metrics")
    thread.start()
    Handler(thread.looper)
  }

  /** Frame metrics thread only. */
  private val displayTimings = mutableMapOf<Int, DisplayTiming>()

  /** Set on the main thread before the first FrameMetrics listener is registered. */
  @Volatile
  private var displayManager: DisplayManager? = null

  private val rootViewAddedListener = OnRootViewAddedListener { rootView ->
    track(rootView)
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
    Curtains.onRootViewsChangedListeners += rootViewAddedListener
    for (rootView in Curtains.rootViews) {
      track(rootView)
    }
  }

  /**
   * Marks the start of an interaction, for [onFrameRendered] to count the frames drawn since.
   * Main thread only.
   */
  fun frameMark(): DrawnFrameCounter.Mark = frameCounter.mark()

  /**
   * Called on the main thread right after the frame that should show an interaction's result,
   * with [finishUptimeNanos] the time when the interaction finished. [onFrameTimes] is called on
   * the main thread with that frame's times and the number of frames drawn since [startMark]
   * (including that frame), right away if there's nothing to wait for and otherwise once the
   * FrameMetrics of that frame arrived.
   */
  fun onFrameRendered(
    finishUptimeNanos: Long,
    mainThreadDoneUptime: Duration,
    startMark: DrawnFrameCounter.Mark,
    onFrameTimes: (frameTimes: FrameTimes, frameCount: Int) -> Unit
  ) {
    Handlers.checkOnMainThread()
    val frameCount = frameCounter.framesDrawnSince(startMark)
    val windowDraws = windows.values.mapNotNull { window ->
      window.lastDrawUptimeNanos.takeIf { it > finishUptimeNanos }?.let { window.history to it }
    }
    if (windowDraws.isEmpty()) {
      onFrameTimes(FrameTimes.NotDrawn(mainThreadDoneUptime), frameCount)
      return
    }
    val mainThreadDoneNanos = mainThreadDoneUptime.inWholeNanoseconds
    frameMetricsHandler.post {
      lateinit var timeout: Runnable
      val request = FrameRequest(windowDraws, mainThreadDoneNanos) { frameTimes ->
        frameMetricsHandler.removeCallbacks(timeout)
        Handlers.mainThreadHandler.post {
          onFrameTimes(frameTimes, frameCount)
        }
      }
      timeout = Runnable { request.timeout() }
      frameMetricsHandler.postDelayed(timeout, FRAME_METRICS_TIMEOUT_MILLIS)
      request.start()
    }
  }

  private fun onWindowDrew() {
    if (frameCounter.onWindowDrew()) {
      // All windows draw within the same Choreographer#doFrame main thread message.
      Handlers.onCurrentMainThreadMessageFinished {
        frameCounter.onFrameEnd()
      }
    }
  }

  private fun track(rootView: View) {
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
    // A root view gets a new ViewTreeObserver every time it's attached, so this listener is added
    // every time the root view is added.
    rootView.viewTreeObserver.addOnDrawListener {
      // FrameMetrics only reports frames of hardware accelerated windows.
      if (Handlers.isOnMainThread && rootView.isHardwareAccelerated) {
        trackedWindow.lastDrawUptimeNanos = System.nanoTime()
        onWindowDrew()
      }
    }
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

    /** Frame metrics thread only. */
    val history = WindowFrameHistory()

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
      val intendedVsyncNanos = metrics.getMetric(FrameMetrics.INTENDED_VSYNC_TIMESTAMP)
      val vsyncNanos = metrics.getMetric(FrameMetrics.VSYNC_TIMESTAMP)
      // Each duration is the difference between two timestamps of the frame, so these sums are
      // the timestamps themselves. For frames that RenderThread drew on its own, hwui sets all
      // the main thread timestamps to the vsync time.
      val drawStartNanos = intendedVsyncNanos +
        metrics.getMetric(FrameMetrics.UNKNOWN_DELAY_DURATION) +
        metrics.getMetric(FrameMetrics.INPUT_HANDLING_DURATION) +
        metrics.getMetric(FrameMetrics.ANIMATION_DURATION) +
        metrics.getMetric(FrameMetrics.LAYOUT_MEASURE_DURATION)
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
          drawStartNanos + metrics.getMetric(FrameMetrics.DRAW_DURATION)
        } else {
          vsyncNanos
        }
        min(
          frameCompletedNanos,
          syncStartNanos +
            metrics.getMetric(FrameMetrics.SYNC_DURATION) +
            metrics.getMetric(FrameMetrics.COMMAND_ISSUE_DURATION) +
            metrics.getMetric(FrameMetrics.SWAP_BUFFERS_DURATION)
        )
      }

      // The window's display, or if the window was detached since it drew, the last known one.
      val timing = window.peekDecorView()?.display?.timing()
        ?: lastTiming
        ?: displayManager?.getDisplay(Display.DEFAULT_DISPLAY)?.timing()
        ?: return
      lastTiming = timing

      val chainBroken = dropCountSinceLastInvocation > 0
      val predictedPresentNanos = presentPredictor.predict(
        intendedVsyncNanos = intendedVsyncNanos,
        frameCompletedNanos = frameCompletedNanos,
        display = timing,
        chainBroken = chainBroken
      )
      history.onFrame(
        RenderedFrame(
          intendedVsyncNanos = intendedVsyncNanos,
          vsyncNanos = vsyncNanos,
          drawStartNanos = drawStartNanos,
          renderThreadDoneNanos = renderThreadDoneNanos,
          frameCompletedNanos = frameCompletedNanos,
          refreshPeriodNanos = timing.refreshPeriodNanos,
          predictedPresentNanos = predictedPresentNanos,
          reportsDroppedBefore = chainBroken
        )
      )
    }
  }

  private const val FRAME_METRICS_TIMEOUT_MILLIS = 5_000L
}
