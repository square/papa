package papa.test

import android.os.Build.VERSION
import android.view.MotionEvent
import android.widget.Button
import androidx.test.core.app.ActivityScenario
import androidx.test.espresso.Espresso.onView
import androidx.test.espresso.matcher.ViewMatchers.withText
import com.google.common.truth.Truth.assertThat
import org.junit.Rule
import org.junit.Test
import papa.MainThreadMessageSpy
import papa.test.utilities.SkipTestIf
import papa.test.utilities.TestActivity
import papa.test.utilities.dismissCheckForUpdates
import papa.test.utilities.getOnMainSync
import papa.test.utilities.location
import papa.test.utilities.runOnMainSync
import papa.test.utilities.sendTap

class MainThreadMessageSpyTestAPI28 {

  @get:Rule
  val skipTestRule = SkipTestIf {
    VERSION.SDK_INT != 28
  }

  @Test
  fun cannot_enable_on_API_28() {
    val enabled = getOnMainSync {
      MainThreadMessageSpy.startSpyingMainThreadDispatching()
      MainThreadMessageSpy.enabled
    }

    assertThat(enabled).isFalse()
  }

  @Test
  fun currentMessageAsString_is_null_on_API_28() {
    runOnMainSync {
      MainThreadMessageSpy.startSpyingMainThreadDispatching()
    }
    val mainThreadMessageAsString = getOnMainSync {
      MainThreadMessageSpy.startSpyingMainThreadDispatching()
      MainThreadMessageSpy.currentMessageAsString
    }

    assertThat(mainThreadMessageAsString).isNull()
  }

  @Test
  fun touch_dispatch_not_reported_on_API_28() {
    val events = mutableListOf<String>()
    ActivityScenario.launch(TestActivity::class.java).use { scenario ->
      dismissCheckForUpdates()
      scenario.onActivity { activity ->
        activity.setContentView(
          Button(activity).apply {
            text = "Touch Me"
            setOnTouchListener { _, motionEvent ->
              val action = MotionEvent.actionToString(motionEvent.action)
              events += "$action in ${MainThreadMessageSpy.currentMessageAsString}"
              true
            }
          }
        )
      }
      onView(withText("Touch Me")).location.sendTap()
      runOnMainSync {}
    }

    assertThat(events).containsExactly("ACTION_DOWN in null", "ACTION_UP in null").inOrder()
  }
}
