package papa

import papa.InteractionResult.Finished
import papa.InteractionUpdated.CanceledOnEvent
import papa.InteractionUpdated.CanceledOnTimeout
import papa.InteractionUpdated.FrameRendered
import kotlin.time.Duration
import kotlin.time.Duration.Companion.nanoseconds
import kotlin.time.DurationUnit.MILLISECONDS

fun interface InteractionResultListener<EventType : Any> {
  fun onInteractionResult(result: InteractionResult<EventType>)
}

@Deprecated("InteractionResultListener is replaced with InteractionUpdateListener")
fun <EventType : Any> InteractionResultListener<EventType>.asInteractionUpdateListener(): InteractionUpdateListener<EventType> {
  return InteractionUpdateListener { update ->
    when (update) {
      is CanceledOnTimeout -> {
        onInteractionResult(
          InteractionResult.Canceled(
            data = InteractionResultDataPayload(
              interactionTrigger = update.interaction.interactionTrigger,
              // This has been removed.
              runningFrameCount = 0,
              sentEvents = update.interaction.sentEvents
            ),
            cancelUptime = System.nanoTime().nanoseconds,
            cancelReason = "Timeout after ${update.timeout}"
          )
        )
      }

      is CanceledOnEvent -> {
        onInteractionResult(
          InteractionResult.Canceled(
            data = InteractionResultDataPayload(
              interactionTrigger = update.interaction.interactionTrigger,
              // This has been removed.
              runningFrameCount = 0,
              sentEvents = update.interaction.sentEvents
            ),
            cancelUptime = update.event.uptime,
            cancelReason = update.reason
          )
        )
      }

      is FrameRendered -> {
        val data = InteractionResultDataPayload(
          interactionTrigger = update.interaction.interactionTrigger,
          // This has been removed.
          runningFrameCount = 0,
          sentEvents = update.interaction.sentEvents
        )
        when (val frameTimes = update.frameTimes) {
          is FrameTimes.Drawn -> onInteractionResult(
            Finished(
              data = data,
              endFrameRenderedUptime = frameTimes.renderThreadDoneUptime
            )
          )
          // The frame was drawn, only its FrameMetrics are missing: fall back to the main thread
          // time, which is what this API reported before FrameMetrics.
          is FrameTimes.FrameMetricsMissing -> onInteractionResult(
            Finished(
              data = data,
              endFrameRenderedUptime = frameTimes.mainThreadDoneUptime
            )
          )
          FrameTimes.NotDrawn -> onInteractionResult(
            InteractionResult.Canceled(
              data = data,
              cancelReason = "Not drawn",
              cancelUptime = update.event.uptime
            )
          )
        }
      }
      else -> {}
    }
  }
}

sealed class InteractionResult<EventType : Any>(
  data: InteractionResultData<EventType>
) : InteractionResultData<EventType> by data {

  /**
   * An interaction that was started and then canceled.
   */
  class Canceled<EventType : Any>(
    data: InteractionResultData<EventType>,
    val cancelReason: String,
    val cancelUptime: Duration
  ) : InteractionResult<EventType>(data) {
    val startToCancel: Duration
      get() = cancelUptime - sentEvents.first().uptime
  }

  /**
   * An interaction that was started, finished and the UI change was visible to the user
   * (frame rendered).
   */
  class Finished<EventType : Any>(
    data: InteractionResultData<EventType>,
    val endFrameRenderedUptime: Duration
  ) : InteractionResult<EventType>(data) {
    val startToEndFrameRendered: Duration
      get() = endFrameRenderedUptime - sentEvents.first().uptime
  }

  override fun toString(): String {
    return buildString {
      append("InteractionResult.${this@InteractionResult::class.java.simpleName}")
      append("(")
      append(
        when (this@InteractionResult) {
          is Canceled<*> ->
            "cancelReason=\"$cancelReason\", startToCancel=${
            startToCancel.toString(MILLISECONDS)
            }, "

          is Finished<*> ->
            "startToEndFrameRendered=${
            startToEndFrameRendered.toString(MILLISECONDS)
            }, "
        }
      )
      append("runningFrameCount=$runningFrameCount, ")
      append("events=${sentEvents.map { it.event }}, ")
      interactionTrigger?.let {
        append(
          "inputToStart=${
          (sentEvents.first().uptime - it.triggerUptime).toString(
            MILLISECONDS
          )
          }, "
        )
      }
      append("interactionInput=$interactionTrigger")
      append(")")
    }
  }
}

interface InteractionResultData<EventType : Any> {
  /**
   * Interaction input that was automatically detected when the interaction started to be tracked,
   * if any.
   */
  val interactionTrigger: InteractionTrigger?

  /**
   * The number of frames that were rendered between the first and the last event in [sentEvents]
   */
  val runningFrameCount: Int

  val sentEvents: List<SentEvent<EventType>>
}

class InteractionResultDataPayload<EventType : Any>(
  override val interactionTrigger: InteractionTrigger?,
  override val runningFrameCount: Int,
  override val sentEvents: List<SentEvent<EventType>>
) : InteractionResultData<EventType>
