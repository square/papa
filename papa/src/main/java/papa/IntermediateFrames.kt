package papa

/**
 * The frames that windows drew while an interaction was in flight: from its trigger (where
 * [InteractionUpdated.FrameRendered.frameCount] starts) to the frame that showed its result,
 * excluded. Read from FrameMetrics on PAPA's frame metrics thread, so this adds no work to the
 * main thread.
 */
data class IntermediateFrames(
  /**
   * How many window frames had their FrameMetrics reported. Each window's frame counts, and so do
   * frames that RenderThread drew on its own (e.g. for a ripple), so this can be more than
   * `frameCount - 1`.
   */
  val count: Int,
  /**
   * About how many window frames had their FrameMetrics report dropped by the platform, counted
   * from the drops reported along with the reported frames. They aren't in the other values.
   */
  val missingCount: Int,
  /**
   * How many of these frames missed their deadline ([WindowFrame.missedVsyncCount] > 0), like
   * `dumpsys gfxinfo` counts janky frames. A window's first draw doesn't count: the platform
   * expects it to be slow.
   */
  val jankyCount: Int,
  /**
   * Total of [WindowFrame.missedVsyncCount] across these frames, first draws excluded: roughly
   * how many refreshes of the display showed a stale frame.
   */
  val missedVsyncCount: Int,
  /**
   * The frame with the longest time from [WindowFrame.intendedVsyncUptime] to
   * [WindowFrame.frameCompletedUptime]: the longest the display waited for a frame the app had
   * scheduled. Null when no frame was reported. A main thread busy while no frame was scheduled
   * doesn't show here.
   */
  val longest: WindowFrame?
)
