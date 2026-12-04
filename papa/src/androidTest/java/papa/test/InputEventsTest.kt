package papa.test

import android.os.Build
import android.os.SystemClock
import android.view.MotionEvent
import com.google.common.truth.Truth.assertThat
import org.junit.Test
import papa.internal.eventTimeNanosBeforeApi34
import papa.internal.eventUptime
import kotlin.time.Duration.Companion.milliseconds

class InputEventsTest {

  @Test fun motion_event_uptime_is_in_the_event_time_base() {
    val eventTime = SystemClock.uptimeMillis()
    val event = MotionEvent.obtain(eventTime, eventTime, MotionEvent.ACTION_UP, 0f, 0f, 0)
    try {
      // MotionEvent.obtain only takes milliseconds.
      assertThat(event.eventUptime).isEqualTo(eventTime.milliseconds)
    } finally {
      event.recycle()
    }
  }

  @Test fun hidden_nanosecond_event_time_is_reachable_before_API_34() {
    if (Build.VERSION.SDK_INT >= 34) {
      return
    }
    val eventTime = SystemClock.uptimeMillis()
    val event = MotionEvent.obtain(eventTime, eventTime, MotionEvent.ACTION_UP, 0f, 0f, 0)
    try {
      assertThat(event.eventTimeNanosBeforeApi34()).isEqualTo(eventTime.milliseconds)
    } finally {
      event.recycle()
    }
  }
}
