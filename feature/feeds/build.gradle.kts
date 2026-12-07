plugins {
    alias(libs.plugins.zenread.android.feature)
}

android {
    namespace = "com.zenread.feature.feeds"
}

dependencies {
    implementation(project(":data:feeds"))
    implementation(project(":data:library"))
    implementation(project(":core:datastore"))
    implementation(libs.androidx.activity.compose)
    implementation(libs.androidx.core.ktx)
    implementation(libs.coil.compose)

    testImplementation(libs.kotlinx.coroutines.test)
}
