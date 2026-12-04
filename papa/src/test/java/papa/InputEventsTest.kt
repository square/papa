package papa

import android.view.KeyEvent
import android.view.MotionEvent
import com.google.common.truth.Truth.assertThat
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import papa.internal.eventUptime
import kotlin.time.Duration.Companion.milliseconds

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28])
class InputEventsTest {

  @Test
  fun `motion event uptime is the event time`() {
    val event = MotionEvent.obtain(1_000L, 1_234L, MotionEvent.ACTION_UP, 0f, 0f, 0)

    assertThat(event.eventUptime).isEqualTo(1_234.milliseconds)
  }

  @Test
  fun `key event uptime is the event time`() {
    val event = KeyEvent(1_000L, 1_234L, KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_ENTER, 0)

    assertThat(event.eventUptime).isEqualTo(1_234.milliseconds)
  }
}
