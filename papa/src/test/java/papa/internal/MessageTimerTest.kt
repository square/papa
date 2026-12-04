package papa.internal

import com.google.common.truth.Truth.assertThat
import org.junit.Test

class MessageTimerTest {

  private val timer = MessageTimer()

  @Test
  fun `activity since a mark covers the messages that finished since`() {
    message("before", start = 0, end = 50)
    val mark = timer.mark()
    message("first", start = 60, end = 70)
    message("second", start = 80, end = 100)

    val activity = timer.activitySince(mark)!!
    assertThat(activity.busyNanos).isEqualTo(30)
    assertThat(activity.messageCount).isEqualTo(2)
    assertThat(activity.longestMessage.description).isEqualTo("second")
    assertThat(activity.longestMessage.startUptime.inWholeNanoseconds).isEqualTo(80)
    assertThat(activity.longestMessage.duration.inWholeNanoseconds).isEqualTo(20)
  }

  @Test
  fun `longest message since a mark ignores longer messages before it`() {
    message("long before", start = 0, end = 100)
    message("short before", start = 100, end = 105)
    val mark = timer.mark()
    message("short", start = 110, end = 112)
    message("longest since", start = 120, end = 150)
    message("shorter", start = 150, end = 160)

    assertThat(timer.activitySince(mark)!!.longestMessage.description).isEqualTo("longest since")
  }

  @Test
  fun `message running at the mark counts in full once it finishes`() {
    timer.onMessageDispatch(">>>>> Dispatching to running", before = true, nowNanos = 0)
    val mark = timer.mark()
    timer.onMessageDispatch("<<<<< Finished to running", before = false, nowNanos = 40)

    val activity = timer.activitySince(mark)!!
    assertThat(activity.busyNanos).isEqualTo(40)
    assertThat(activity.longestMessage.description).isEqualTo("running")
  }

  @Test
  fun `no message finished since the mark`() {
    message("before", start = 0, end = 50)
    val mark = timer.mark()

    assertThat(timer.activitySince(mark)).isNull()
  }

  @Test
  fun `message running when timing started is ignored`() {
    val mark = timer.mark()
    timer.onMessageDispatch("<<<<< Finished to unknown", before = false, nowNanos = 40)

    assertThat(timer.activitySince(mark)).isNull()
  }

  @Test
  fun `many shorter and shorter messages keep the longest since a recent mark`() {
    repeat(1_000) { index ->
      val start = index * 10_000L
      message("message $index", start = start, end = start + 5_000 - index)
    }
    val mark = timer.mark()
    message("after", start = 20_000_000, end = 20_000_001)

    assertThat(timer.activitySince(mark)!!.longestMessage.description).isEqualTo("after")
  }

  private fun message(
    description: String,
    start: Long,
    end: Long
  ) {
    timer.onMessageDispatch(">>>>> Dispatching to $description", before = true, nowNanos = start)
    timer.onMessageDispatch("<<<<< Finished to $description", before = false, nowNanos = end)
  }
}
