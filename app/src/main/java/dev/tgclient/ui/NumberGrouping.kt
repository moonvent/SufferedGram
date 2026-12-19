package dev.tgclient.ui

/** Formats a count with underscores between thousands, as Python does: 1234567 -> "1_234_567". */
internal fun Long.grouped(): String {
    val digits = toString()
    val start = if (this < 0) 1 else 0
    val length = digits.length - start
    if (length <= 3) return digits
    val out = StringBuilder(digits.length + length / 3)
    out.append(digits, 0, start)
    for (i in 0 until length) {
        if (i > 0 && (length - i) % 3 == 0) out.append('_')
        out.append(digits[start + i])
    }
    return out.toString()
}

internal fun Int.grouped(): String = toLong().grouped()
