package papa

import kotlin.time.Duration

sealed interface InteractionUpdated<EventType : Any> {
  val interaction: InteractionInFlight<EventType>

  sealed interface WithEvent<EventType : Any> : InteractionUpdated<EventType> {
    val event: SentEvent<EventType>
  }

  sealed interface Canceled<EventType : Any> : InteractionUpdated<EventType>

  data class Started<EventType : Any>(
    override val event: SentEvent<EventType>,
    override val interaction: InteractionInFlight<EventType>
  ) : WithEvent<EventType>

  data class EventRecorded<EventType : Any>(
    override val event: SentEvent<EventType>,
    override val interaction: InteractionInFlight<EventType>
  ) : WithEvent<EventType>

  data class CanceledOnEvent<EventType : Any>(
    override val event: SentEvent<EventType>,
    override val interaction: InteractionInFlight<EventType>,
    val reason: String
  ) : WithEvent<EventType>, Canceled<EventType>

  data class CanceledOnRuleRemoved<EventType : Any>(
    override val interaction: InteractionInFlight<EventType>
  ) : InteractionUpdated<EventType>, Canceled<EventType>

  data class CanceledOnTimeout<EventType : Any>(
    val timeout: Duration,
    override val interaction: InteractionInFlight<EventType>
  ) : InteractionUpdated<EventType>, Canceled<EventType>

  data class Finished<EventType : Any>(
    override val event: SentEvent<EventType>,
    override val interaction: InteractionInFlight<EventType>
  ) : WithEvent<EventType>

  /**
   * The frame that should show the interaction's result is done: delivered once the FrameMetrics
   * of the windows that drew it arrive, usually within 1 to 3 frames, or right after that frame
   * (after a hop to PAPA's frame metrics thread) when no window drew. When a window added since the interaction started hadn't drawn yet, that
   * frame is the one in which it drew its first frame, up to 2 frames later (see
   * [FrameTimes.NotDrawn]). [frameTimes] tells whether and when it was rendered.
   */
  data class FrameRendered<EventType : Any>(
    override val event: SentEvent<EventType>,
    override val interaction: InteractionInFlight<EventType>,
    val frameTimes: FrameTimes,
    /**
     * How many frames were drawn from the interaction's trigger up to and including the frame
     * that shows its result. The count starts when PAPA dispatched the trigger's input event, for
     * interactions triggered by an [InputEventTrigger] created by PAPA's input tracking, and when
     * the interaction started otherwise. 1 means the result showed in the first frame drawn after
     * that, more means intermediate states were displayed. Only frames in which a window drew
     * count. With [FrameTimes.NotDrawn], only frames drawn before the interaction finished count.
     */
    val frameCount: Int,
    /**
     * The frames drawn while the interaction was in flight, from where [frameCount] starts to the
     * frame that showed its result, excluded.
     */
    val intermediateFrames: IntermediateFrames,
    /**
     * What the main thread did from where [frameCount] starts to when it was done with the frame
     * that showed the result.
     */
    val mainThread: MainThreadActivity
  ) : WithEvent<EventType>
}
