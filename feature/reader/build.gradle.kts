plugins {
    alias(libs.plugins.zenread.android.feature)
    // ReaderViewModelPreviewTest runs the ViewModel over an in-memory Room library.
    alias(libs.plugins.zenread.robolectric)
}

android {
    namespace = "com.zenread.feature.reader"
}

dependencies {
    implementation(project(":reader:engine"))
    // native comic reader (docs/comic-reader.md)
    implementation(project(":reader:comic"))
    implementation(project(":data:library"))
    implementation(project(":core:datastore"))
    implementation(project(":data:tts"))
    implementation(project(":feature:fonts"))
    implementation(project(":feature:ttsvoices"))
    implementation(project(":feature:textrules"))
    implementation(project(":feature:pdftext"))
    implementation(libs.androidx.activity.compose)
    implementation(libs.androidx.core.ktx)
    implementation(project(":data:translate"))
    // phase 5 (AI)
    implementation(project(":data:ai"))
    implementation(libs.markdown.renderer.m3)
    // reading statistics
    implementation(project(":data:stats"))
    // mini player cover
    implementation(libs.coil.compose)
    // quote cards (shared with Notes, see ARCHITECTURE §18)
    implementation(project(":feature:quotecard"))

    // ReadingTimeTrackerTest drives a real ReadingStatsRepository over a fake DAO.
    testImplementation(project(":core:database"))
    testImplementation(libs.kotlinx.coroutines.test)
    testImplementation(libs.androidx.room.runtime)
}
