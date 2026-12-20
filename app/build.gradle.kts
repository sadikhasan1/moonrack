import java.util.Properties

plugins {
    id("com.android.application")
}

// -Ppublic builds the version for release: no local assets, and signed with the release key
// described by local/keystore.properties when that file exists. Everything under local/ is untracked.
val publicBuild = project.hasProperty("public")
val keyProps = Properties().apply {
    val f = rootProject.file("local/keystore.properties")
    if (f.isFile) f.inputStream().use { load(it) }
}

android {
    namespace = "dev.rackrun.pool"
    compileSdk = 36

    defaultConfig {
        applicationId = "dev.rackrun.pool"
        minSdk = 26
        targetSdk = 36
        versionCode = 10
        versionName = "1.7.1"
    }
    signingConfigs {
        if (keyProps.containsKey("storeFile")) create("release") {
            storeFile = rootProject.file(keyProps.getProperty("storeFile"))
            storePassword = keyProps.getProperty("storePassword")
            keyAlias = keyProps.getProperty("keyAlias")
            keyPassword = keyProps.getProperty("keyPassword")
        }
    }
    buildTypes {
        release {
            // The public build takes the release key; any other build, or one without that key,
            // is signed with the debug key so it installs without a keystore.
            signingConfig = signingConfigs.findByName("release")?.takeIf { publicBuild } ?: signingConfigs.getByName("debug")
            isMinifyEnabled = true
            proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"))
        }
    }
    // A local, untracked folder may add assets (the owner's own player names). Without it, or with
    // -Ppublic, the build is the public one.
    val localAssets = rootProject.file("local/assets")
    if (!publicBuild && localAssets.isDirectory) sourceSets.getByName("main").assets.srcDir(localAssets)
    // The game's screens (ui/) are shared with the browser version, which builds them against its own
    // stand-ins for the few Android classes they use.
    sourceSets.getByName("main").kotlin.srcDir(rootProject.file("ui"))
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
}

dependencies {
    implementation(project(":core"))
}
