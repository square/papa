package papa.internal

import android.os.Build
import android.view.InputEvent
import android.view.MotionEvent
import java.lang.reflect.Method
import kotlin.time.Duration
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.nanoseconds

/**
 * When this input event happened, in the [System.nanoTime] time base (the same clock as
 * [android.os.SystemClock.uptimeMillis]), with nanosecond precision when the platform exposes it.
 *
 * [InputEvent.getEventTime] truncates the event time to milliseconds. Motion events have it in
 * nanoseconds: public from API 34, and through the hidden `MotionEvent.getEventTimeNano()` before
 * that. Key events only expose milliseconds: `KeyEvent.getEventTimeNanos()` is hidden and blocked
 * for apps, and before API 34 key events only stored milliseconds anyway.
 */
internal val InputEvent.eventUptime: Duration
  get() = when {
    this !is MotionEvent -> eventTime.milliseconds
    Build.VERSION.SDK_INT >= 34 -> eventTimeNanos.nanoseconds
    else -> eventTimeNanosBeforeApi34() ?: eventTime.milliseconds
  }

/**
 * `MotionEvent.getEventTimeNano()`, hidden but on the SDK interface greylist up to API 33. Looked
 * up once: the hidden API check (and its log) happens on lookup, not on invoke.
 */
private val getEventTimeNano: Method? by lazy(LazyThreadSafetyMode.NONE) {
  try {
    MotionEvent::class.java.getMethod("getEventTimeNano")
  } catch (ignored: Throwable) {
    null
  }
}

/** Null if the hidden method isn't there or can't be called. */
internal fun MotionEvent.eventTimeNanosBeforeApi34(): Duration? {
  val method = getEventTimeNano ?: return null
  return try {
    (method.invoke(this) as Long).nanoseconds
  } catch (ignored: Throwable) {
    null
  }
}
