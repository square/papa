package papa.internal

import android.os.Debug
import papa.MainThreadActivity
import kotlin.time.Duration.Companion.nanoseconds

/**
 * Where the measurements of an interaction start: when PAPA dispatched the input event that
 * triggered it, or when the interaction started if it has no input event trigger. Main thread
 * only.
 */
internal class InteractionStartMark private constructor(
  val uptimeNanos: Long,
  val frameMark: DrawnFrameCounter.Mark,
  val cpuTimeNanos: Long,
  /** Null when main thread messages aren't timed. */
  val messagesMark: MessageTimer.Mark?
) {

  /** What the main thread did from this mark to now. */
  fun mainThreadActivitySince(): MainThreadActivity {
    val cpuDuration = (Debug.threadCpuTimeNanos() - cpuTimeNanos).coerceAtLeast(0).nanoseconds
    val activity = messagesMark?.let { MainThreadMessages.activitySince(it) }
      ?: return MainThreadActivity.CpuOnly(cpuDuration)
    return MainThreadActivity.WithLooperSpy(
      cpuDuration = cpuDuration,
      busyDuration = activity.busyNanos.nanoseconds,
      messageCount = activity.messageCount,
      longestMessage = activity.longestMessage
    )
  }

  companion object {
    fun now(): InteractionStartMark {
      return InteractionStartMark(
        uptimeNanos = System.nanoTime(),
        frameMark = RenderedFrames.frameMark(),
        cpuTimeNanos = Debug.threadCpuTimeNanos(),
        messagesMark = MainThreadMessages.mark()
      )
    }
  }
}
