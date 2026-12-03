plugins {
    alias(libs.plugins.zenread.android.feature)
}

android {
    namespace = "com.zenread.feature.library"
}

dependencies {
    implementation(project(":core:common"))
    implementation(project(":data:library"))
    implementation(project(":core:datastore"))
    // AI reader comments switch (docs/ai-comments.md §11.2)
    implementation(project(":data:ai"))
    // screen-lock check before the private shelf opens
    implementation(libs.androidx.biometric)
    implementation(libs.androidx.activity.compose)
    implementation(libs.coil.compose)
}
