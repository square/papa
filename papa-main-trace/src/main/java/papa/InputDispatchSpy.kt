package papa

/**
 * Lets the `papa` module report input event dispatching to [MainThreadMessageSpy], without adding
 * to the public API of either module.
 *
 * This is internal so it's hidden from Kotlin code in other modules and from the API dump. It
 * compiles to a public JVM class though, so `papa` calls it from Java:
 * `papa.internal.InputDispatchSpyBridge`. Not meant for any other caller.
 */
internal object InputDispatchSpy {

  /** See [MainThreadMessageSpy.onInputDispatch]. */
  @JvmStatic
  fun <T> onInputDispatch(
    describeInput: () -> String,
    dispatch: () -> T
  ): T = MainThreadMessageSpy.onInputDispatch(describeInput, dispatch)
}
