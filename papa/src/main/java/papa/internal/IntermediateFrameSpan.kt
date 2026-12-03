package papa.internal

import papa.IntermediateFrames

/**
 * Collects the frames that windows draw during an interaction, see [IntermediateFrames]. Frames
 * are identified by when the main thread drew them, or by their vsync when RenderThread drew
 * them on its own ([RenderedFrame.spanKeyNanos]). Confined to the frame metrics thread.
 *
 * The span ends right before the frame that showed the interaction's result, which is only known
 * once the main thread is done with that frame. Until then frames are kept as pending, except the
 * oldest ones once there are more than [MAX_PENDING_FRAMES]: these were drawn while the
 * interaction was running, way before the result.
 */
internal class IntermediateFrameSpan(
  /** Main thread time where the interaction's measurements start. */
  private val startNanos: Long
) {

  private val pendingFrames = ArrayDeque<RenderedFrame>()

  /** Where the span ends, once known. */
  private var endNanos: Long? = null

  private var count = 0
  private var missingCount = 0
  private var jankyCount = 0
  private var missedVsyncCount = 0
  private var longest: RenderedFrame? = null

  fun onFrame(frame: RenderedFrame) {
    val key = frame.spanKeyNanos
    if (key <= startNanos) {
      return
    }
    val endNanos = endNanos
    if (endNanos == null) {
      pendingFrames.addLast(frame)
      if (pendingFrames.size > MAX_PENDING_FRAMES) {
        add(pendingFrames.removeFirst())
      }
    } else if (key < endNanos) {
      add(frame)
    }
  }

  /**
   * The span ends at [endNanos]: frames drawn from then on are the result or came after it.
   * Frames reported after this that were drawn before [endNanos] still count.
   */
  fun end(endNanos: Long) {
    this.endNanos = endNanos
    for (frame in pendingFrames) {
      if (frame.spanKeyNanos < endNanos) {
        add(frame)
      }
    }
    pendingFrames.clear()
  }

  fun toIntermediateFrames() = IntermediateFrames(
    count = count,
    missingCount = missingCount,
    jankyCount = jankyCount,
    missedVsyncCount = missedVsyncCount,
    longest = longest?.toWindowFrame()
  )

  private fun add(frame: RenderedFrame) {
    count++
    missingCount += frame.droppedReportsBefore
    if (!frame.isFirstDraw) {
      val missedVsyncs = frame.missedVsyncCount
      if (missedVsyncs > 0) {
        jankyCount++
        missedVsyncCount += missedVsyncs
      }
    }
    val longest = longest
    if (longest == null || frame.durationNanos > longest.durationNanos) {
      this.longest = frame
    }
  }

  private companion object {
    const val MAX_PENDING_FRAMES = 256
  }
}
