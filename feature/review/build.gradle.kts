plugins {
    alias(libs.plugins.zenread.android.feature)
}

android {
    namespace = "com.zenread.feature.review"
}

dependencies {
    implementation(project(":data:review"))
    // the reader's own highlight color names (docs/annotation-library.md)
    implementation(project(":core:datastore"))
    // "Read aloud" on a card uses the user's TTS engine and voice.
    implementation(project(":data:tts"))
    implementation(libs.androidx.activity.compose)
    implementation(libs.androidx.core.ktx)
    // quote cards (shared with notes and the reader, see ARCHITECTURE §18)
    implementation(project(":feature:quotecard"))

    testImplementation(libs.kotlinx.coroutines.test)
}
