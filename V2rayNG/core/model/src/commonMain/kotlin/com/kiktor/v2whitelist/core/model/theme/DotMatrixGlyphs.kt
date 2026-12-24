package com.kiktor.v2whitelist.core.model.theme

/**
 * Compact 5x7 dot-matrix bitmap font for decorative status dial labels (OFF, SCAN, ON, ERR)
 * in the Nothing theme. Shared by Android and Desktop so both render identical glyph matrices
 * without bundling multi-megabyte font files.
 */
object DotMatrixGlyphs {
    const val GLYPH_WIDTH = 5
    const val GLYPH_HEIGHT = 7

    private val glyphs: Map<Char, List<String>> = mapOf(
        'A' to listOf(
            "01110",
            "10001",
            "10001",
            "11111",
            "10001",
            "10001",
            "10001"
        ),
        'C' to listOf(
            "01110",
            "10001",
            "10000",
            "10000",
            "10000",
            "10001",
            "01110"
        ),
        'E' to listOf(
            "11111",
            "10000",
            "10000",
            "11110",
            "10000",
            "10000",
            "11111"
        ),
        'F' to listOf(
            "11111",
            "10000",
            "10000",
            "11110",
            "10000",
            "10000",
            "10000"
        ),
        'N' to listOf(
            "10001",
            "11001",
            "10101",
            "10011",
            "10001",
            "10001",
            "10001"
        ),
        'O' to listOf(
            "01110",
            "10001",
            "10001",
            "10001",
            "10001",
            "10001",
            "01110"
        ),
        'R' to listOf(
            "11110",
            "10001",
            "10001",
            "11110",
            "10100",
            "10010",
            "10001"
        ),
        'S' to listOf(
            "01111",
            "10000",
            "10000",
            "01110",
            "00001",
            "00001",
            "11110"
        )
    )

    fun glyphFor(ch: Char): List<String>? = glyphs[ch.uppercaseChar()]

    fun labelForState(state: ConnectVisualState): String = when (state) {
        ConnectVisualState.CONNECTED -> "ON"
        ConnectVisualState.CONNECTING -> "SCAN"
        ConnectVisualState.ERROR -> "ERR"
        ConnectVisualState.DISCONNECTED -> "OFF"
    }
}
