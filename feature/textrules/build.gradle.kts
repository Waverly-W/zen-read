plugins {
    alias(libs.plugins.zenread.android.feature)
}

android {
    namespace = "com.zenread.feature.textrules"
}

// Rules for the text of books (docs/text-rules.md): the list and the editor, shared by
// Settings › Reading and the reader. It has no navigation entry of its own.
dependencies {
    implementation(project(":core:datastore"))
    implementation(libs.androidx.activity.compose)
}
