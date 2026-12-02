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
   * when no window drew. [frameTimes] tells whether and when it was rendered.
   */
  data class FrameRendered<EventType : Any>(
    override val event: SentEvent<EventType>,
    override val interaction: InteractionInFlight<EventType>,
    val frameTimes: FrameTimes,
    /**
     * How many frames were drawn from the start of the interaction up to and including the frame
     * that shows its result. 1 means the result showed in the first frame drawn after the
     * interaction started, more means intermediate states were displayed. Only frames in which
     * a window drew count. With [FrameTimes.NotDrawn], only frames drawn before the interaction
     * finished count.
     */
    val frameCount: Int
  ) : WithEvent<EventType>
}
