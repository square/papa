package papa.test

import androidx.test.core.app.ActivityScenario
import androidx.test.platform.app.InstrumentationRegistry
import com.google.common.truth.Truth.assertThat
import org.junit.Test
import papa.FrameTimes
import papa.InteractionRuleClient
import papa.InteractionUpdated
import papa.InteractionUpdated.FrameRendered
import papa.RemovableInteraction
import papa.test.utilities.TestActivity
import papa.test.utilities.dismissCheckForUpdates
import papa.test.utilities.runOnMainSync
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit.SECONDS
import java.util.concurrent.atomic.AtomicLong
import kotlin.time.Duration.Companion.nanoseconds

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
