plugins {
    alias(libs.plugins.zenread.android.feature)
}

android {
    namespace = "com.zenread.feature.pdftext"
}

// The text version of a PDF (docs/pdf-reflow.md): the row and dialogs shared by the reader and the
// book detail page. It has no navigation entry of its own.
dependencies {
    implementation(project(":data:library"))
}
