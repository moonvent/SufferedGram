package dev.tgclient.ui

import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.drawscope.translate
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import com.google.zxing.qrcode.decoder.ErrorCorrectionLevel
import com.google.zxing.qrcode.encoder.ByteMatrix
import com.google.zxing.qrcode.encoder.Encoder

/** The squares of the code, without the empty margin that has to be left around it. */
internal fun qrMatrix(text: String): ByteMatrix = Encoder.encode(text, ErrorCorrectionLevel.M).matrix

/** Black on whatever is behind it. That has to be white, or many scanners do not see the code. */
@Composable
internal fun QrCode(text: String, description: String, modifier: Modifier = Modifier) {
    val matrix = remember(text) { qrMatrix(text) }
    Spacer(
        modifier.aspectRatio(1f).semantics { contentDescription = description }.drawWithCache {
            // Whole pixels, so that no light lines show between the squares.
            val cell = (size.minDimension / matrix.width).toInt().coerceAtLeast(1).toFloat()
            val margin = ((size.minDimension - cell * matrix.width) / 2).toInt().toFloat()
            val squares = Path()
            for (y in 0 until matrix.height) {
                var x = 0
                while (x < matrix.width) {
                    val start = x
                    while (x < matrix.width && matrix.get(x, y) == 1.toByte()) x++
                    if (x > start) squares.addRect(Rect(start * cell, y * cell, x * cell, (y + 1) * cell))
                    x++
                }
            }
            onDrawBehind { translate(margin, margin) { drawPath(squares, Color.Black) } }
        }
    )
}
