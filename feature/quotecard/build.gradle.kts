plugins {
    alias(libs.plugins.zenread.android.feature)
}

android {
    namespace = "com.zenread.feature.quotecard"
}

// Quote cards: the card, its preview sheet, PNG rendering, sharing and saving. Opened from the
// Notes screen and from the reader's annotation menus; it has no navigation entry of its own.
dependencies {
    implementation(libs.androidx.activity.compose)
    // FileProvider
    implementation(libs.androidx.core.ktx)
}
