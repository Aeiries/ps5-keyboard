package io.github.aeiries.typelink.hid

/**
 * One keystroke: a HID usage ID (keyboard/keypad page 0x07) plus the
 * modifier byte to hold with it (only left Shift is used by this app).
 */
data class KeyStroke(val usage: Int, val modifier: Int = 0)

/**
 * US keyboard layout mapping from characters to HID keystrokes.
 *
 * Usage IDs follow the USB HID specification, keyboard page:
 *   a–z = 0x04–0x1D, 1–9 = 0x1E–0x26, 0 = 0x27, Enter = 0x28,
 *   Escape = 0x29, Backspace = 0x2A, Tab = 0x2B, Space = 0x2C,
 *   then punctuation in keyboard order from 0x2D.
 */
object KeyMap {

    const val MOD_LEFT_SHIFT = 0x02

    const val KEY_ENTER = 0x28
    const val KEY_ESCAPE = 0x29
    const val KEY_BACKSPACE = 0x2A
    const val KEY_TAB = 0x2B
    const val KEY_SPACE = 0x2C

    private const val KEY_1 = 0x1E
    private const val KEY_MINUS = 0x2D
    private const val KEY_EQUALS = 0x2E
    private const val KEY_LEFT_BRACKET = 0x2F
    private const val KEY_RIGHT_BRACKET = 0x30
    private const val KEY_BACKSLASH = 0x31
    private const val KEY_SEMICOLON = 0x33
    private const val KEY_APOSTROPHE = 0x34
    private const val KEY_GRAVE = 0x35
    private const val KEY_COMMA = 0x36
    private const val KEY_PERIOD = 0x37
    private const val KEY_SLASH = 0x38

    /** Returns the keystroke for [c], or null if the character has no US-keyboard equivalent. */
    fun forChar(c: Char): KeyStroke? = when (c) {
        in 'a'..'z' -> KeyStroke(0x04 + (c - 'a'))
        in 'A'..'Z' -> KeyStroke(0x04 + (c - 'A'), MOD_LEFT_SHIFT)
        in '1'..'9' -> KeyStroke(KEY_1 + (c - '1'))
        '0' -> KeyStroke(0x27)
        ' ' -> KeyStroke(KEY_SPACE)
        '\n', '\r' -> KeyStroke(KEY_ENTER)
        '\t' -> KeyStroke(KEY_TAB)
        '-' -> KeyStroke(KEY_MINUS)
        '=' -> KeyStroke(KEY_EQUALS)
        '[' -> KeyStroke(KEY_LEFT_BRACKET)
        ']' -> KeyStroke(KEY_RIGHT_BRACKET)
        '\\' -> KeyStroke(KEY_BACKSLASH)
        ';' -> KeyStroke(KEY_SEMICOLON)
        '\'' -> KeyStroke(KEY_APOSTROPHE)
        '`' -> KeyStroke(KEY_GRAVE)
        ',' -> KeyStroke(KEY_COMMA)
        '.' -> KeyStroke(KEY_PERIOD)
        '/' -> KeyStroke(KEY_SLASH)
        // Shifted number row (US layout).
        '!' -> shifted('1')
        '@' -> shifted('2')
        '#' -> shifted('3')
        '$' -> shifted('4')
        '%' -> shifted('5')
        '^' -> shifted('6')
        '&' -> shifted('7')
        '*' -> shifted('8')
        '(' -> shifted('9')
        ')' -> shifted('0')
        // Shifted punctuation (US layout).
        '_' -> KeyStroke(KEY_MINUS, MOD_LEFT_SHIFT)
        '+' -> KeyStroke(KEY_EQUALS, MOD_LEFT_SHIFT)
        '{' -> KeyStroke(KEY_LEFT_BRACKET, MOD_LEFT_SHIFT)
        '}' -> KeyStroke(KEY_RIGHT_BRACKET, MOD_LEFT_SHIFT)
        '|' -> KeyStroke(KEY_BACKSLASH, MOD_LEFT_SHIFT)
        ':' -> KeyStroke(KEY_SEMICOLON, MOD_LEFT_SHIFT)
        '"' -> KeyStroke(KEY_APOSTROPHE, MOD_LEFT_SHIFT)
        '~' -> KeyStroke(KEY_GRAVE, MOD_LEFT_SHIFT)
        '<' -> KeyStroke(KEY_COMMA, MOD_LEFT_SHIFT)
        '>' -> KeyStroke(KEY_PERIOD, MOD_LEFT_SHIFT)
        '?' -> KeyStroke(KEY_SLASH, MOD_LEFT_SHIFT)
        else -> null
    }

    private fun shifted(digit: Char): KeyStroke =
        KeyStroke(forChar(digit)!!.usage, MOD_LEFT_SHIFT)
}
