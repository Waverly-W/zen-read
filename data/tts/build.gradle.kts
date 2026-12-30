plugins {
    alias(libs.plugins.zenread.android.library)
    alias(libs.plugins.zenread.hilt)
    alias(libs.plugins.zenread.robolectric)
    alias(libs.plugins.kotlin.serialization)
}

android {
    namespace = "com.zenread.data.tts"
    defaultConfig {
        consumerProguardFiles("consumer-rules.pro")
    }
}

ksp {
    arg("room.schemaLocation", "$projectDir/schemas")
    arg("room.generateKotlin", "true")
}

dependencies {
    implementation(project(":core:common"))
    implementation(project(":core:datastore"))
    implementation(project(":core:network"))
    api(libs.androidx.media3.session)
    implementation(libs.androidx.media3.exoplayer)
    implementation(libs.androidx.datastore.preferences)
    implementation(libs.androidx.core.ktx)
    implementation(libs.kotlinx.coroutines.android)
    // Who speaks in a book (tts_cast.db).
    implementation(libs.androidx.room.runtime)
    implementation(libs.androidx.room.ktx)
    ksp(libs.androidx.room.compiler)
    // Offline neural voices (Kokoro, Piper/VITS) and the .tar.bz2 model packs they come in.
    implementation("${libs.sherpa.onnx.get().module}:${libs.versions.sherpa.onnx.get()}@aar")
    implementation(libs.commons.compress)

    testImplementation(libs.kotlinx.coroutines.test)
}
