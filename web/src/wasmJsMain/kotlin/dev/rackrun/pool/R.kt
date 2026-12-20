package dev.rackrun.pool

import android.graphics.drawable.VectorPath
import android.graphics.drawable.VectorArt

// The app's resources the shared screens name, for the browser. The icons are the app's vector
// drawables (res/drawable), whose path data the browser draws as it is.
object R {
    object drawable {
        const val maker = 1
        const val ic_github = 2
        const val ic_linkedin = 3
    }

    internal val art: Map<Int, VectorArt> = mapOf(
        drawable.ic_github to VectorArt(16f, 16f, listOf(
            VectorPath("M8,0C3.58,0 0,3.58 0,8c0,3.54 2.29,6.53 5.47,7.59 0.4,0.07 0.55,-0.17 0.55,-0.38 0,-0.19 -0.01,-0.82 -0.01,-1.49 -2.01,0.37 -2.53,-0.49 -2.69,-0.94 -0.09,-0.23 -0.48,-0.94 -0.82,-1.13 -0.28,-0.15 -0.68,-0.52 -0.01,-0.53 0.63,-0.01 1.08,0.58 1.23,0.82 0.72,1.21 1.87,0.87 2.33,0.66 0.07,-0.52 0.28,-0.87 0.51,-1.07 -1.78,-0.2 -3.64,-0.89 -3.64,-3.95 0,-0.87 0.31,-1.59 0.82,-2.15 -0.08,-0.2 -0.36,-1.02 0.08,-2.12 0,0 0.67,-0.21 2.2,0.82 0.64,-0.18 1.32,-0.27 2,-0.27 0.68,0 1.36,0.09 2,0.27 1.53,-1.04 2.2,-0.82 2.2,-0.82 0.44,1.1 0.16,1.92 0.08,2.12 0.51,0.56 0.82,1.27 0.82,2.15 0,3.07 -1.87,3.75 -3.65,3.95 0.29,0.25 0.54,0.73 0.54,1.48 0,1.07 -0.01,1.93 -0.01,2.2 0,0.21 0.15,0.46 0.55,0.38A8.013,8.013 0,0 0,16 8c0,-4.42 -3.58,-8 -8,-8z", 0xFFFFFFFF.toInt()),
        )),
        drawable.ic_linkedin to VectorArt(24f, 24f, listOf(
            VectorPath("M2,2h20v20h-20z", 0xFFFFFFFF.toInt()),
            VectorPath("M20.447,20.452h-3.554v-5.569c0,-1.328 -0.027,-3.037 -1.852,-3.037 -1.853,0 -2.136,1.445 -2.136,2.939v5.667H9.351V9h3.414v1.561h0.046c0.477,-0.9 1.637,-1.85 3.37,-1.85 3.601,0 4.267,2.37 4.267,5.455v6.286zM5.337,7.433c-1.144,0 -2.063,-0.926 -2.063,-2.065 0,-1.138 0.92,-2.063 2.063,-2.063 1.14,0 2.064,0.925 2.064,2.063 0,1.139 -0.925,2.065 -2.064,2.065zM7.119,20.452H3.555V9h3.564v11.452zM22.225,0H1.771C0.792,0 0,0.774 0,1.729v20.542C0,23.227 0.792,24 1.771,24h20.451C23.2,24 24,23.227 24,22.271V1.729C24,0.774 23.2,0 22.222,0h0.003z", 0xFF0A66C2.toInt()),
        )),
    )

    /** Pictures, as files of the web page. */
    internal val pictures: Map<Int, String> = mapOf(drawable.maker to "img/maker.jpg")
}
