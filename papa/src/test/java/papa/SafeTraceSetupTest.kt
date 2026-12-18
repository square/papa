package papa

import com.google.common.truth.Truth.assertThat
import org.junit.Test

class SafeTraceSetupTest {

  @Test
  fun `cleans up Looper message with callback`() {
    val log = ">>>>> Dispatching to Handler (android.os.Handler) {1a2b3c} com.example.Task@4d5e: 0"

    assertThat(SafeTraceSetup.cleanUpMainThreadSectionName(log))
      .isEqualTo("com.example.Task@4d5e Handler (android.os.Handler) {1a2b3c} 0")
  }

  @Test
  fun `cleans up Looper message without callback`() {
    val log = ">>>>> Dispatching to Handler (android.app.ActivityThread\$H) {1a2b3c} null: 159"

    assertThat(SafeTraceSetup.cleanUpMainThreadSectionName(log))
      .isEqualTo("Handler (android.app.ActivityThread\$H) {1a2b3c} 159")
  }

  @Test
  fun `returns strings that don't match the Looper pattern as is`() {
    val log = "Dispatching MotionEvent ACTION_DOWN"

    assertThat(SafeTraceSetup.cleanUpMainThreadSectionName(log)).isEqualTo(log)
  }
}
