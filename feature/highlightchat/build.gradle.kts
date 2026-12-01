plugins {
    alias(libs.plugins.zenread.android.feature)
}

android {
    namespace = "com.zenread.feature.highlightchat"
}

// "Chat with my highlights" (docs/highlight-chat.md): AI answers from every book's highlights.
dependencies {
    implementation(project(":data:library"))
    implementation(project(":data:ai"))
    implementation(libs.markdown.renderer.m3)
}
