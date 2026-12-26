package android.widget

import android.content.Context
import android.text.TextWatcher
import android.view.View

open class TextView @JvmOverloads constructor(context: Context? = null) : View(context) {
    private var text: CharSequence = ""
    private var error: CharSequence? = null

    open fun getText(): CharSequence = text
    open fun setText(text: CharSequence?) { this.text = text ?: "" }
    open fun getError(): CharSequence? = error
    open fun setError(error: CharSequence?) { this.error = error }
    open fun addTextChangedListener(watcher: TextWatcher?) {}
    open fun removeTextChangedListener(watcher: TextWatcher?) {}
}

open class Button @JvmOverloads constructor(context: Context? = null) : TextView(context)

open class EditText @JvmOverloads constructor(context: Context? = null) : TextView(context)

class Toast private constructor() {
    fun show() {}

    companion object {
        const val LENGTH_SHORT = 0
        const val LENGTH_LONG = 1

        @JvmStatic
        fun makeText(context: Context?, text: CharSequence?, duration: Int): Toast = Toast()
    }
}
