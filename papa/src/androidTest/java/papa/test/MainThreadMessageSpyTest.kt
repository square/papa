package papa.test

import android.graphics.Point
import android.os.Build.VERSION
import android.os.Looper
import android.os.MessageQueue.OnFileDescriptorEventListener
import android.os.ParcelFileDescriptor
import android.os.SystemClock
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.View
import android.widget.Button
import androidx.test.core.app.ActivityScenario
import androidx.test.espresso.Espresso.onView
import androidx.test.espresso.assertion.ViewAssertions.matches
import androidx.test.espresso.matcher.ViewMatchers.isDisplayed
import androidx.test.espresso.matcher.ViewMatchers.isFocused
import androidx.test.espresso.matcher.ViewMatchers.withText
import androidx.test.platform.app.InstrumentationRegistry
import com.google.common.truth.Truth.assertThat
import org.junit.Rule
import org.junit.Test
import papa.Choreographers
import papa.Handlers
import papa.MainThreadMessageSpy
import papa.MainThreadMessageSpy.Tracer
import papa.MainThreadTriggerStack
import papa.internal.InputTracker
import papa.mainThreadMessageScopedLazy
import papa.test.utilities.SkipTestIf
import papa.test.utilities.TestActivity
import papa.test.utilities.dismissCheckForUpdates
import papa.test.utilities.getOnMainSync
import papa.test.utilities.location
import papa.test.utilities.runOnMainSync
import papa.test.utilities.sendTap
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit.SECONDS
import kotlin.time.Duration

class MainThreadMessageSpyTest {

  @get:Rule
  val skipTestRule = SkipTestIf {
    VERSION.SDK_INT == 28
  }

  @Test fun current_message_set_to_runnable_to_string() {
    val runnableRan = CountDownLatch(1)
    var runnableCurrentMessageAsString: String? = null

    class MyRunnable : Runnable {
      override fun run() {
        runnableCurrentMessageAsString = MainThreadMessageSpy.currentMessageAsString
        runnableRan.countDown()
      }

      override fun toString(): String {
        return "Baguette"
      }
    }

    Handlers.mainThreadHandler.post(MyRunnable())
    check(runnableRan.await(5, SECONDS))

    assertThat(runnableCurrentMessageAsString).doesNotContain("MyRunnable")
    assertThat(runnableCurrentMessageAsString).contains("Baguette")
  }

  @Test fun onCurrentMessageFinished_runs_at_end_of_current_post() {
    val runnablesRan = CountDownLatch(3)
    val runOrder = mutableListOf<String>()

    Handlers.mainThreadHandler.post {
      Handlers.mainThreadHandler.post {
        runOrder += "second post"
        runnablesRan.countDown()
      }
      Handlers.onCurrentMainThreadMessageFinished {
        runOrder += "first post finished"
        runnablesRan.countDown()
      }
      runOrder += "first post"
      runnablesRan.countDown()
    }
    check(runnablesRan.await(5, SECONDS))

    assertThat(runOrder)
      .containsExactly("first post", "first post finished", "second post")
      .inOrder()
  }

  /**
   * Input events are dispatched from the main thread Looper's native poll, outside of any main
   * thread message, through a file descriptor callback like the one this test registers. It uses
   * a pipe instead of a tap so that it doesn't depend on when the platform dispatches input:
   * touch events can also be dispatched within a Choreographer frame, when it consumes batched
   * input.
   */
  @Test fun file_descriptor_events_not_in_MainThread_Message() {
    var spyEnabled: Boolean? = null
    var isInMainThreadMessage: Boolean? = null
    var currentMessageAsString: String? = null

    val (readSide, writeSide) = ParcelFileDescriptor.createPipe()
    val handledEvent = CountDownLatch(1)
    runOnMainSync {
      Looper.getMainLooper().queue.addOnFileDescriptorEventListener(
        readSide.fileDescriptor,
        OnFileDescriptorEventListener.EVENT_INPUT
      ) { _, _ ->
        spyEnabled = MainThreadMessageSpy.enabled
        isInMainThreadMessage = MainThreadMessageSpy.isInMainThreadMessage
        currentMessageAsString = MainThreadMessageSpy.currentMessageAsString
        handledEvent.countDown()
        // Unregisters the listener.
        0
      }
    }
    ParcelFileDescriptor.AutoCloseOutputStream(writeSide).use { it.write(1) }

    check(handledEvent.await(5, SECONDS))
    readSide.close()
    assertThat(spyEnabled).isTrue()
    assertThat(currentMessageAsString).isNull()
    assertThat(isInMainThreadMessage).isFalse()
  }

  @Test
  fun no_ConcurrentModificationException_when_iterating_after_onCurrentMessageFinished_removes_its_tracer() {
    runOnMainSync {
      Handlers.onCurrentMainThreadMessageFinished {}
      Handlers.onCurrentMainThreadMessageFinished {}
    }
  }

  @Test
  fun enabled_by_default() {
    val enabled = getOnMainSync {
      MainThreadMessageSpy.enabled
    }

    assertThat(enabled).isTrue()
  }

  @Test
  fun stop_spying_disables() {
    runOnMainSync {
      MainThreadMessageSpy.stopSpyingMainThreadDispatching()
    }

    val enabled = getOnMainSync {
      MainThreadMessageSpy.enabled
    }

    assertThat(enabled).isFalse()

    runOnMainSync {
      MainThreadMessageSpy.startSpyingMainThreadDispatching()
    }
  }

  @Test
  fun currentMessageAsString_is_null_when_disabled() {
    runOnMainSync {
      MainThreadMessageSpy.stopSpyingMainThreadDispatching()
    }

    val mainThreadMessageAsString = getOnMainSync {
      MainThreadMessageSpy.currentMessageAsString
    }

    assertThat(mainThreadMessageAsString).isNull()

    runOnMainSync {
      MainThreadMessageSpy.startSpyingMainThreadDispatching()
    }
  }

  @Test
  fun new_tracer_gets_single_call_after_at_end_of_message_that_adds_tracer() {
    val traced = mutableListOf<Pair<String, Boolean>>()
    val tracer = Tracer { messageAsString, before ->
      traced += messageAsString to before
    }

    runOnMainSync {
      MainThreadMessageSpy.addTracer(tracer)
    }

    assertThat(traced).hasSize(1)
    val before = traced.first().second
    assertThat(before).isFalse()
    runOnMainSync {
      MainThreadMessageSpy.removeTracer(tracer)
    }
  }

  @Test
  fun remove_tracer_gets_before_call_but_not_after_call() {
    val traced = mutableListOf<Pair<String, Boolean>>()
    val tracer = Tracer { messageAsString, before ->
      traced += messageAsString to before
    }
    runOnMainSync {
      MainThreadMessageSpy.addTracer(tracer)
    }

    runOnMainSync {
      MainThreadMessageSpy.removeTracer(tracer)
    }

    assertThat(traced).hasSize(2)
    val before = traced.last().second
    assertThat(before).isTrue()
  }

  @Test
  fun touch_dispatched_outside_of_message_is_reported_as_message() {
    val events = recordTouchDispatch { _, location -> location.sendTap() }

    assertThat(events).containsExactly(
      "before Dispatching MotionEvent ACTION_DOWN",
      "ACTION_DOWN in Dispatching MotionEvent ACTION_DOWN, isInMainThreadMessage=true",
      "after Dispatching MotionEvent ACTION_DOWN",
      "before Dispatching MotionEvent ACTION_UP",
      "ACTION_UP in Dispatching MotionEvent ACTION_UP, isInMainThreadMessage=true",
      "after Dispatching MotionEvent ACTION_UP"
    ).inOrder()
  }

  @Test
  fun onCurrentMessageFinished_runs_at_end_of_touch_dispatch() {
    val events = recordTouchDispatch(
      onTouch = { motionEvent, events ->
        val action = MotionEvent.actionToString(motionEvent.action)
        Handlers.onCurrentMainThreadMessageFinished {
          events += "$action finished in ${MainThreadMessageSpy.currentMessageAsString}"
        }
      }
    ) { _, location -> location.sendTap() }

    assertThat(events).containsExactly(
      "before Dispatching MotionEvent ACTION_DOWN",
      "ACTION_DOWN in Dispatching MotionEvent ACTION_DOWN, isInMainThreadMessage=true",
      "after Dispatching MotionEvent ACTION_DOWN",
      "ACTION_DOWN finished in Dispatching MotionEvent ACTION_DOWN",
      "before Dispatching MotionEvent ACTION_UP",
      "ACTION_UP in Dispatching MotionEvent ACTION_UP, isInMainThreadMessage=true",
      "after Dispatching MotionEvent ACTION_UP",
      "ACTION_UP finished in Dispatching MotionEvent ACTION_UP"
    ).inOrder()
  }

  @Test
  fun touch_dispatched_within_message_is_not_reported() {
    val events = recordTouchDispatch(
      onTouch = { motionEvent, events ->
        if (motionEvent.action == MotionEvent.ACTION_UP) {
          // Shows that the window's touch interceptors ran, including InputTracker's.
          val tapTriggerCount = MainThreadTriggerStack.inputEventInteractionTriggers.size
          events += "tap triggers: $tapTriggerCount"
        }
      }
    ) { view, location ->
      runOnMainSync {
        // Unlike sendTap(), this dispatches from the current main thread message.
        val decorView = view.rootView
        val windowLocation = IntArray(2)
        decorView.getLocationOnScreen(windowLocation)
        val downTime = SystemClock.uptimeMillis()
        for (action in listOf(MotionEvent.ACTION_DOWN, MotionEvent.ACTION_UP)) {
          val motionEvent = MotionEvent.obtain(
            downTime,
            SystemClock.uptimeMillis(),
            action,
            (location.x - windowLocation[0]).toFloat(),
            (location.y - windowLocation[1]).toFloat(),
            0
          )
          decorView.dispatchTouchEvent(motionEvent)
          motionEvent.recycle()
        }
      }
    }

    // Only the touch listener, no tracer call, and the current message is the runnable that
    // dispatched the events.
    assertThat(events).hasSize(3)
    assertThat(events[0]).startsWith("ACTION_DOWN in >>>>> Dispatching to ")
    assertThat(events[0]).endsWith("isInMainThreadMessage=true")
    assertThat(events[1]).startsWith("ACTION_UP in >>>>> Dispatching to ")
    assertThat(events[1]).endsWith("isInMainThreadMessage=true")
    assertThat(events[2]).isEqualTo("tap triggers: 1")
  }

  @Test
  fun touch_dispatch_not_reported_when_turned_off() {
    runOnMainSync {
      InputTracker.spyInputDispatch = false
    }
    val events = try {
      recordTouchDispatch { _, location -> location.sendTap() }
    } finally {
      runOnMainSync {
        InputTracker.spyInputDispatch = true
      }
    }

    assertThat(events).containsExactly(
      "ACTION_DOWN in null, isInMainThreadMessage=false",
      "ACTION_UP in null, isInMainThreadMessage=false"
    ).inOrder()
  }

  /**
   * The Looper keeps calling the printer it got at the start of a message at the end of it, which
   * then skips calling tracers if the spy is stopped.
   */
  @Test
  fun stop_spying_during_dispatch_skips_after_call_like_for_messages() {
    val messageEvents = try {
      recordMessageDispatch { MainThreadMessageSpy.stopSpyingMainThreadDispatching() }
    } finally {
      runOnMainSync { MainThreadMessageSpy.startSpyingMainThreadDispatching() }
    }
    val touchEvents = try {
      recordTouchDispatch(
        onTouch = { motionEvent, _ ->
          if (motionEvent.action == MotionEvent.ACTION_DOWN) {
            MainThreadMessageSpy.stopSpyingMainThreadDispatching()
          }
        }
      ) { _, location -> location.sendTap() }
    } finally {
      runOnMainSync { MainThreadMessageSpy.startSpyingMainThreadDispatching() }
    }

    assertThat(messageEvents).containsExactly("before")
    assertThat(touchEvents).containsExactly(
      "before Dispatching MotionEvent ACTION_DOWN",
      "ACTION_DOWN in Dispatching MotionEvent ACTION_DOWN, isInMainThreadMessage=true",
      "ACTION_UP in null, isInMainThreadMessage=false"
    ).inOrder()
  }

  /**
   * The Looper keeps calling the printer it got at the start of a message at the end of it, which
   * calls tracers if the spy is on again.
   */
  @Test
  fun stop_and_start_spying_during_dispatch_keeps_after_call_like_for_messages() {
    val stopAndStart = {
      MainThreadMessageSpy.stopSpyingMainThreadDispatching()
      MainThreadMessageSpy.startSpyingMainThreadDispatching()
    }
    val messageEvents = recordMessageDispatch(stopAndStart)
    val touchEvents = recordTouchDispatch(
      onTouch = { motionEvent, _ ->
        if (motionEvent.action == MotionEvent.ACTION_DOWN) {
          stopAndStart()
        }
      }
    ) { _, location -> location.sendTap() }

    assertThat(messageEvents).containsExactly("before", "after").inOrder()
    assertThat(touchEvents).containsExactly(
      "before Dispatching MotionEvent ACTION_DOWN",
      "ACTION_DOWN in Dispatching MotionEvent ACTION_DOWN, isInMainThreadMessage=true",
      "after Dispatching MotionEvent ACTION_DOWN",
      "before Dispatching MotionEvent ACTION_UP",
      "ACTION_UP in Dispatching MotionEvent ACTION_UP, isInMainThreadMessage=true",
      "after Dispatching MotionEvent ACTION_UP"
    ).inOrder()
  }

  @Test
  fun key_dispatched_outside_of_message_is_reported_as_message() {
    val events = mutableListOf<String>()
    val tracer = inputDispatchTracer(events)
    ActivityScenario.launch(TestActivity::class.java).use { scenario ->
      dismissCheckForUpdates()
      scenario.onActivity { activity ->
        MainThreadMessageSpy.addTracer(tracer)
        val view = View(activity).apply {
          isFocusableInTouchMode = true
          setOnKeyListener { _, _, keyEvent ->
            val action = if (keyEvent.action == KeyEvent.ACTION_DOWN) "ACTION_DOWN" else "ACTION_UP"
            events += "$action in ${MainThreadMessageSpy.currentMessageAsString}"
            true
          }
        }
        activity.setContentView(view)
        check(view.requestFocus())
      }
      try {
        // Waits for the window to have focus, so that the view gets the key events.
        onView(isFocused()).check(matches(isDisplayed()))
        InstrumentationRegistry.getInstrumentation().sendKeyDownUpSync(KeyEvent.KEYCODE_A)
        runOnMainSync {}
      } finally {
        runOnMainSync {
          MainThreadMessageSpy.removeTracer(tracer)
        }
      }
    }

    assertThat(events).containsExactly(
      "before Dispatching KeyEvent ACTION_DOWN KEYCODE_A",
      "ACTION_DOWN in Dispatching KeyEvent ACTION_DOWN KEYCODE_A",
      "after Dispatching KeyEvent ACTION_DOWN KEYCODE_A",
      "before Dispatching KeyEvent ACTION_UP KEYCODE_A",
      "ACTION_UP in Dispatching KeyEvent ACTION_UP KEYCODE_A",
      "after Dispatching KeyEvent ACTION_UP KEYCODE_A"
    ).inOrder()
  }

  /**
   * Shows a view that records the main thread message it gets each touch event in, and records
   * the tracer calls for input events, while [touch] sends touch events to that view's screen
   * location.
   */
  private fun recordTouchDispatch(
    onTouch: (MotionEvent, MutableList<String>) -> Unit = { _, _ -> },
    touch: (View, Point) -> Unit
  ): List<String> {
    val events = mutableListOf<String>()
    val tracer = inputDispatchTracer(events)
    lateinit var touchedView: View
    ActivityScenario.launch(TestActivity::class.java).use { scenario ->
      dismissCheckForUpdates()
      scenario.onActivity { activity ->
        MainThreadMessageSpy.addTracer(tracer)
        activity.setContentView(
          Button(activity).apply {
            touchedView = this
            text = "Touch Me"
            setOnTouchListener { _, motionEvent ->
              val action = MotionEvent.actionToString(motionEvent.action)
              val message = MainThreadMessageSpy.currentMessageAsString
              val inMessage = MainThreadMessageSpy.isInMainThreadMessage
              events += "$action in $message, isInMainThreadMessage=$inMessage"
              onTouch(motionEvent, events)
              true
            }
          }
        )
      }
      try {
        touch(touchedView, onView(withText("Touch Me")).location)
        // Waits for the main thread to be done with the events.
        runOnMainSync {}
      } finally {
        runOnMainSync {
          MainThreadMessageSpy.removeTracer(tracer)
        }
      }
    }
    return events
  }

  /** Runs [block] in a main thread message and returns the tracer calls for that message. */
  private fun recordMessageDispatch(block: () -> Unit): List<String> {
    val events = mutableListOf<String>()
    val spiedRunnable = object : Runnable {
      override fun run() = block()

      override fun toString() = "SpiedRunnable"
    }
    val tracer = Tracer { messageAsString, before ->
      if ("SpiedRunnable" in messageAsString) {
        events += if (before) "before" else "after"
      }
    }
    runOnMainSync {
      MainThreadMessageSpy.addTracer(tracer)
    }
    try {
      Handlers.mainThreadHandler.post(spiedRunnable)
    } finally {
      // Runs after spiedRunnable is done.
      runOnMainSync {
        MainThreadMessageSpy.removeTracer(tracer)
      }
    }
    return events
  }

  /** Records tracer calls for input event dispatching, which starts with "Dispatching ". */
  private fun inputDispatchTracer(events: MutableList<String>) = Tracer { messageAsString, before ->
    if (messageAsString.startsWith("Dispatching ")) {
      events += "${if (before) "before" else "after"} $messageAsString"
    }
  }

  @Test
  fun inputTrigger_rendered_on_next_frame() {
    var isFrameRenderedInChoreographerFrame: Boolean? = null
    var inputTriggerFrameRenderedUptimeOnClick: Duration? = null
    var inputCallbackFrameRenderedUptime: Duration? = null
    var inputTriggerFrameRenderedUptime: Duration? = null
    ActivityScenario.launch(TestActivity::class.java).use { scenario ->
      dismissCheckForUpdates()
      val inputEventRendered = CountDownLatch(1)
      scenario.onActivity { activity ->
        activity.setContentView(
          Button(activity).apply {
            text = "Click Me"
            setOnTouchListener { _, motionEvent ->
              if (motionEvent.action == MotionEvent.ACTION_UP) {
                // Update UI, triggering a frame.
                text = "Got ACTION_UP"
                val tapTrigger = MainThreadTriggerStack.inputEventInteractionTriggers
                  .single()
                  .payload
                inputTriggerFrameRenderedUptimeOnClick = tapTrigger.renderedUptime
                tapTrigger.onInputEventFrameRendered { frameRenderedUptime ->
                  isFrameRenderedInChoreographerFrame = Choreographers.isInChoreographerFrame()
                  inputCallbackFrameRenderedUptime = frameRenderedUptime
                  inputTriggerFrameRenderedUptime = tapTrigger.renderedUptime
                  inputEventRendered.countDown()
                }
              }
              true
            }
          }
        )
      }

      onView(withText("Click Me")).location.sendTap()

      check(inputEventRendered.await(5, SECONDS))
    }

    assertThat(inputTriggerFrameRenderedUptimeOnClick).isNull()
    assertThat(inputCallbackFrameRenderedUptime).isEqualTo(inputTriggerFrameRenderedUptime)
    assertThat(isFrameRenderedInChoreographerFrame).isTrue()
  }

  @Test
  fun mainThreadMessageScopedLazy_value_is_cached_for_same_message() {
    val scopedLazy by mainThreadMessageScopedLazy { Any() }
    val (msg1Read1, msg1Read2) = getOnMainSync {
      scopedLazy to scopedLazy
    }

    assertThat(msg1Read1).isSameInstanceAs(msg1Read2)
  }

  @Test
  fun mainThreadMessageScopedLazy_value_is_cleared_between_messages() {
    val scopedLazy by mainThreadMessageScopedLazy { Any() }
    val msg1Read = getOnMainSync {
      scopedLazy
    }
    val msg2Read = getOnMainSync {
      scopedLazy
    }

    assertThat(msg1Read).isNotSameInstanceAs(msg2Read)
  }
}
