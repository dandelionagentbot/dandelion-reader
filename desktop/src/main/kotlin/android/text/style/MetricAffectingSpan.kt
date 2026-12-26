package android.text.style

import android.text.TextPaint

abstract class MetricAffectingSpan {
    abstract fun updateMeasureState(textPaint: TextPaint)
    open fun updateDrawState(tp: TextPaint) {
        updateMeasureState(tp)
    }
}
