package papa

import android.view.InputEvent
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.ViewTreeObserver
import android.view.Window
import papa.internal.InteractionStartMark
import papa.internal.onNextPreDraw
import java.util.WeakHashMap
import kotlin.time.Duration
import kotlin.time.Duration.Companion.milliseconds

class InputEventTrigger private constructor(
  val inputEvent: InputEvent,
  val deliveryUptime: Duration,
  private val frame: NextFrame,
  /** Null for triggers created for tests. */
  internal val startMark: InteractionStartMark?
) {
  /**
   * When the gesture or key press that [inputEvent] is part of started: the time of the touch's
   * ACTION_DOWN for a [MotionEvent], or of the key's ACTION_DOWN for a [KeyEvent]. For a tap
   * (triggered by ACTION_UP), that's when the finger touched the screen, and the tapped view
   * typically showed its pressed state in response to that event. Same clock as
   * [InteractionTrigger.triggerUptime], with millisecond precision: Android doesn't expose more.
   */
  val downUptime: Duration
    get() = when (inputEvent) {
      is MotionEvent -> inputEvent.downTime.milliseconds
      is KeyEvent -> inputEvent.downTime.milliseconds
      else -> inputEvent.eventTime.milliseconds
    }

  val renderedUptime: Duration?
    get() = frame.renderedUptime
  val rendered: Boolean
    get() = renderedUptime != null

  fun onInputEventFrameRendered(listener: OnFrameRenderedListener) {
    Handlers.checkOnMainThread()
    frame.onFrameRendered(listener)
  }

  /**
   * The next frame of a window, shared by all the input events it will render.
   */
  private class NextFrame {
    var renderedUptime: Duration? = null
      private set

    private var listeners = mutableListOf<OnFrameRenderedListener>()

    fun onFrameRendered(listener: OnFrameRenderedListener) {
      renderedUptime?.let {
        listener.onFrameRendered(it)
        return
      }
      listeners += listener
    }

    fun rendered(frameRenderedUptime: Duration) {
      renderedUptime = frameRenderedUptime
      val renderedListeners = listeners
      listeners = mutableListOf()
      for (listener in renderedListeners) {
        listener.onFrameRendered(frameRenderedUptime)
      }
    }
  }

  companion object {

    /**
     * The next frame of each view hierarchy, keyed by its [ViewTreeObserver].
     *
     * A window only draws when something in it changes, so it can receive input without drawing
     * for hours: a key held down on a static screen repeats 20 times a second. Sharing one
     * [NextFrame] and one pre draw listener means the window doesn't hold on to its input events.
     *
     * Keyed by [ViewTreeObserver] rather than [Window] because a window that is removed and added
     * back (e.g. a dialog shown again) gets a new one, and the old one never pre draws again.
     */
    private val nextFrames = WeakHashMap<ViewTreeObserver, NextFrame>()

    fun createTrackingWhenFrameRendered(
      inputEventWindow: Window,
      inputEvent: InputEvent,
      deliveryUptime: Duration
    ): InputEventTrigger {
      val viewTreeObserver = inputEventWindow.peekDecorView()?.viewTreeObserver
      val frame = viewTreeObserver?.let { nextFrames[it] }
        ?: inputEventWindow.trackNextFrame(viewTreeObserver)
      return InputEventTrigger(inputEvent, deliveryUptime, frame, InteractionStartMark.now())
    }

    private fun Window.trackNextFrame(viewTreeObserver: ViewTreeObserver?): NextFrame {
      val frame = NextFrame()
      if (viewTreeObserver != null) {
        nextFrames[viewTreeObserver] = frame
      }
      onNextPreDraw {
        // Input delivered from now on is rendered by the frame after this one.
        if (viewTreeObserver != null) {
          nextFrames.remove(viewTreeObserver)
        }
        // When compiling with Java11 we get AbstractMethodError at runtime when this is a lambda.
        @Suppress("ObjectLiteralToLambda")
        Choreographers.postOnCurrentFrameRendered(object : OnFrameRenderedListener {
          override fun onFrameRendered(frameRenderedUptime: Duration) {
            frame.rendered(frameRenderedUptime)
          }
        })
      }
      return frame
    }

    /**
     * Test-only helper for callers that need an [InputEventTrigger] payload without also wiring
     * frame-render tracking through a real [Window]. This keeps unit tests focused on stack and
     * payload behavior instead of Kotlin/JVM constructor details or Android frame callbacks.
     */
    internal fun createForTest(
      inputEvent: InputEvent,
      deliveryUptime: Duration
    ): InputEventTrigger {
      return InputEventTrigger(inputEvent, deliveryUptime, NextFrame(), startMark = null)
    }
  }
}

fun InteractionTrigger.toInputEventTriggerOrNull(): InteractionTriggerWithPayload<InputEventTrigger>? {
  @Suppress("UNCHECKED_CAST")
  return if (this is InteractionTriggerWithPayload<*> && payload is InputEventTrigger) {
    this as InteractionTriggerWithPayload<InputEventTrigger>
  } else {
    null
  }
}
