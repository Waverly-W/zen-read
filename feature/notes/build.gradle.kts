plugins {
    alias(libs.plugins.zenread.android.feature)
}

android {
    namespace = "com.zenread.feature.notes"
}

dependencies {
    implementation(project(":data:library"))
    implementation(libs.androidx.activity.compose)
    // quote cards (shared with the reader, see ARCHITECTURE §18)
    implementation(project(":feature:quotecard"))
    // highlight color names (docs/annotation-library.md)
    implementation(project(":core:datastore"))
}
