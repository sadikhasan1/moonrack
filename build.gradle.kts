plugins {
    id("com.android.application") version "9.5.0" apply false
    // Sets the Kotlin version that the Android plugin's built-in Kotlin support compiles with.
    id("org.jetbrains.kotlin.jvm") version "2.4.21" apply false
    // The shared game code, for the app and the browser.
    id("org.jetbrains.kotlin.multiplatform") version "2.4.21" apply false
}
