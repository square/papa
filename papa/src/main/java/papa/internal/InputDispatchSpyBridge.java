package papa.internal;

import kotlin.jvm.functions.Function0;
import papa.InputDispatchSpy;

/**
 * Calls {@link InputDispatchSpy}, which is internal to the papa-main-trace module: Kotlin code in
 * this module can't see it, Java code can. This keeps the hook out of the public API of both
 * modules.
 */
final class InputDispatchSpyBridge {

  private InputDispatchSpyBridge() {
  }

  static <T> T onInputDispatch(Function0<String> describeInput, Function0<? extends T> dispatch) {
    return InputDispatchSpy.onInputDispatch(describeInput, dispatch);
  }
}
