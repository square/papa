package papa.internal

/**
 * Counts the frames in which at least one window drew, to tell how many frames an interaction
 * displayed. Main thread only.
 */
internal class DrawnFrameCounter {

  /** Number of frames in which at least one window drew. */
  private var drawnFrameCount = 0L

  /** Whether [drawnFrameCount] already counts the current frame. */
  private var countedCurrentFrame = false

  /**
   * Marks taken in the current frame after a window drew in it. If another window draws in this
   * frame, that draw comes after the mark but doesn't change [drawnFrameCount].
   */
  private val marksInCountedFrame = mutableListOf<Mark>()

  class Mark(val drawnFrameCount: Long) {
    /** Whether a window drew after this mark in the frame it was taken in. */
    var countedFrameDrewAfterMark = false
  }

  fun mark(): Mark {
    val mark = Mark(drawnFrameCount)
    if (countedCurrentFrame) {
      marksInCountedFrame += mark
    }
    return mark
  }

  /**
   * A window drew. Returns true if this is the first window drawing in the current frame, in
   * which case [onFrameEnd] must be called once the frame is done.
   */
  fun onWindowDrew(): Boolean {
    if (!countedCurrentFrame) {
      countedCurrentFrame = true
      drawnFrameCount++
      return true
    }
    for (mark in marksInCountedFrame) {
      mark.countedFrameDrewAfterMark = true
    }
    marksInCountedFrame.clear()
    return false
  }

  fun onFrameEnd() {
    countedCurrentFrame = false
    marksInCountedFrame.clear()
  }

  /**
   * Frames drawn after [mark], including the frame [mark] was taken in if a window drew in it
   * after [mark].
   */
  fun framesDrawnSince(mark: Mark): Int {
    val newFrames = drawnFrameCount - mark.drawnFrameCount
    val frames = newFrames + if (mark.countedFrameDrewAfterMark) 1 else 0
    return frames.coerceAtMost(Int.MAX_VALUE.toLong()).toInt()
  }
}
