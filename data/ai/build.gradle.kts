plugins {
    alias(libs.plugins.zenread.android.library)
    alias(libs.plugins.zenread.hilt)
    alias(libs.plugins.zenread.robolectric)
    alias(libs.plugins.kotlin.serialization)
}

android {
    namespace = "com.zenread.data.ai"
}

ksp {
    arg("room.schemaLocation", "$projectDir/schemas")
    arg("room.generateKotlin", "true")
}

dependencies {
    api(project(":core:model"))
    api(project(":core:network"))
    implementation(project(":core:common"))
    implementation(project(":core:datastore"))
    implementation(project(":reader:engine"))
    implementation(project(":data:translate"))
    // 书友圈 plugs into the library sync as a SyncExtension.
    implementation(project(":data:sync"))
    // Read-aloud asks who is speaking (docs/multi-voice.md).
    implementation(project(":data:tts"))

    implementation(libs.androidx.core.ktx)
    implementation(libs.androidx.room.runtime)
    implementation(libs.androidx.room.ktx)
    ksp(libs.androidx.room.compiler)
    // ai_index.db needs FTS5, which the platform SQLite does not reliably ship.
    implementation(libs.androidx.sqlite.bundled)
    implementation(libs.androidx.datastore.preferences)
    implementation(libs.androidx.work.runtime.ktx)
    implementation(libs.kotlinx.coroutines.android)

    testImplementation(libs.okhttp.mockwebserver)
    testImplementation(libs.kotlinx.coroutines.test)
}
