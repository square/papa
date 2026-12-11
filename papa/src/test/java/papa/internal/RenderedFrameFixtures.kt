package papa.internal

/**
 * A [RenderedFrame] with the stages the tests don't care about set to 0. The frame completes
 * when RenderThread is done, as up to API 30.
 */
internal fun renderedFrame(
  intendedVsyncNanos: Long,
  drawStartNanos: Long,
  renderThreadDoneNanos: Long,
  vsyncNanos: Long = intendedVsyncNanos,
  frameCompletedNanos: Long = renderThreadDoneNanos,
  predictedPresentNanos: Long = renderThreadDoneNanos + 20,
  reportsDroppedBefore: Boolean = false,
  droppedReportsBefore: Int = if (reportsDroppedBefore) 1 else 0,
  deadlineNanos: Long = 16,
  refreshPeriodNanos: Long = 16,
  isFirstDraw: Boolean = false,
  windowTitle: CharSequence? = null,
  reportedNanos: Long = frameCompletedNanos
) = RenderedFrame(
  windowTitle = windowTitle,
  isFirstDraw = isFirstDraw,
  intendedVsyncNanos = intendedVsyncNanos,
  vsyncNanos = vsyncNanos,
  startDelayNanos = 0,
  inputHandlingNanos = 0,
  animationNanos = 0,
  layoutMeasureNanos = drawStartNanos - intendedVsyncNanos,
  drawStartNanos = drawStartNanos,
  drawNanos = 0,
  syncNanos = 0,
  commandIssueNanos = 0,
  swapBuffersNanos = 0,
  renderThreadDoneNanos = renderThreadDoneNanos,
  gpuNanos = null,
  frameCompletedNanos = frameCompletedNanos,
  deadlineNanos = deadlineNanos,
  refreshPeriodNanos = refreshPeriodNanos,
  predictedPresentNanos = predictedPresentNanos,
  droppedReportsBefore = droppedReportsBefore,
  reportedNanos = reportedNanos
)
