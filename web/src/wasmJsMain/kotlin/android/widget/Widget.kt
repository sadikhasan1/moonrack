package android.widget

import android.content.Context
import android.text.Editable
import android.text.InputFilter

/** The text field of a dialog: the page shows it, and its text is set when the dialog closes. */
class EditText(ctx: Context) {
    var text: Editable = Editable("")
        private set
    var filters: Array<InputFilter> = emptyArray()
    internal val maxLen get() = filters.filterIsInstance<InputFilter.LengthFilter>().firstOrNull()?.max ?: 0
    fun setText(s: CharSequence) { text = Editable(s.toString()) }
    fun setSingleLine() {}
    fun setSelection(i: Int) {}
}
