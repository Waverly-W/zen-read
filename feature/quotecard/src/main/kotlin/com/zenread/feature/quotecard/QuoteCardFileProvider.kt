package com.zenread.feature.quotecard

import androidx.core.content.FileProvider

/**
 * Its own subclass so the manifest entry cannot clash with another library's FileProvider.
 * Authority `${applicationId}.quotecard`; only `cacheDir/quotes/` is exposed.
 */
class QuoteCardFileProvider : FileProvider(R.xml.quotecard_paths) {
    internal companion object {
        fun authority(packageName: String) = "$packageName.quotecard"
    }
}
