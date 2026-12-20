package android.net

class Uri private constructor(val url: String) {
    override fun toString() = url
    companion object {
        fun parse(s: String) = Uri(s)
    }
}
