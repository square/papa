package papa.test

import android.app.Activity
import android.app.Dialog
import android.graphics.Point
import android.os.Build.VERSION
import android.os.SystemClock
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.widget.Button
import android.widget.PopupWindow
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.layout.LayoutCoordinates
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.positionOnScreen
import androidx.compose.ui.platform.ComposeView
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Popup
import androidx.test.core.app.ActivityScenario
import androidx.test.platform.app.InstrumentationRegistry
import com.google.common.truth.Truth.assertThat
import org.junit.Rule
import org.junit.Test
import papa.MainThreadMessageSpy
import papa.MainThreadMessageSpy.Tracer
import papa.test.utilities.ComposeTestActivity
import papa.test.utilities.SkipTestIf
import papa.test.utilities.TestActivity
import papa.test.utilities.dismissCheckForUpdates
import papa.test.utilities.getOnMainSync
import papa.test.utilities.runOnMainSync
import papa.test.utilities.sendTap
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit.SECONDS

/**
 * Which windows [MainThreadMessageSpy] reports input event dispatching for. PAPA intercepts input
 * events through Window.Callback, which only PhoneWindows (activities and dialogs) have.
 */
class InputDispatchWindowsTest {

  @get:Rule
  val skipTestRule = SkipTestIf {
    VERSION.SDK_INT == 28
  }

  /** Compose runs clickable's onClick while it dispatches the ACTION_UP, not in a posted message. */
  @Test
  fun compose_clickable_in_activity_is_reported() {
    val events = recordComposeClick { ClickTargetBox(it) }

    assertThat(events).containsExactly(
      "before Dispatching MotionEvent ACTION_DOWN",
      "after Dispatching MotionEvent ACTION_DOWN",
      "before Dispatching MotionEvent ACTION_UP",
      "onClick in Dispatching MotionEvent ACTION_UP",
      "after Dispatching MotionEvent ACTION_UP"
    ).inOrder()
  }

  /** A Compose Popup is a view added to the WindowManager, not a PhoneWindow. */
  @Test
  fun compose_clickable_in_compose_popup_is_not_reported() {
    val events = recordComposeClick { target ->
      Popup {
        ClickTargetBox(target)
      }
    }

    assertThat(events).containsExactly("onClick in null")
  }

  @Test
  fun touch_in_dialog_is_reported() {
    val events = recordWindowTouch { activity, content ->
      Dialog(activity).apply {
        setContentView(content)
        show()
      }
    }

    assertThat(events).containsExactly(
      "before Dispatching MotionEvent ACTION_DOWN",
      "ACTION_DOWN in Dispatching MotionEvent ACTION_DOWN",
      "after Dispatching MotionEvent ACTION_DOWN",
      "before Dispatching MotionEvent ACTION_UP",
      "ACTION_UP in Dispatching MotionEvent ACTION_UP",
      "after Dispatching MotionEvent ACTION_UP"
    ).inOrder()
  }

  /** A PopupWindow is a view added to the WindowManager, not a PhoneWindow. */
  @Test
  fun touch_in_popup_window_is_not_reported() {
    val events = recordWindowTouch { activity, content ->
      PopupWindow(content, 400, 400).apply {
        showAtLocation(activity.window.decorView, Gravity.CENTER, 0, 0)
      }
    }

    assertThat(events).containsExactly("ACTION_DOWN in null", "ACTION_UP in null").inOrder()
  }

  private class ClickTarget(
    val events: MutableList<String>
  ) {
    val positioned = CountDownLatch(1)

    /** Main thread only. */
    var coordinates: LayoutCoordinates? = null
  }

  @Composable
  private fun ClickTargetBox(target: ClickTarget) {
    Box(
      Modifier
        .size(100.dp)
        .onGloballyPositioned { coordinates ->
          target.coordinates = coordinates
          target.positioned.countDown()
        }
        .clickable {
          target.events += "onClick in ${MainThreadMessageSpy.currentMessageAsString}"
        }
    )
  }

  /**
   * Taps the [ClickTarget] that [content] shows, and returns what its onClick and a tracer of input
   * events recorded.
   */
  private fun recordComposeClick(content: @Composable (ClickTarget) -> Unit): List<String> {
    val events = mutableListOf<String>()
    val target = ClickTarget(events)
    val tracer = inputDispatchTracer(events)
    ActivityScenario.launch(ComposeTestActivity::class.java).use { scenario ->
      dismissCheckForUpdates()
      lateinit var activity: ComposeTestActivity
      scenario.onActivity { launchedActivity ->
        activity = launchedActivity
        MainThreadMessageSpy.addTracer(tracer)
        activity.setContentView(
          ComposeView(activity).apply {
            setContent {
              content(target)
            }
          }
        )
      }
      try {
        check(target.positioned.await(5, SECONDS))
        waitForWindowFocus(activity)
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        instrumentation.waitForIdleSync()
        val center = getOnMainSync {
          val coordinates = target.coordinates!!
          val topLeft = coordinates.positionOnScreen()
          Point(
            (topLeft.x + coordinates.size.width / 2).toInt(),
            (topLeft.y + coordinates.size.height / 2).toInt()
          )
        }
        center.sendTap()
        instrumentation.waitForIdleSync()
      } finally {
        runOnMainSync {
          MainThreadMessageSpy.removeTracer(tracer)
        }
      }
    }
    return events
  }

  /**
   * Shows a window with [showWindow], with a view that records the main thread message it gets
   * each touch event in, taps that view and returns what it and a tracer of input events recorded.
   */
  private fun recordWindowTouch(showWindow: (TestActivity, View) -> Any): List<String> {
    val events = mutableListOf<String>()
    val tracer = inputDispatchTracer(events)
    lateinit var content: View
    ActivityScenario.launch(TestActivity::class.java).use { scenario ->
      dismissCheckForUpdates()
      var window: Any? = null
      scenario.onActivity { activity ->
        MainThreadMessageSpy.addTracer(tracer)
        content = Button(activity).apply {
          text = "Touch Me"
          setOnTouchListener { _, motionEvent ->
            val action = MotionEvent.actionToString(motionEvent.action)
            events += "$action in ${MainThreadMessageSpy.currentMessageAsString}"
            true
          }
        }
        window = showWindow(activity, content)
      }
      try {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        instrumentation.waitForIdleSync()
        val center = getOnMainSync {
          val location = IntArray(2)
          content.getLocationOnScreen(location)
          Point(location[0] + content.width / 2, location[1] + content.height / 2)
        }
        center.sendTap()
        instrumentation.waitForIdleSync()
      } finally {
        runOnMainSync {
          MainThreadMessageSpy.removeTracer(tracer)
          when (val shownWindow = window) {
            is Dialog -> shownWindow.dismiss()
            is PopupWindow -> shownWindow.dismiss()
          }
        }
      }
    }
    return events
  }

  /** Taps sent before the activity window has focus can go to the previous window. */
  private fun waitForWindowFocus(activity: Activity) {
    val deadline = SystemClock.uptimeMillis() + 5_000
    while (!getOnMainSync { activity.hasWindowFocus() }) {
      check(SystemClock.uptimeMillis() < deadline) { "$activity window never got focus" }
      SystemClock.sleep(10)
    }
  }

  /** Records tracer calls for input event dispatching, which starts with "Dispatching ". */
  private fun inputDispatchTracer(events: MutableList<String>) = Tracer { messageAsString, before ->
    if (messageAsString.startsWith("Dispatching ")) {
      events += "${if (before) "before" else "after"} $messageAsString"
    }
  }
}
