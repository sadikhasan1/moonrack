import org.jetbrains.kotlin.gradle.ExperimentalWasmDsl
import org.jetbrains.kotlin.gradle.dsl.JvmTarget

plugins {
    id("org.jetbrains.kotlin.multiplatform")
}

// The game itself: physics, rules, the computer players, drills and tournaments. Built for the
// Android app (jvm) and for the browser (wasmJs), so both play exactly the same game.
kotlin {
    jvm {
        compilerOptions { jvmTarget.set(JvmTarget.JVM_17) }
    }
    @OptIn(ExperimentalWasmDsl::class)
    wasmJs {
        browser()
    }
    sourceSets {
        jvmTest.dependencies {
            implementation("junit:junit:4.13.2")
        }
    }
}
