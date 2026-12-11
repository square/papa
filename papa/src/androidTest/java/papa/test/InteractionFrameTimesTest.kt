package papa.test

import android.app.Dialog
import android.graphics.Canvas
import android.graphics.Color
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.view.Choreographer
import android.view.KeyEvent
import android.view.View
import android.view.ViewGroup
import android.view.ViewTreeObserver
import android.widget.TextView
import androidx.test.core.app.ActivityScenario
import androidx.test.espresso.Espresso
import androidx.test.espresso.IdlingRegistry
import androidx.test.espresso.IdlingResource
import androidx.test.platform.app.InstrumentationRegistry
import com.google.common.truth.Truth.assertThat
import com.google.common.truth.Truth.assertWithMessage
import org.junit.Test
import papa.FrameTimes
import papa.InputEventTrigger
import papa.InteractionRuleClient
import papa.InteractionTriggerWithPayload
import papa.InteractionUpdated
import papa.InteractionUpdated.FrameRendered
import papa.MainThreadActivity
import papa.MainThreadTriggerStack
import papa.RemovableInteraction
import papa.test.utilities.TestActivity
import papa.test.utilities.dismissCheckForUpdates
import papa.test.utilities.getOnMainSync
import papa.test.utilities.runOnMainSync
import java.util.concurrent.CountDownLatch
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit.SECONDS
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong
import kotlin.time.Duration
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.nanoseconds
import kotlin.time.Duration.Companion.seconds

class InteractionFrameTimesTest {

  @Test fun nothing_drawn_reports_NotDrawn_with_main_thread_time() {
    withInteractionClient { _, client, frameRendered ->
      val finishUptime = AtomicLong()
      runOnMainSync {
        // Nothing changes on screen.
        client.sendEvent(START)
        client.sendEvent(FINISH)
        finishUptime.set(System.nanoTime())
      }

      val frameTimes = frameRendered().frameTimes
      assertThat(frameTimes).isInstanceOf(FrameTimes.NotDrawn::class.java)
      assertThat((frameTimes as FrameTimes.NotDrawn).mainThreadDoneUptime)
        .isGreaterThan(finishUptime.get().nanoseconds)
    }
  }

  @Test fun window_frame_is_reported_after_it_completes_and_before_FrameRendered() {
    withInteractionClient { activity, client, frameRendered ->
      runOnMainSync {
        client.sendEvent(START)
        activity.window.decorView.setBackgroundColor(Color.RED)
        client.sendEvent(FINISH)
      }

      val frameTimes = frameRendered().frameTimes
      val receivedUptime = System.nanoTime().nanoseconds
      assertThat(frameTimes).isInstanceOf(FrameTimes.Drawn::class.java)
      val windowFrame = (frameTimes as FrameTimes.Drawn).windowFrames.single()
      assertThat(windowFrame.reportedUptime).isAtLeast(windowFrame.frameCompletedUptime)
      assertThat(windowFrame.reportedUptime).isAtMost(receivedUptime)
    }
  }

  @Test fun frame_count_starts_at_the_input_event_trigger() {
    withInteractionClient { activity, client, frameRendered ->
      val content = activity.findViewById<View>(android.R.id.content)
      lateinit var trigger: InteractionTriggerWithPayload<InputEventTrigger>
      val drewAfterTrigger = CountDownLatch(1)
      runOnMainSync {
        val deliveryUptime = System.nanoTime().nanoseconds
        val keyEvent = KeyEvent(KeyEvent.ACTION_UP, KeyEvent.KEYCODE_ENTER)
        trigger = InteractionTriggerWithPayload(
          triggerUptime = deliveryUptime,
          name = "key",
          interactionTrace = null,
          payload = InputEventTrigger.createTrackingWhenFrameRendered(
            inputEventWindow = activity.window,
            inputEvent = keyEvent,
            deliveryUptime = deliveryUptime
          )
        )
        content.viewTreeObserver.addOnDrawListener { drewAfterTrigger.countDown() }
        // A frame drawn between the trigger and the interaction start, e.g. a pressed state.
        content.invalidate()
      }
      assertThat(drewAfterTrigger.await(10, SECONDS)).isTrue()
      InstrumentationRegistry.getInstrumentation().waitForIdleSync()

      runOnMainSync {
        MainThreadTriggerStack.triggeredBy(trigger, endTraceAfterBlock = false) {
          client.sendEvent(START)
        }
        content.invalidate()
        client.sendEvent(FINISH)
      }

      assertThat(frameRendered().frameCount).isEqualTo(2)
    }
  }

  @Test fun frames_drawn_before_the_result_are_intermediate_frames() {
    withInteractionClient { activity, client, frameRendered ->
      val content = activity.findViewById<View>(android.R.id.content)
      runOnMainSync {
        client.sendEvent(START)
        content.invalidate()
        var framesLeft = 3
        // Frame callbacks run before the traversal, so each of these frames draws. The
        // interaction finishes in the third one, which shows the result.
        Choreographer.getInstance().postFrameCallback(object : Choreographer.FrameCallback {
          override fun doFrame(frameTimeNanos: Long) {
            framesLeft--
            if (framesLeft > 0) {
              content.invalidate()
              Choreographer.getInstance().postFrameCallback(this)
            } else {
              content.invalidate()
              client.sendEvent(FINISH)
            }
          }
        })
      }

      val rendered = frameRendered()
      assertThat(rendered.frameCount).isEqualTo(3)
      assertThat(rendered.intermediateFrames.count).isEqualTo(2)
      assertThat(rendered.intermediateFrames.longest).isNotNull()
      val drawn = rendered.frameTimes as FrameTimes.Drawn
      val windowFrame = drawn.windowFrames.single()
      assertThat(windowFrame.windowTitle).contains(TestActivity::class.java.name)
      assertThat(windowFrame.isDrawnByMainThread).isTrue()
      assertThat(windowFrame.renderThreadDoneUptime).isEqualTo(drawn.renderThreadDoneUptime)
    }
  }

  @Test fun main_thread_activity_times_the_messages_of_the_interaction() {
    withInteractionClient { activity, client, frameRendered ->
      val content = activity.findViewById<View>(android.R.id.content)
      runOnMainSync {
        client.sendEvent(START)
        Handler(Looper.getMainLooper()).post(
          SlowMessage {
            // Busy but not on a CPU.
            Thread.sleep(50)
            content.invalidate()
            client.sendEvent(FINISH)
          }
        )
      }

      val mainThread = frameRendered().mainThread
      if (Build.VERSION.SDK_INT == 28) {
        // MainThreadMessageSpy is always off on API 28.
        assertThat(mainThread).isInstanceOf(MainThreadActivity.CpuOnly::class.java)
        return@withInteractionClient
      }
      val withLooperSpy = mainThread as MainThreadActivity.WithLooperSpy
      assertThat(withLooperSpy.longestMessage.description).contains(SlowMessage::class.java.name)
      assertThat(withLooperSpy.longestMessage.duration).isAtLeast(50.milliseconds)
      assertThat(withLooperSpy.busyDuration).isAtLeast(withLooperSpy.longestMessage.duration)
      // The message that started the interaction, the slow one, and the frame.
      assertThat(withLooperSpy.messageCount).isAtLeast(3)
      assertThat(withLooperSpy.cpuDuration).isLessThan(withLooperSpy.busyDuration)
    }
  }

  private class SlowMessage(private val block: () -> Unit) : Runnable {
    override fun run() = block()
  }

  // Up to API 28, a new window skips drawing in its first traversal.
  @Test fun dialog_shown_when_finishing_reports_its_first_frame() {
    withInteractionClient { activity, client, frameRendered ->
      val dialogFirstDrawUptime = AtomicLong()
      runOnMainSync {
        client.sendEvent(START)
        showDialog(activity, dialogFirstDrawUptime)
        client.sendEvent(FINISH)
      }

      assertReportedFrameAfterDialogFirstDraw(frameRendered(), dialogFirstDrawUptime)
    }
  }

  // A window added during a traversal has its first traversal in the next frame.
  @Test fun dialog_shown_during_traversal_after_finishing_reports_its_first_frame() {
    withInteractionClient { activity, client, frameRendered ->
      val dialogFirstDrawUptime = AtomicLong()
      runOnMainSync {
        client.sendEvent(START)
        client.sendEvent(FINISH)
        val content = activity.findViewById<View>(android.R.id.content)
        content.viewTreeObserver.addOnGlobalLayoutListener(
          object : ViewTreeObserver.OnGlobalLayoutListener {
            override fun onGlobalLayout() {
              content.viewTreeObserver.removeOnGlobalLayoutListener(this)
              showDialog(activity, dialogFirstDrawUptime)
            }
          }
        )
        // The activity window draws in the next frame, the dialog in a later one.
        content.requestLayout()
        content.invalidate()
      }

      assertReportedFrameAfterDialogFirstDraw(frameRendered(), dialogFirstDrawUptime)
    }
  }

  // E.g. an interaction that finishes when its result is drawn, from a draw modifier.
  @Test fun finishing_while_a_window_draws_reports_that_frame() {
    withInteractionClient { activity, client, frameRendered ->
      val finishOnDraw = AtomicBoolean()
      val view = getOnMainSync {
        object : View(activity) {
          override fun onDraw(canvas: Canvas) {
            super.onDraw(canvas)
            if (finishOnDraw.getAndSet(false)) {
              client.sendEvent(FINISH)
            }
          }
        }.also { view ->
          activity.findViewById<ViewGroup>(android.R.id.content)
            .addView(view, ViewGroup.LayoutParams(100, 100))
        }
      }
      InstrumentationRegistry.getInstrumentation().waitForIdleSync()
      runOnMainSync {
        client.sendEvent(START)
        finishOnDraw.set(true)
        // Something has to change on screen: RenderThread skips frames that don't change anything,
        // and doesn't report FrameMetrics for them.
        view.setBackgroundColor(Color.RED)
      }

      val frameTimes = frameRendered().frameTimes
      assertThat(frameTimes).isInstanceOf(FrameTimes.Drawn::class.java)
      val drawn = frameTimes as FrameTimes.Drawn
      assertThat(drawn.missingWindowCount).isEqualTo(0)
      assertThat(drawn.windowFrames.single().windowTitle).contains(TestActivity::class.java.name)
    }
  }

  // Espresso runs main thread messages from within one of its own, e.g. in Espresso.onIdle(), so
  // frames run nested in an Espresso message.
  @Test fun finishing_in_a_frame_run_by_espresso_reports_that_frame() {
    withInteractionClient { activity, client, frameRendered ->
      val finishInFrame = object : IdlingResource {
        private var started = false

        @Volatile private var finished = false
        private var callback: IdlingResource.ResourceCallback? = null

        override fun getName() = "finishInFrame"

        override fun registerIdleTransitionCallback(callback: IdlingResource.ResourceCallback) {
          this.callback = callback
        }

        // Called on the main thread, from within Espresso's loop.
        override fun isIdleNow(): Boolean {
          if (!started) {
            started = true
            val content = activity.findViewById<View>(android.R.id.content)
            var layoutRequested = false
            content.viewTreeObserver.addOnDrawListener {
              if (finished && !layoutRequested) {
                layoutRequested = true
                // The window traverses in the next frame but draws nothing, as it does when
                // WindowManager resizes it without changing its frame.
                content.requestLayout()
              }
            }
            client.sendEvent(START)
            content.invalidate()
            Choreographer.getInstance().postFrameCallback {
              client.sendEvent(FINISH)
              finished = true
              callback?.onTransitionToIdle()
            }
          }
          return finished
        }
      }
      IdlingRegistry.getInstance().register(finishInFrame)
      try {
        Espresso.onIdle()
      } finally {
        IdlingRegistry.getInstance().unregister(finishInFrame)
      }

      val frameTimes = frameRendered().frameTimes
      assertThat(frameTimes).isInstanceOf(FrameTimes.Drawn::class.java)
      val drawn = frameTimes as FrameTimes.Drawn
      assertThat(drawn.missingWindowCount).isEqualTo(0)
      assertThat(drawn.windowFrames.single().windowTitle).contains(TestActivity::class.java.name)
    }
  }

  // From API 31, a window removed right after it drew never gets the FrameMetrics report of that
  // frame. Up to API 30, the report arrives before PAPA sees the removal.
  @Test fun window_removed_after_drawing_the_result_is_not_waited_for() {
    withInteractionClient { activity, client, frameRendered ->
      val (dialog, text) = showDrawnDialog(activity)
      val finishUptime = AtomicLong()
      runOnMainSync {
        dialog.window!!.decorView.viewTreeObserver.addOnDrawListener(
          onFirstDraw { Handler(Looper.getMainLooper()).post { dialog.dismiss() } }
        )
        client.sendEvent(START)
        text.text = "Changed"
        client.sendEvent(FINISH)
        finishUptime.set(System.nanoTime())
      }

      val rendered = frameRendered()
      assertDeliveredWithoutWaitingForMissingReports(finishUptime)
      assertThat(rendered.frameTimes).isNotInstanceOf(FrameTimes.NotDrawn::class.java)
    }
  }

  // From API 31, a window hidden right after it drew sometimes never gets the FrameMetrics report
  // of that frame: PAPA stops waiting for it shortly after RenderThread committed the frame.
  @Test fun window_hidden_after_drawing_the_result_is_not_waited_for() {
    withInteractionClient { activity, client, frameRendered ->
      val (dialog, text) = showDrawnDialog(activity)
      val finishUptime = AtomicLong()
      runOnMainSync {
        dialog.window!!.decorView.viewTreeObserver.addOnDrawListener(
          onFirstDraw { Handler(Looper.getMainLooper()).post { dialog.hide() } }
        )
        client.sendEvent(START)
        text.text = "Changed"
        client.sendEvent(FINISH)
        finishUptime.set(System.nanoTime())
      }

      val rendered = frameRendered()
      assertDeliveredWithoutWaitingForMissingReports(finishUptime)
      assertThat(rendered.frameTimes).isNotInstanceOf(FrameTimes.NotDrawn::class.java)
      runOnMainSync { dialog.dismiss() }
    }
  }

  // Up to API 29, a window that traverses without any view invalidated doesn't render a frame,
  // so it doesn't get a FrameMetrics report.
  @Test fun window_traversing_without_changes_is_not_waited_for() {
    withInteractionClient { activity, client, frameRendered ->
      val (dialog, text) = showDrawnDialog(activity)
      val content = activity.findViewById<View>(android.R.id.content)
      val finishUptime = AtomicLong()
      runOnMainSync {
        client.sendEvent(START)
        content.setBackgroundColor(Color.RED)
        text.requestLayout()
        client.sendEvent(FINISH)
        finishUptime.set(System.nanoTime())
      }

      val frameTimes = frameRendered().frameTimes
      assertDeliveredWithoutWaitingForMissingReports(finishUptime)
      assertThat(frameTimes).isInstanceOf(FrameTimes.Drawn::class.java)
      val drawn = frameTimes as FrameTimes.Drawn
      assertThat(drawn.missingWindowCount).isEqualTo(0)
      assertThat(drawn.windowFrames.map { it.windowTitle }).contains(
        activity.window.attributes.title.toString()
      )
      runOnMainSync { dialog.dismiss() }
    }
  }

  @Test fun only_a_window_traversing_without_changes_is_not_waited_for() {
    withInteractionClient { activity, client, frameRendered ->
      val (dialog, text) = showDrawnDialog(activity)
      val finishUptime = AtomicLong()
      runOnMainSync {
        client.sendEvent(START)
        text.requestLayout()
        client.sendEvent(FINISH)
        finishUptime.set(System.nanoTime())
      }

      val frameTimes = frameRendered().frameTimes
      assertDeliveredWithoutWaitingForMissingReports(finishUptime)
      if (Build.VERSION.SDK_INT <= 29) {
        assertThat(frameTimes).isInstanceOf(FrameTimes.NotDrawn::class.java)
      } else {
        // From API 30 that window renders a frame.
        assertThat(frameTimes).isInstanceOf(FrameTimes.Drawn::class.java)
        assertThat((frameTimes as FrameTimes.Drawn).missingWindowCount).isEqualTo(0)
      }
      runOnMainSync { dialog.dismiss() }
    }
  }

  private fun showDrawnDialog(activity: TestActivity): Pair<Dialog, TextView> {
    val dialogAndText = getOnMainSync {
      val text = TextView(activity).apply { text = "Dialog" }
      Dialog(activity).apply {
        setContentView(text)
        show()
      } to text
    }
    // Let the dialog draw and report its first frames.
    InstrumentationRegistry.getInstrumentation().waitForIdleSync()
    Thread.sleep(200)
    return dialogAndText
  }

  private fun onFirstDraw(block: () -> Unit) = object : ViewTreeObserver.OnDrawListener {
    private var drew = false
    override fun onDraw() {
      if (!drew) {
        drew = true
        block()
      }
    }
  }

  /** PAPA gives up on a missing report after 5 seconds when nothing tells it the report won't come. */
  private fun assertDeliveredWithoutWaitingForMissingReports(finishUptime: AtomicLong) {
    val elapsed = (System.nanoTime() - finishUptime.get()).nanoseconds
    assertWithMessage("Time from finish to FrameRendered").that(elapsed).isLessThan(2.seconds)
  }

  private fun showDialog(
    activity: TestActivity,
    firstDrawUptime: AtomicLong
  ) {
    val dialog = Dialog(activity)
    dialog.setContentView(TextView(activity).apply { text = "Dialog" })
    dialog.show()
    dialog.window!!.decorView.viewTreeObserver.addOnDrawListener {
      firstDrawUptime.compareAndSet(0, System.nanoTime())
    }
  }

  private fun assertReportedFrameAfterDialogFirstDraw(
    frameRendered: FrameRendered<String>,
    dialogFirstDrawUptime: AtomicLong
  ) {
    val mainThreadDoneUptime: Duration = when (val frameTimes = frameRendered.frameTimes) {
      is FrameTimes.Drawn -> frameTimes.mainThreadDoneUptime
      is FrameTimes.FrameMetricsMissing -> frameTimes.mainThreadDoneUptime
      is FrameTimes.NotDrawn -> error("Expected the dialog to draw, got $frameTimes")
    }
    assertWithMessage("Dialog first draw").that(dialogFirstDrawUptime.get()).isNotEqualTo(0)
    assertThat(mainThreadDoneUptime).isGreaterThan(dialogFirstDrawUptime.get().nanoseconds)
  }

  private fun withInteractionClient(
    block: (
      activity: TestActivity,
      client: InteractionRuleClient<String>,
      frameRendered: () -> FrameRendered<String>
    ) -> Unit
  ) {
    val updates = LinkedBlockingQueue<InteractionUpdated<String>>()
    val client = InteractionRuleClient<String> { updates += it }
    ActivityScenario.launch(TestActivity::class.java).use { scenario ->
      dismissCheckForUpdates()
      InstrumentationRegistry.getInstrumentation().waitForIdleSync()
      lateinit var activity: TestActivity
      scenario.onActivity { activity = it }
      lateinit var rule: RemovableInteraction
      runOnMainSync {
        rule = client.addInteractionRule {
          onEvent<String> {
            when (event) {
              START -> startInteraction()
              FINISH -> runningInteractions().single().finish()
            }
          }
        }
      }
      // Let the windows added by the activity launch draw before the interaction starts.
      InstrumentationRegistry.getInstrumentation().waitForIdleSync()
      fun awaitFrameRendered(): FrameRendered<String> {
        while (true) {
          val update = updates.poll(10, SECONDS) ?: error("No FrameRendered within 10 seconds")
          if (update is FrameRendered) {
            return update
          }
        }
      }
      try {
        block(activity, client, ::awaitFrameRendered)
      } finally {
        runOnMainSync { rule.remove() }
      }
    }
  }

  private companion object {
    const val START = "start"
    const val FINISH = "finish"
  }
}
