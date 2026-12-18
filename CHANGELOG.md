Change Log
==========

## Unreleased

* `MainThreadMessageSpy` now also covers the dispatching of touch and key events. Android dispatches these outside of any main thread message, so the spy didn't see them, even though app code that handles input runs there, e.g. touch listeners, Compose pointer input handlers and Compose `clickable` callbacks. Now, when PAPA's input event tracking is on (the `papa_track_input_events` resource, the default) and the spy is on (the default, except on API 28), the dispatching of each touch or key event to an Activity or Dialog window counts as a main thread message, unless it already runs within one, e.g. a MOVE event consumed by a Choreographer frame:
  * `MainThreadMessageSpy.currentMessageAsString` describes the event, e.g. `Dispatching MotionEvent ACTION_DOWN` or `Dispatching KeyEvent ACTION_DOWN KEYCODE_ENTER`, and `isInMainThreadMessage` is true.
  * Tracers get `onMessageDispatch()` with `before = true` before the dispatch and `before = false` after.
  * `Handlers.onCurrentMainThreadMessageFinished()` runs its block at the end of the dispatch, instead of posting it at the front of the main thread queue. `mainThreadMessageScopedLazy` values are cleared then too.
  * `MainThreadActivity.WithLooperSpy` counts the dispatching in `busyDuration` and `messageCount`, and it can be the `longestMessage`. PAPA's main thread trigger tracking (`papa_track_main_thread_triggers`) pushes a `main-message` trigger for it, and main thread message tracing adds a trace section for it.
  * Set the new `papa_spy_input_dispatch` resource to false to turn this off.
  * Some main thread work still runs outside of any message and isn't covered: idle handlers, input events in windows that aren't an Activity or Dialog window (e.g. PopupWindow, or Compose Popup, which DropdownMenu and tooltips use), key events that the window doesn't handle and that Android then uses for focus navigation, and sensor events and other file descriptor callbacks.

## Version 0.42
_2026-12-11_

* Add `WindowFrame.reportedUptime`: when PAPA received the frame's FrameMetrics report. The time from `frameCompletedUptime` to `reportedUptime` is how long Android took to deliver the report: a few milliseconds up to API 30, usually a few frames from API 31, where RenderThread sends the report once SurfaceFlinger took the frame's buffer. `FrameRendered` arrives after the reports of all the windows that drew the result's frame.

## Version 0.41
_2026-12-11_

* Fix `FrameRendered` waiting 5 seconds for a FrameMetrics report that won't come, then reporting `FrameMetricsMissing` or `Drawn` with `missingWindowCount` ≥ 1. PAPA waits for the report of every window that drew the result's frame, and some never come:
  * A window removed right after it drew, e.g. a dialog dismissed in the next main thread message. From API 31, a window's report is sent once SurfaceFlinger takes the frame's buffer, and removing the window first cancels it. PAPA now stops waiting for a window when it's removed. A report sent before the removal still counts.
  * A window hidden right after it drew, e.g. by `Dialog.hide()`, from API 31. While an interaction waits for its result, PAPA now watches when RenderThread commits each window's frame (`ViewTreeObserver.registerFrameCommitCallback()`), and stops waiting for a report 500 ms after the commit.
  * Up to API 29, a window that traverses without any view invalidated, e.g. after `requestLayout()` on a view whose layout doesn't change, runs its OnDrawListeners but doesn't render a frame. PAPA now ignores these draws.

## Version 0.40
_2026-12-10_

* Fix `Choreographers.isInChoreographerFrame()` returning false in a frame that Espresso runs, e.g. from `Espresso.onIdle()`. Espresso runs main thread messages, including Choreographer frames, from within one of its own messages, so the current main thread message is Espresso's: PAPA now falls back to checking the stacktrace then. Before, an interaction that finished in such a frame waited for the next frame, and `FrameRendered` could report a later frame, or wait 5 seconds and report `Drawn` with `missingWindowCount` ≥ 1 when a window traversed in that next frame without drawing anything. Production apps weren't affected.
* Fix `FrameRendered` reporting `NotDrawn`, or `Drawn` without the frame of the window drawing the result, for interactions that finish while that window draws, e.g. from `View.onDraw()` or a Compose draw modifier. PAPA records when a window draws at the start of its draw, so that draw came before the finish and didn't count. Now an interaction that finishes in a frame in which windows already drew reports that frame, with all the windows that drew in it.

## Version 0.39
_2026-12-04_

* The trigger uptime of tap interactions (`InteractionTrigger.triggerUptime`) now has the touch event's nanosecond precision instead of being truncated to the millisecond: from `MotionEvent.getEventTimeNanos()` on API 34+, and from the hidden `MotionEvent.getEventTimeNano()` before that. Key events stay at millisecond precision: Android doesn't expose more to apps.
* New `InputEventTrigger.downUptime`: when the gesture or key press the input event is part of started (its ACTION_DOWN). For a tap, that's when the finger touched the screen, usually when the tapped view showed its pressed state.
* **Breaking:** `FrameTimes.Drawn.windowCount` is replaced by `FrameTimes.Drawn.windowFrames`: the frame of each window that drew in the frame that showed the interaction's result, as a new `WindowFrame`. It has that window's FrameMetrics stages (start delay, input handling, animation, layout and measure, draw, sync, command issue, swap buffers, and the GPU from API 31), whether it was the window's first draw, and its own RenderThread done, frame completed and predicted present times.
* New `WindowFrame.missedVsyncCount`: how many vsyncs late the frame completed compared with its deadline (FrameMetrics.DEADLINE from API 31, one refresh period before), using the refresh period of the display at that frame.
* **Breaking:** remove `FrameTimes.Drawn.refreshPeriod`. Use `WindowFrame.missedVsyncCount` instead, which takes into account refresh rate changes.
* `FrameTimes.Drawn.isPresentPredictionChainBroken` now comes from the window that `predictedPresentUptime` comes from. Before, it was true when the chain of any window was broken.
* Fix the documentation of `FrameTimes.Drawn.intendedVsyncUptime`: it's the earliest intended vsync across windows, not the latest.
* `FrameRendered.frameCount` now counts from when PAPA dispatched the input event that triggered the interaction, for interactions triggered by PAPA's input tracking (an `InputEventTrigger` payload), instead of from the interaction start. That includes frames drawn between the input event and the start, e.g. when the interaction starts in a click listener that Android posts after the tap.
* New `FrameRendered.intermediateFrames`: the frames windows drew while the interaction was in flight, from where `frameCount` starts to the frame that showed the result. `IntermediateFrames` has how many were reported or dropped, how many missed their deadline and the total vsyncs they missed (first draws excluded, as the platform does), and the longest one as a `WindowFrame`. It's computed on the frame metrics thread from the FrameMetrics PAPA already receives. **Breaking** for code that creates `FrameRendered`, e.g. in tests: its constructor takes the new parameter.
* When no window drew, `FrameRendered` is now delivered after a hop to the frame metrics thread instead of right away.
* New `FrameRendered.mainThread`: what the main thread did from where `frameCount` starts to when it was done with the frame that showed the result. `MainThreadActivity.CpuOnly` has the main thread CPU time. When `MainThreadMessageSpy` is on (the default, except on API 28), `MainThreadActivity.WithLooperSpy` also has the time spent running main thread messages, how many ran, and the longest one. **Breaking** for code that creates `FrameRendered`: its constructor takes the new parameter.

## Version 0.38
_2026-12-02_

* **Breaking:** `FrameTimes.NotDrawn` is now a class with `mainThreadDoneUptime`: when the main thread was done with the frame after the interaction finished, in which no window drew.
* When an interaction finishes and a window added since it started hasn't drawn yet, e.g. a dialog shown by the interaction, `FrameRendered` now waits for that window's first frame instead of reporting the frame before it. That's up to 2 frames: a window added during a traversal has its first traversal in the next frame, and up to API 28 a new window skips drawing in its first traversal. Before, this reported `NotDrawn`, or `Drawn` with another window's earlier frame.
* The deprecated `InteractionResultListener` no longer reports `NotDrawn` as `InteractionResult.Canceled`: it reports `InteractionResult.Finished` with `endFrameRenderedUptime` set to `FrameTimes.NotDrawn.mainThreadDoneUptime`, as before 0.37.

## Version 0.37
_2026-12-01_

* Raise the min SDK of `papa` and `papa-dev` to 26. `papa-safetrace` and `papa-main-trace` stay at 21.
* **Breaking:** `InteractionUpdated.FrameRendered.frameRenderedUptime` is replaced by `FrameRendered.frameTimes`, read from the FrameMetrics of the windows that drew the frame that shows the interaction's result:
  * `FrameTimes.Drawn` has the intended vsync, when RenderThread was done with the frame (it had issued the GPU commands and swapped buffers), frame completed, and a prediction of when the display presented the frame. `frameRenderedUptime` used to be when the main thread was done with that frame, before RenderThread drew it: that's now `FrameTimes.Drawn.mainThreadDoneUptime`, to compare with older measurements. `FrameTimes.Drawn.renderThreadDoneUptime` comes later, so latencies measured from it are longer.
  * `FrameTimes.Drawn.missingWindowCount` counts the windows that drew but whose FrameMetrics report was dropped. When it isn't 0, the times only cover the windows that were reported.
  * `FrameTimes.FrameMetricsMissing`: windows drew, but none of their FrameMetrics reports arrived. Only `mainThreadDoneUptime` is known.
  * `FrameTimes.NotDrawn`: no window drew after the interaction finished, so there's no time to report. Worth reporting as an error.
* `FrameRendered` is delivered later than before, once the FrameMetrics of that frame arrive (still on the main thread).
* New `FrameRendered.frameCount`: how many frames drew between the interaction start and the frame that showed its result. 1 means the interaction rendered in a single frame. This doesn't schedule any frame.
* The deprecated `InteractionResultListener` reports `InteractionResult.Finished` with `endFrameRenderedUptime` set to `FrameTimes.Drawn.renderThreadDoneUptime`, or to `FrameTimes.FrameMetricsMissing.mainThreadDoneUptime` when the FrameMetrics are missing, and `InteractionResult.Canceled` when the frame wasn't drawn.
* PAPA now adds a FrameMetrics listener (on a dedicated `papa-frame-metrics` thread) and an `OnDrawListener` to every window. Neither schedules frames.
* **Breaking:** remove `InteractionResultData.runningFrameCount` from the deprecated `InteractionResultListener` API. It has always been 0 since 0.30.

## Version 0.36
_2026-10-23_

* Fix an unbounded memory growth when a window receives input events without drawing, e.g. a key held down on a static screen: input events waiting for the same frame now share one pre draw listener, and the window no longer holds on to them until it draws.

## Version 0.35
_2026-04-02_

* Fix a memory leak when a frame-rendered callback throws.
* Preserve duplicate triggers on the main-thread stack while preferring the most recently pushed trigger when duplicate triggers have identical uptime.

## Version 0.34

* Change `MainThreadTriggerStack.triggeredBy` to replace any triggers in the stack with the same `name` and `triggerUptime`. Add tests to verify this.
* Rename `isTraceable` to `isShellProfileable`
* `isCurrentlyTracing` no longer checks `isShellProfileable`

## Version 0.30
_2025-03_06_

* `InteractionResultListener` is now constructed with a `InteractionUpdateListener` instead of `InteractionResultListener`. You can migrate progressively by leveraging `InteractionResultListener.asInteractionUpdateListener()` which allows you to keep the code mostly unchanged. The main difference is that `InteractionResultListener` would only call back for completed interactions (cancel or rendered), whereas `InteractionUpdateListener` calls back for any interaction update (start, record event, cancel, finish, rendered). The cancelation case is also now clearly broken up into 3 cases: CanceledOnEvent, CanceledOnTimeout and CanceledOnRuleRemoved.
* Removed the `Main Message Interaction` async trace sections which were way too noisy and not useful as you couldn't know which one to query for in a perfetto trace.
* Stopped recording the number of frames that rendered during an interaction, as that could trigger an increase in number of scheduled frames.
* Added new instant trace sections when starting and finishing interactions, all starting with a `PAPA-` prefix.
* Adding `SafeTrace.logSection(label)` which beings and ends a trace section immediately. Useful for reporting information in the trace.

[Full diff](https://github.com/square/papa/compare/v0.29...v0.30)

## Version 0.29
_2024-12_09_

* [#72](https://github.com/square/papa/pull/72) Improve the performance of traceable checks. Also upgrade to Kotlin 1.9.

## Version 0.28
_2024-11_20_

* Fix onCurrentMainThreadMessageFinished() running after multiple messages when Espresso is taking over the looper queue

## Version 0.27
_2024-10_25_

* Fix crashes: [#71](https://github.com/square/papa/issues/71) and [#69](https://github.com/square/papa/issues/69)


## Version 0.26
_2024-09_11_

* Improve tracking on choreographer frame ends [#68](https://github.com/square/papa/pull/68). New interesting APIs: `MainThreadMessageSpy.currentMessageAsString`, `Handlers.onCurrentMainThreadMessageFinished()`, `prop by mainThreadMessageScopedLazy {}`, `Choreographers.postOnFrameRendered()`, `Choreographers.postOnWindowFrameRendered()` and `Choreographers.isInChoreographerFrame`.

## Version 0.22
_2024-08_28_

* Introduced `MainThreadMessageSpy` (artifact: `papa-main-trace`) which provides an API to be notified of main thread message dispatching.
* Introduced `InteractionTrigger` (2 sub types: `SimpleInteractionTrigger` and `InteractionTriggerWithPayload` to represent the concept of a trigger (such as a tap or a key input) in a more generic way that allows for new trigger types, which then allows for better tracking of what started and interaction, and when. Introduced new trigger: `main-message` to find track the proper start time of an interaction not started with a tap (disble this by setting `papa_track_main_th# read_triggers` to false). New API: `MainThreadTriggerStack` helps us manage current triggers.
* API breaking changes: renamed `interactionInput` to `interactionTrigger` on `InteractionResultData` and `TrackedInteraction`. Removed it entirely from `OnEventScope`. Removed `InteractionStartInput` which was replaced by the more generic `InteractionTrigger`.

## Version 0.18
_2024-08_21_

* Add support for custom startInteraction start input events [#66](https://github.com/square/papa/pull/66).

## Version 0.15
_2023-11-30_

* bugfix: Allow thread disk reads temporarily at onAppCrashing() function

## Version 0.14
_2023-08-04_

* bugfix: remove the 1 second post delay to compute the lastAliveCurrentMillis value, which can cause excessive reads/writes to disk.

## Version 0.13
_2023-03-24_

* bugfix: prevent negative values from being recorded for interaction durations. if eventTime is after delivery uptime, use deliveryUptimeMillis for DeliveredInput's uptime.

## Version 0.12
_2023-03-14_

* Add `EventFrameLabeler` to leverage with `SafeTrace` and `WindowOverlay` to make it easy to match frames in Perfetto & on screen.
* Add `WindowOverlay` in `papa-dev` to facilitate drawing on top of the app windows.
* Add support for customization of the main thread section names (`SafeTraceSetup.mainThreadSectionNameMapper`)
* Make PerfAppComponentFactory public
* Rename papa-dev-receivers to papa-dev
* Add `OnEventScope.recordSingleFrameInteraction()`, `OnEventScope.cancel()` and `OnEventScope.cancelRunningInteractions()`
* Add `InteractionRuleClient.trackedInteractions`
* Rename `RunningInteraction.events` to `RunningInteraction.sentEvents`

## Version 0.10
_2022-10-12_

* bugfix: never cleared finishing interactions
* Add support for registering against event interfaces

## Version 0.8
_2022-10-06_

* Even more rewrite of the interaction latency APIs! Interactions are now just a list of events (no more start & end, no more interaction type)

## Version 0.7
_2022-10-03_

* More rewrite of the interaction latency APIs. Adds reporting of start & end events, centralizes the handling of the ending of the interactions.
* Removing a rule cancels any interaction in flight.

## Version 0.6

_2022-09-28_

* Rewrite of the APIs to track interaction latency to facilitate integration in a large codebase ([#38](https://github.com/square/papa/pull/38)). This also starts introducing the Kotlin `Duration` class in the APIs (instead of longs) and started replacing millis measurements with nanos measurements (the accumulated of rounding error led to results that were a few millis off). This also adds tracking of frame count per interaction ([#29](https://github.com/square/papa/issues/29)).
* Use MessageCompat.setAsynchronous to support API 16+ ([#33](https://github.com/square/papa/pull/33))
* `onCurrentFrameRendered()` joins multiple calls into a single post ([#35](https://github.com/square/papa/issues/35))

## Version 0.5

_2022-05-26_

* Library name changed from `square/tart` to `square/papa`
* APIs entirely rewritten, most things are now done via PapaEventListener.install
* Removed legacy package.
* APIs still aren't stable but they're getting closer.

Version 0.4.1
-----------

_2021-10-28_

* Adding atrace traces for touch tracking, leveraging Jetpack tracing.

Version 0.3
-----------

_2021-9-30_

* Legacy FrozenFrameOnTouchDetector only reports cases where the input has a delay on delivery, rather than looking at total duration from input to frame. This is so that we don't do extra work on every touch down, i.e. previous released would traverse the view hierarchy looking for a pressed view on every touch down when really we just want it for frozen cases.
* New APIs: `isChoreographerDoingFrame()` and ` Window.onCurrentFrameDisplayed()`.

Version 0.2
-----------

_2021-9-28_


* Launch detection relies on a predraw listener instead of a draw listener for 1st frame (draw may be skipped if nothing to redraw)
* Update `CpuDuration` so that the time Unit is now part of its state instead of being millis. Now relying on nanos where possible. `duration.uptimeMillis` => `duration.uptime(MILLISECONDS)`.
* Added new pre launch state: NO_PROCESS_FIRST_LAUNCH_AFTER_CLEAR_DATA
* Fixed import errors that led to legacy APIs landing in the internal package instead of legacy.
* Instrumented CI and fixed flakes
* Improved last touch up recording and added last back recording (currently still a legacy API)
* FrozenFrameOnTouchDetector stopped reporting one frame late.

Version 0.1
-----------

_2021-9-23_

Initial release.

* Let's do this!
