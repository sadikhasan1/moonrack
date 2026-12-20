package android.app

import android.content.Context
import android.content.DialogInterface
import android.content.Intent
import android.view.View
import android.widget.EditText

// an intent:// link (open the Android app) only works from the page itself, not a new tab
private fun jsOpen(url: String) { js("url.startsWith('intent:') ? (location.href = url) : window.open(url, '_blank', 'noopener')") }
private fun jsLock(kind: String) { js("{ try { screen.orientation.lock(kind).catch(() => {}); } catch (e) {} }") }

open class Activity : Context() {
    var requestedOrientation: Int = 0
        set(v) {
            field = v
            jsLock(if (v == 8) "landscape-secondary" else if (v == 6) "landscape" else "landscape-primary")
        }
    fun startActivity(i: Intent) = jsOpen(i.data.url)
    fun finish() {}
}

private fun jsDialog(title: String, message: String, input: String, hasInput: Boolean, maxLen: Int, pos: String, neg: String, done: (Int, String) -> Unit) {
    js("window.moonDialog(title, message, hasInput ? input : null, maxLen, pos, neg, done)")
}

/** A question over the game, drawn by the page (see index.html), with up to two buttons and a text field. */
class AlertDialog private constructor() : DialogInterface {
    override fun dismiss() {}

    class Builder(ctx: Context) {
        private var title = ""
        private var message = ""
        private var view: View? = null
        private var edit: EditText? = null
        private var pos = ""
        private var neg = ""
        private var onPos: ((DialogInterface, Int) -> Unit)? = null
        private var onNeg: ((DialogInterface, Int) -> Unit)? = null

        fun setTitle(t: CharSequence) = also { title = t.toString() }
        fun setMessage(m: CharSequence) = also { message = m.toString() }
        fun setView(v: EditText) = also { edit = v }
        fun setPositiveButton(t: CharSequence, l: ((DialogInterface, Int) -> Unit)?) = also { pos = t.toString(); onPos = l }
        fun setNegativeButton(t: CharSequence, l: ((DialogInterface, Int) -> Unit)?) = also { neg = t.toString(); onNeg = l }
        fun setCancelable(b: Boolean) = this

        fun show(): AlertDialog {
            val d = AlertDialog()
            val e = edit
            jsDialog(title, message, e?.text?.toString() ?: "", e != null, e?.maxLen ?: 0, pos, neg) { which, text ->
                e?.setText(text)
                if (which == 1) onPos?.invoke(d, -1) else if (which == 2) onNeg?.invoke(d, -2)
                View.anyInvalidate()
            }
            return d
        }
        fun create(): AlertDialog = show()
    }
}
