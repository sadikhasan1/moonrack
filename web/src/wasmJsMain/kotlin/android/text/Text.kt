package android.text

interface InputFilter {
    class LengthFilter(val max: Int) : InputFilter
}

class Editable(private val s: String) : CharSequence by s {
    override fun toString() = s
}
