import java.util.Properties

plugins {
    alias(libs.plugins.zenread.android.application)
    alias(libs.plugins.zenread.android.compose)
    alias(libs.plugins.zenread.hilt)
    alias(libs.plugins.kotlin.serialization)
}

android {
    namespace = "com.zenread.app"

    defaultConfig {
        applicationId = "com.zenread.reader"
        versionCode = 46
        versionName = "0.25.0"
        // 64-bit ARM only: sherpa-onnx (offline TTS) adds ~25 MB of native code per ABI, and
        // 32-bit-only phones are rare. x86_64 is added to debug builds for the emulator.
        ndk {
            abiFilters += "arm64-v8a"
            // `-Pzenread.extraAbis=x86_64` lets a release build run on the emulator for smoke tests.
            providers.gradleProperty("zenread.extraAbis").orNull?.split(',')?.forEach { abiFilters += it.trim() }
        }
    }

    packaging {
        // Compress the ~25 MB sherpa-onnx library in the APK instead of storing it page-aligned:
        // a smaller download matters more for a reader than skipping one extraction on install.
        jniLibs { useLegacyPackaging = true }
    }

    // Release signing comes from key.properties at the repository root (not in git):
    // storeFile, storePassword, keyAlias, keyPassword. Without it the release build is unsigned.
    val keyProps = rootProject.file("key.properties").takeIf { it.exists() }
        ?.let { file -> Properties().apply { file.inputStream().use(::load) } }
    signingConfigs {
        if (keyProps != null) {
            create("release") {
                storeFile = file(keyProps.getProperty("storeFile"))
                storePassword = keyProps.getProperty("storePassword")
                keyAlias = keyProps.getProperty("keyAlias")
                keyPassword = keyProps.getProperty("keyPassword")
            }
        }
    }

    buildTypes {
        debug {
            applicationIdSuffix = ".debug"
            ndk { abiFilters += "x86_64" }
        }
        release {
            isMinifyEnabled = true
            isShrinkResources = true
            proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"), "proguard-rules.pro")
            if (keyProps != null) signingConfig = signingConfigs.getByName("release")
        }
    }
}

dependencies {
    implementation(project(":core:common"))
    implementation(project(":core:designsystem"))
    implementation(project(":core:model"))
    implementation(project(":core:network"))
    implementation(project(":feature:library"))
    implementation(project(":feature:reader"))
    // ReaderWebViewPool: the first reader page is prepared once the app is idle.
    implementation(project(":reader:engine"))
    implementation(project(":feature:notes"))
    implementation(project(":feature:settings"))
    implementation(project(":data:ai"))

    implementation(libs.androidx.core.ktx)
    implementation(libs.androidx.activity.compose)
    implementation(libs.androidx.lifecycle.runtime.compose)
    implementation(libs.androidx.lifecycle.viewmodel.navigation3)
    implementation(libs.androidx.navigation3.runtime)
    implementation(libs.androidx.navigation3.ui)
    implementation(libs.androidx.compose.material3.navigation.suite)
    implementation(libs.androidx.compose.material3.adaptive)
    implementation(libs.kotlinx.serialization.core)
    // reading statistics
    implementation(project(":feature:stats"))
    // appearance: theme read before the first frame, per-app language (AppCompatActivity)
    implementation(project(":core:datastore"))
    implementation(libs.androidx.appcompat)
    implementation(libs.kotlinx.coroutines.android)
    // home-screen widgets (receivers merge from the module manifest)
    implementation(project(":feature:widget"))
    // chat with highlights (docs/highlight-chat.md)
    implementation(project(":feature:highlightchat"))
    // daily review (entry card, review page)
    implementation(project(":feature:review"))
    // subscriptions and web articles (docs/feeds.md)
    implementation(project(":feature:feeds"))
}
