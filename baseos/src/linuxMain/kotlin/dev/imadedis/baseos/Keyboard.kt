package dev.imadedis.baseos

/**
 * An on-screen keyboard for the d-pad: letters, then (Y) capitals, then (Y) numbers and symbols.
 * A types the key, B deletes (or cancels when empty), X types a space, Start is done, M cancels.
 * On desktop a real keyboard types straight into it (Enter done, Backspace delete, Esc cancel).
 */
class Keyboard(val title: String, val masked: Boolean = false, val onDone: (String?) -> Unit) {
    var text = ""
    var page = 0
    var row = 0; var col = 0
    val pages = listOf(
        listOf("1234567890", "qwertyuiop", "asdfghjkl-", "zxcvbnm_.@"),
        listOf("1234567890", "QWERTYUIOP", "ASDFGHJKL-", "ZXCVBNM_.@"),
        listOf("!\"#$%&'()*", "+,/:;<=>?[", "]\\^`{|}~ -", "1234567890"),
    )
    val keys get() = pages[page]
    fun key(b: Input.Button) {
        when (b) {
            Input.Button.LEFT -> col = (col - 1 + 10) % 10
            Input.Button.RIGHT -> col = (col + 1) % 10
            Input.Button.UP -> row = (row - 1 + keys.size) % keys.size
            Input.Button.DOWN -> row = (row + 1) % keys.size
            Input.Button.A -> text += keys[row][col]
            Input.Button.X -> text += " "
            Input.Button.Y -> page = (page + 1) % pages.size
            Input.Button.B -> if (text.isEmpty()) onDone(null) else text = text.dropLast(1)
            Input.Button.START -> onDone(text)
            Input.Button.MENU -> onDone(null) // M (desktop: Esc) cancels
            else -> {}
        }
    }
}
