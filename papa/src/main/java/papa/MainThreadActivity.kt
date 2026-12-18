package papa

import kotlin.time.Duration

/**
 * What the main thread did during an interaction: from where
 * [InteractionUpdated.FrameRendered.frameCount] starts to when the main thread was done with the
 * frame that showed the result (the `mainThreadDoneUptime` of
 * [InteractionUpdated.FrameRendered.frameTimes]).
 */
sealed interface MainThreadActivity {
  /**
   * Main thread CPU time over that span (Debug.threadCpuTimeNanos). Lower than the span when the
   * main thread was idle, and lower than [WithLooperSpy.busyDuration] when it was busy but not
   * running on a CPU: blocked on a lock, disk I/O or a binder call, or waiting for a CPU.
   */
  val cpuDuration: Duration

  /**
   * [MainThreadMessageSpy] was off: it always is on API 28, and apps can turn it off with the
   * `papa_spy_main_thread_messages` resource. Only the CPU time is known.
   */
  data class CpuOnly(
    override val cpuDuration: Duration
  ) : MainThreadActivity

  /** [MainThreadMessageSpy] was on, so PAPA also timed the main thread messages. */
  data class WithLooperSpy(
    override val cpuDuration: Duration,
    /**
     * Time spent running the main thread messages that finished during the span. A message that
     * started before the span counts in full. The dispatching of touch and key events counts as a
     * message, see [MainThreadMessageSpy]. The rest of the span, the main thread was idle, or
     * running work that is outside of messages and that [MainThreadMessageSpy] doesn't cover, e.g.
     * idle handlers: the interaction was mostly waiting on something else, e.g. the network, a
     * background thread or a delay.
     */
    val busyDuration: Duration,
    /**
     * How many messages finished during the span. At least 1: the one that drew the frame that
     * showed the result.
     */
    val messageCount: Int,
    /** The longest of these messages. */
    val longestMessage: MainThreadMessage
  ) : MainThreadActivity
}

/** A main thread message, timed by [MainThreadMessageSpy]. */
data class MainThreadMessage(
  /**
   * The message as Looper logs it, without the `>>>>> Dispatching to ` prefix: its Handler, its
   * callback and its `what`. For the dispatching of an input event, which PAPA counts as a
   * message, it describes the event instead, e.g. `Dispatching MotionEvent ACTION_UP`.
   */
  val description: String,
  /** When the message started running, [System.nanoTime] based like [SentEvent.uptime]. */
  val startUptime: Duration,
  val duration: Duration
)
