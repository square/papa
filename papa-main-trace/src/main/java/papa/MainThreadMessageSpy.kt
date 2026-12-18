package papa

import android.os.Build.VERSION
import android.os.Looper
import java.util.concurrent.CopyOnWriteArrayList

/**
 * Surfaces the main thread messages to [Tracer]s, and tells which one is running
 * ([currentMessageAsString]).
 *
 * It relies on the main [Looper] logging each message it dispatches, so on its own it only sees
 * work that runs within a main thread message. Touch and key events are dispatched outside of
 * messages, from [android.os.MessageQueue] polling its file descriptors. When PAPA's input event
 * tracking is on (the `papa_track_input_events` resource, the default), the dispatching of each
 * touch or key event to an Activity or Dialog window that doesn't already run within a main thread
 * message counts as a message too: [currentMessageAsString] describes the event, e.g.
 * `Dispatching MotionEvent ACTION_DOWN`, tracers get called before and after, and
 * [Handlers.onCurrentMainThreadMessageFinished] runs at the end of the dispatch. Apps can turn this
 * off by setting the `papa_spy_input_dispatch` resource to false.
 *
 * Some main thread work still runs outside of any message, and isn't reported:
 * - Idle handlers ([android.os.MessageQueue.IdleHandler]).
 * - Input events dispatched to windows that aren't an Activity or Dialog window, e.g. a
 *   PopupWindow or a Compose Popup (which DropdownMenu and tooltips use). PAPA intercepts input
 *   events through Window.Callback, which these windows don't have, and Android has no other way
 *   to wrap their input event dispatching.
 * - Key events that the window doesn't handle, which Android then uses for focus navigation.
 * - Sensor events and other file descriptor callbacks
 *   ([android.os.MessageQueue.OnFileDescriptorEventListener]).
 */
object MainThreadMessageSpy {

  fun interface Tracer {
    fun onMessageDispatch(
      messageAsString: String,
      before: Boolean
    )
  }

  private val tracers = CopyOnWriteArrayList<Tracer>()

  var enabled = false
    private set

  val isInMainThreadMessage: Boolean
    // if currentMessageAsString is null, we're not in a main thread message, e.g. we
    // could be handling touch inputs in between messages.
    get() = enabled && currentMessageAsString != null

  /**
   * Must be called only from the main thread.
   * Null if [enabled] is false or if the code calling this (from the main thread) is running
   * from outside the dispatching of a main thread message. For example,
   * [android.os.MessageQueue] may invoke idle handlers or file descriptor callbacks directly.
   * The dispatching of touch and key events counts as a message, see [MainThreadMessageSpy].
   */
  var currentMessageAsString: String? = null
    private set
    get() {
      Handlers.checkOnMainThread()
      return field
    }

  fun addTracer(tracer: Tracer) {
    Handlers.checkOnMainThread()
    check(tracers.none { it === tracer }) {
      "Tracer $tracer already in $tracers"
    }
    tracers.add(tracer)
  }

  fun removeTracer(tracer: Tracer) {
    Handlers.checkOnMainThread()
    tracers.removeAll { it === tracer }
  }

  fun startSpyingMainThreadDispatching() {
    Handlers.checkOnMainThread()
    if (VERSION.SDK_INT == 28) {
      // This is disabled on Android 9 because it can introduce crashes. The log is created by
      // concatenating several values from Message, including toString() from Message.callback, which is
      // the posted runnable. Android 9 introduced lambdas support within AOSP code, which was kept
      // "cheap" by introducing the concept of PooledLambda to avoid one new instance per lambda:
      // https://cs.android.com/android/platform/superproject/+/master:frameworks/base/core/java/com/android/internal/util/function/pooled/PooledLambda.java
      // Unfortunately, calling toString() on a PooledLambda will crash if that lambda has 0 argument
      // and doesn't return one of void, Object or Boolean.
      // The crash was fixed in Android 10:
      // https://cs.android.com/android/_/android/platform/frameworks/base/+/75632d616dbf14b6c71ea0e3a8a55c6fc963ba10
      // It's unclear how much PooledLambda was used in Android 9, but we've found at least one usage
      // that is crashing our UI tests:
      // https://cs.android.com/android/platform/superproject/+/master:frameworks/base/core/java/android/app/UiAutomation.java;l=1365-1371;drc=master
      return
    }
    enabled = true
    // Looper can log to a printer before and after each message. We leverage this to surface the
    // beginning and end of every main thread message in system traces. This costs a few extra string
    // concatenations for each message handling.

    // Looper.mLogging is extracted to a local variable inside the message loop, and the same
    // reference is used for before and after. We're setting Looper.mLogging in the middle of a
    // message but won't get the "finish" callback because that local variable still references
    // null at that point.
    var before = true
    Looper.getMainLooper().setMessageLogging { messageAsString ->
      if (!enabled) {
        // We still get called here for the last message finishing after we called
        // stopSpyingMainThreadDispatching which called Looper.setMessageLogging(null)
        return@setMessageLogging
      }
      if (before) {
        currentMessageAsString = messageAsString
      }
      for (tracer in tracers) {
        tracer.onMessageDispatch(messageAsString, before = before)
      }
      if (!before) {
        currentMessageAsString = null
      }
      before = !before
    }
  }

  fun stopSpyingMainThreadDispatching() {
    Handlers.checkOnMainThread()
    currentMessageAsString = null
    enabled = false
    Looper.getMainLooper().setMessageLogging(null)
  }

  /**
   * Reports the dispatching of an input event to tracers as if it was a main thread message,
   * unless it already runs within one, e.g. a MOVE event that the Choreographer frame consumes,
   * or an event a test dispatches from a main thread message.
   *
   * @param describeInput the [currentMessageAsString] while [dispatch] runs, without the
   * `Dispatching ` prefix. Only called when the dispatching is reported.
   */
  internal fun <T> onInputDispatch(
    describeInput: () -> String,
    dispatch: () -> T
  ): T {
    // Windows with their own UI thread aren't supported.
    if (!enabled || !Handlers.isOnMainThread || currentMessageAsString != null) {
      return dispatch()
    }
    val inputAsString = "Dispatching ${describeInput()}"
    currentMessageAsString = inputAsString
    for (tracer in tracers) {
      tracer.onMessageDispatch(inputAsString, before = true)
    }
    try {
      return dispatch()
    } finally {
      // Like the Looper logging, stopSpyingMainThreadDispatching() in the middle of a dispatch
      // skips the after calls.
      if (enabled) {
        for (tracer in tracers) {
          tracer.onMessageDispatch(inputAsString, before = false)
        }
        currentMessageAsString = null
      }
    }
  }

  /**
   * Internal, we expect callers to have checked that we're on the
   * main thread and that enabled is true.
   */
  internal fun onCurrentMessageFinished(block: () -> Unit) {
    tracers.add(object : Tracer {
      override fun onMessageDispatch(
        messageAsString: String,
        before: Boolean
      ) {
        tracers.remove(this)
        block()
      }
    })
  }
}
