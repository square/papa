package papa.internal

/**
 * Where the measurements of an interaction start: when PAPA dispatched the input event that
 * triggered it, or when the interaction started if it has no input event trigger. Main thread
 * only.
 */
internal class InteractionStartMark private constructor(
  val uptimeNanos: Long,
  val frameMark: DrawnFrameCounter.Mark
) {
  companion object {
    fun now(): InteractionStartMark {
      return InteractionStartMark(
        uptimeNanos = System.nanoTime(),
        frameMark = RenderedFrames.frameMark()
      )
    }
  }
}
