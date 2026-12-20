package android.content.res

import android.graphics.drawable.Drawable
import android.graphics.drawable.VectorDrawable

/** The app's pictures, for the browser: see dev.rackrun.pool.R. */
class Resources {
    fun getDrawable(id: Int, theme: Any?): Drawable = VectorDrawable(dev.rackrun.pool.R.art.getValue(id))
    fun picture(id: Int): String = dev.rackrun.pool.R.pictures.getValue(id)
}
