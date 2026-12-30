plugins {
    alias(libs.plugins.zenread.android.feature)
}

android {
    namespace = "com.zenread.feature.settings"
}

dependencies {
    implementation(project(":data:translate"))
    implementation(project(":data:tts"))
    // phase 5 (AI)
    implementation(project(":data:ai"))
    // book titles for the 书友圈 progress page
    implementation(project(":data:library"))
    implementation(libs.androidx.activity.compose)
    implementation(project(":data:sync"))
    implementation(project(":core:datastore"))
    // update check (GitHub releases)
    implementation(project(":core:network"))
    implementation(project(":feature:fonts"))
    implementation(project(":feature:ttsvoices"))
    implementation(project(":feature:textrules"))
    // appearance: per-app language
    implementation(libs.androidx.appcompat)
    // scanning the web client's QR code
    implementation(libs.androidx.camera.camera2)
    implementation(libs.androidx.camera.lifecycle)
    implementation(libs.androidx.camera.compose)
    implementation(libs.zxing.core)
}
