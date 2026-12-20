import java.security.MessageDigest

import org.jetbrains.kotlin.gradle.ExperimentalWasmDsl

plugins {
    id("org.jetbrains.kotlin.multiplatform")
}

// The browser version: the app's own screens (ui/), built against stand-ins for the Android classes
// they use (src/wasmJsMain/kotlin/android), on the shared game (core).
val gameAssets = tasks.register<Sync>("gameAssets") {
    from(rootProject.file("app/src/main/res/raw")) { into("sounds") }
    from(rootProject.file("app/src/main/res/drawable-nodpi")) { into("img") }
    into(layout.buildDirectory.dir("gameAssets"))
}

kotlin {
    @OptIn(ExperimentalWasmDsl::class)
    wasmJs {
        outputModuleName.set("moonrack")
        browser {
            commonWebpackConfig { outputFileName = "moonrack.js" }
        }
        binaries.executable()
    }
    sourceSets {
        wasmJsMain {
            kotlin.srcDir(rootProject.file("ui"))
            resources.srcDir(gameAssets)
            dependencies {
                implementation(project(":core"))
            }
        }
    }
}

// The web page as it is served: the page and its files, and the compiled game. Plain files, no
// bundler: the browser loads the game's module directly.
tasks.register<Sync>("site") {
    dependsOn("compileProductionExecutableKotlinWasmJs", ":webai:compileProductionExecutableKotlinWasmJs")
    from(layout.buildDirectory.dir("compileSync/wasmJs/main/productionExecutable/kotlin")) { exclude("*.map") }
    // the computer player's worker
    from(project(":webai").layout.buildDirectory.dir("compileSync/wasmJs/main/productionExecutable/kotlin")) { exclude("*.map") }
    from(tasks.named("wasmJsProcessResources"))
    val out = layout.buildDirectory.dir("site")
    into(out)
    // every file the page loads carries a stamp of this build, so a browser never mixes an old cached
    // piece with a new one
    doLast {
        val dir = out.get().asFile
        val wasm = dir.resolve("moonrack.wasm").readBytes() + dir.resolve("moonrack-ai.wasm").readBytes()
        val v = MessageDigest.getInstance("SHA-256").digest(wasm).take(5).joinToString("") { "%02x".format(it) }
        fun stamp(name: String, vararg refs: String) {
            val f = dir.resolve(name)
            var t = f.readText()
            for (r in refs) t = t.replace(r, "$r?v=$v")
            f.writeText(t)
        }
        stamp("index.html", "moonrack.mjs", "audio.js", "net.js", "ai.js")
        stamp("ai.js", "ai-worker.js")
        stamp("ai-worker.js", "./moonrack-ai.mjs")
        stamp("moonrack-ai.mjs", "./moonrack-ai.import-object.mjs", "./moonrack-ai.wasm")
        stamp("moonrack-ai.import-object.mjs", "./moonrack-ai.js-builtins.mjs")
        stamp("moonrack.mjs", "./moonrack.import-object.mjs", "./moonrack.wasm")
        stamp("moonrack.import-object.mjs", "./moonrack.js-builtins.mjs")
        // the offline copy: every file of this build, the stamped ones by their stamped names
        val stamped = setOf(
            "audio.js", "net.js", "ai.js", "ai-worker.js", "moonrack.mjs", "moonrack.import-object.mjs", "moonrack.js-builtins.mjs", "moonrack.wasm",
            "moonrack-ai.mjs", "moonrack-ai.import-object.mjs", "moonrack-ai.js-builtins.mjs", "moonrack-ai.wasm",
        )
        val files = listOf("./") + dir.walkTopDown().filter { it.isFile && it.name != "sw.js" && it.name != "index.html" && !it.name.startsWith(".") }
            .map { it.relativeTo(dir).invariantSeparatorsPath }
            .map { if (it in stamped) "$it?v=$v" else it }.sorted()
        val sw = dir.resolve("sw.js")
        sw.writeText(sw.readText().replace("__VERSION__", v)
            .replace("__FILES__", files.joinToString(",\n  ", "[\n  ", "\n]") { "'$it'" }))
    }
}
