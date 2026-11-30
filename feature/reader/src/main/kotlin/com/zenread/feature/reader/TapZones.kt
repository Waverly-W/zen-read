package com.zenread.feature.reader

enum class TapAction { PREV, NEXT, TOGGLE_CHROME }

/**
 * Left third turns back, right third turns forward, the middle toggles the menu; [rightToLeft]
 * swaps the two edges. While the menu is open, any tap just closes it.
 */
fun tapAction(x: Float, chromeVisible: Boolean, rightToLeft: Boolean = false): TapAction = when {
    chromeVisible -> TapAction.TOGGLE_CHROME
    x < 0.3f -> if (rightToLeft) TapAction.NEXT else TapAction.PREV
    x > 0.7f -> if (rightToLeft) TapAction.PREV else TapAction.NEXT
    else -> TapAction.TOGGLE_CHROME
}
