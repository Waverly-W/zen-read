plugins {
    alias(libs.plugins.zenread.android.library)
    alias(libs.plugins.zenread.android.compose)
    alias(libs.plugins.zenread.robolectric)
    alias(libs.plugins.kotlin.serialization)
}

// Native comic reader engine (docs/comic-reader.md §3): archive page sources, page order,
// ComicInfo.xml, locations, page sizes, decoding, CBR / CB7 / CBT repacking and the Compose
// page components.
// No Room, Hilt ViewModels or data:* here.
android {
    namespace = "com.zenread.reader.comic"
    defaultConfig {
        consumerProguardFiles("consumer-rules.pro")
    }
}

dependencies {
    api(project(":core:model"))
    implementation(project(":core:common"))
    implementation(libs.commons.compress)
    implementation(libs.libarchive)
    implementation(libs.coil.compose)
    implementation(libs.telephoto.zoomable.image.coil3)
    implementation(libs.kotlinx.coroutines.android)
    implementation(libs.kotlinx.serialization.json)
}
