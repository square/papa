package papa.internal

import papa.MainThreadMessage
import papa.MainThreadMessageSpy
import kotlin.time.Duration.Companion.nanoseconds

/**
 * Times every main thread message while [MainThreadMessageSpy] is on, to tell what the main thread
 * did between a [mark] and now. Main thread only.
 */
internal object MainThreadMessages {

  private var timer: MessageTimer? = null

  /**
   * Starts timing messages, if [MainThreadMessageSpy] is on. Must be called right after it's
   * turned on, before other tracers: a tracer that runs when a message finishes then sees it
   * timed.
   */
  fun install() {
    if (timer != null || !MainThreadMessageSpy.enabled) {
      return
    }
    val timer = MessageTimer()
    this.timer = timer
    MainThreadMessageSpy.addTracer { messageAsString, before ->
      timer.onMessageDispatch(messageAsString, before, System.nanoTime())
    }
  }

  /** Null when messages aren't timed. */
  fun mark(): MessageTimer.Mark? {
    if (!MainThreadMessageSpy.enabled) {
      return null
    }
    return timer?.mark()
  }

  /** Null when messages aren't timed anymore, or none finished since [mark]. */
  fun activitySince(mark: MessageTimer.Mark): MessageTimer.Activity? {
    if (!MainThreadMessageSpy.enabled) {
      return null
    }
    return timer?.activitySince(mark)
  }
}

/**
 * Times the messages of a looper, given when each starts and finishes.
 *
 * The counters are cumulative, so a mark is just their values. For the longest message since a
 * mark, this keeps every message that is longer than all the messages that finished after it,
 * in the order they finished (so from longest to shortest): the longest message since a mark is
 * the first of these that finished after the mark. Recent messages are usually shorter than an
 * older one, so this stays short, and it's capped at [MAX_LONGEST_MESSAGES].
 */
internal class MessageTimer {

  private var messageStartNanos = 0L
  private var messageDescription: String? = null

  private var busyNanos = 0L
  private var messageCount = 0L

  private val longestMessages = ArrayDeque<FinishedMessage>()

  private class FinishedMessage(
    /** The value of [messageCount] once this message finished. */
    val index: Long,
    val description: String,
    val startNanos: Long,
    val durationNanos: Long
  )

  class Mark(
    val busyNanos: Long,
    val messageCount: Long
  )

  class Activity(
    val busyNanos: Long,
    val messageCount: Int,
    val longestMessage: MainThreadMessage
  )

  fun mark() = Mark(busyNanos, messageCount)

  /** The messages that finished since [mark], null if none did. */
  fun activitySince(mark: Mark): Activity? {
    val count = messageCount - mark.messageCount
    val longest = longestMessages.firstOrNull { it.index > mark.messageCount }
    if (count <= 0 || longest == null) {
      return null
    }
    return Activity(
      busyNanos = busyNanos - mark.busyNanos,
      messageCount = count.coerceAtMost(Int.MAX_VALUE.toLong()).toInt(),
      longestMessage = MainThreadMessage(
        description = longest.description,
        startUptime = longest.startNanos.nanoseconds,
        duration = longest.durationNanos.nanoseconds
      )
    )
  }

  fun onMessageDispatch(
    messageAsString: String,
    before: Boolean,
    nowNanos: Long
  ) {
    if (before) {
      messageStartNanos = nowNanos
      messageDescription = messageAsString
      return
    }
    // Null for the message that was running when timing started.
    val description = messageDescription ?: return
    messageDescription = null
    val durationNanos = nowNanos - messageStartNanos
    busyNanos += durationNanos
    messageCount++
    while (longestMessages.isNotEmpty() && longestMessages.last().durationNanos <= durationNanos) {
      longestMessages.removeLast()
    }
    longestMessages.addLast(
      FinishedMessage(
        index = messageCount,
        description = description.removePrefix(DISPATCHING_PREFIX),
        startNanos = messageStartNanos,
        durationNanos = durationNanos
      )
    )
    if (longestMessages.size > MAX_LONGEST_MESSAGES) {
      longestMessages.removeFirst()
    }
  }

  private companion object {
    const val DISPATCHING_PREFIX = ">>>>> Dispatching to "
    const val MAX_LONGEST_MESSAGES = 128
  }
}
