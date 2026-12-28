package dev.tgclient.ui

import com.google.zxing.common.BitMatrix
import com.google.zxing.qrcode.decoder.Decoder
import org.junit.Assert.assertEquals
import org.junit.Test

class QrCodeTest {
    @Test
    fun theCodeReadsBackAsTheSameLink() {
        for (link in listOf("https://t.me/someone", "https://t.me/contact/" + "a1B2_c3".repeat(20))) {
            val matrix = qrMatrix(link)
            val bits = BitMatrix(matrix.width, matrix.height)
            for (y in 0 until matrix.height) for (x in 0 until matrix.width) {
                if (matrix.get(x, y) == 1.toByte()) bits.set(x, y)
            }
            assertEquals(link, Decoder().decode(bits).text)
        }
    }
}
