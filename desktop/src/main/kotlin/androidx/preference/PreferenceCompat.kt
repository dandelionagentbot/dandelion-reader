package androidx.preference

import android.content.Context
import android.widget.EditText

open class Preference(private val context: Context) {
    private var key: String? = null
    private var title: CharSequence? = null
    private var summary: CharSequence? = null
    private var defaultValue: Any? = null
    private var enabled: Boolean = true
    private var visible: Boolean = true
    private var onChangeListener: OnPreferenceChangeListener? = null
    private var onClickListener: OnPreferenceClickListener? = null

    fun interface OnPreferenceChangeListener {
        fun onPreferenceChange(preference: Preference, newValue: Any?): Boolean
    }

    fun interface OnPreferenceClickListener {
        fun onPreferenceClick(preference: Preference): Boolean
    }

    fun getContext(): Context = context
    fun getKey(): String? = key
    fun setKey(key: String?) { this.key = key }
    fun getTitle(): CharSequence? = title
    fun setTitle(title: CharSequence?) { this.title = title }
    fun getSummary(): CharSequence? = summary
    fun setSummary(summary: CharSequence?) { this.summary = summary }
    fun getDefaultValue(): Any? = defaultValue
    fun setDefaultValue(defaultValue: Any?) { this.defaultValue = defaultValue }
    fun isEnabled(): Boolean = enabled
    fun setEnabled(enabled: Boolean) { this.enabled = enabled }
    fun isVisible(): Boolean = visible
    fun setVisible(visible: Boolean) { this.visible = visible }
    fun setOnPreferenceChangeListener(listener: OnPreferenceChangeListener?) { this.onChangeListener = listener }
    fun getOnPreferenceChangeListener(): OnPreferenceChangeListener? = onChangeListener
    fun setOnPreferenceClickListener(listener: OnPreferenceClickListener?) { this.onClickListener = listener }
}

open class PreferenceGroup(context: Context) : Preference(context) {
    val preferences = ArrayList<Preference>()

    fun addPreference(preference: Preference): Boolean {
        preferences.add(preference)
        return true
    }

    fun removePreference(preference: Preference): Boolean = preferences.remove(preference)
    fun getPreferenceCount(): Int = preferences.size
    fun getPreference(index: Int): Preference = preferences[index]
}

class PreferenceScreen(context: Context) : PreferenceGroup(context)

open class DialogPreference(context: Context) : Preference(context) {
    private var dialogTitle: CharSequence? = null
    private var dialogMessage: CharSequence? = null
    fun getDialogTitle(): CharSequence? = dialogTitle
    fun setDialogTitle(dialogTitle: CharSequence?) { this.dialogTitle = dialogTitle }
    fun getDialogMessage(): CharSequence? = dialogMessage
    fun setDialogMessage(dialogMessage: CharSequence?) { this.dialogMessage = dialogMessage }
}

open class ListPreference(context: Context) : DialogPreference(context) {
    private var entries: Array<CharSequence> = emptyArray()
    private var entryValues: Array<CharSequence> = emptyArray()
    private var value: String? = null

    fun getEntries(): Array<CharSequence> = entries
    fun setEntries(entries: Array<CharSequence>) { this.entries = entries }
    fun getEntryValues(): Array<CharSequence> = entryValues
    fun setEntryValues(entryValues: Array<CharSequence>) { this.entryValues = entryValues }
    fun getValue(): String? = value
    fun setValue(value: String?) { this.value = value }
    fun getEntry(): CharSequence? {
        val idx = entryValues.indexOfFirst { it.toString() == value }
        return if (idx in entries.indices) entries[idx] else null
    }
}

open class MultiSelectListPreference(context: Context) : DialogPreference(context) {
    private var entries: Array<CharSequence> = emptyArray()
    private var entryValues: Array<CharSequence> = emptyArray()
    private var values: Set<String> = emptySet()

    fun getEntries(): Array<CharSequence> = entries
    fun setEntries(entries: Array<CharSequence>) { this.entries = entries }
    fun getEntryValues(): Array<CharSequence> = entryValues
    fun setEntryValues(entryValues: Array<CharSequence>) { this.entryValues = entryValues }
    fun getValues(): Set<String> = values
    fun setValues(values: Set<String>) { this.values = values }
}

open class EditTextPreference(context: Context) : DialogPreference(context) {
    private var text: String? = null
    private var onBindEditTextListener: OnBindEditTextListener? = null

    fun interface OnBindEditTextListener {
        fun onBindEditText(editText: EditText)
    }

    fun getText(): String? = text
    fun setText(text: String?) { this.text = text }
    fun setOnBindEditTextListener(listener: OnBindEditTextListener?) { this.onBindEditTextListener = listener }
}

open class TwoStatePreference(context: Context) : Preference(context) {
    private var checked: Boolean = false
    fun isChecked(): Boolean = checked
    fun setChecked(checked: Boolean) { this.checked = checked }
}

open class SwitchPreferenceCompat(context: Context) : TwoStatePreference(context)
open class CheckBoxPreference(context: Context) : TwoStatePreference(context)
