plugins {
    alias(libs.plugins.zenread.android.feature)
}

android {
    namespace = "com.zenread.feature.ttsvoices"
}

// The "pick a voice" list shared by Settings › Read aloud and the reader's read-aloud bar.
// It has no navigation entry of its own.
dependencies {
    implementation(project(":data:tts"))
}
