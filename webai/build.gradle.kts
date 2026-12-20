import org.jetbrains.kotlin.gradle.ExperimentalWasmDsl

plugins {
    id("org.jetbrains.kotlin.multiplatform")
}

// The browser's computer player, on its own: the shared game (core) built to run in a worker, so the
// page keeps moving while a shot is thought over. The web module puts it in the site.
kotlin {
    @OptIn(ExperimentalWasmDsl::class)
    wasmJs {
        outputModuleName.set("moonrack-ai")
        browser()
        binaries.executable()
    }
    sourceSets {
        wasmJsMain.dependencies {
            implementation(project(":core"))
        }
    }
}
