package android.view

import android.content.Context

interface ViewParent

open class View @JvmOverloads constructor(private val context: Context? = null) {
    private var parent: ViewParent? = null
    private var layoutParams: ViewGroup.LayoutParams? = null
    private var enabled: Boolean = true

    open fun getContext(): Context? = context
    open fun getParent(): ViewParent? = parent
    open fun getRootView(): View = this
    open fun setLayoutParams(params: ViewGroup.LayoutParams?) { layoutParams = params }
    open fun getLayoutParams(): ViewGroup.LayoutParams? = layoutParams
    open fun measure(widthMeasureSpec: Int, heightMeasureSpec: Int) {}
    open fun layout(l: Int, t: Int, r: Int, b: Int) {}
    open fun setEnabled(enabled: Boolean) { this.enabled = enabled }
    open fun isEnabled(): Boolean = enabled
    open fun <T : View> findViewById(id: Int): T? = null
}

open class ViewGroup @JvmOverloads constructor(context: Context? = null) : View(context), ViewParent {
    open class LayoutParams @JvmOverloads constructor(
        @JvmField var width: Int = MATCH_PARENT,
        @JvmField var height: Int = MATCH_PARENT,
    ) {
        companion object {
            const val MATCH_PARENT = -1
            const val WRAP_CONTENT = -2
        }
    }
}
