package dev.tgclient.demo

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import dev.tgclient.ui.GeoPoint
import dev.tgclient.ui.onMap
import java.io.File
import kotlin.math.floor
import kotlin.math.pow
import org.drinkless.tdlib.TdApi

/** The zoom at which a block of the invented city is [BLOCK] units wide. */
private const val CITY_ZOOM = 16
private const val BLOCK = 120.0

/** An invented city that is the same everywhere, so a map that is moved or zoomed shows the same streets. */
internal fun drawDemoMap(request: TdApi.GetMapThumbnailFile, target: File) {
    val scale = request.scale
    val bitmap = Bitmap.createBitmap(request.width * scale, request.height * scale, Bitmap.Config.ARGB_8888)
    val canvas = Canvas(bitmap)
    canvas.drawColor(Color.rgb(233, 229, 220))
    canvas.scale(scale.toFloat(), scale.toFloat())
    val zoom = request.zoom.toDouble()
    val center = GeoPoint(request.location.latitude, request.location.longitude).onMap(zoom)
    val left = center.x - request.width / 2.0
    val top = center.y - request.height / 2.0
    val block = BLOCK * 2.0.pow(request.zoom - CITY_ZOOM)
    val street = (block / 9).toFloat()
    val paint = Paint(Paint.ANTI_ALIAS_FLAG)
    val columns = floor(left / block).toLong()..floor((left + request.width) / block).toLong()
    val rows = floor(top / block).toLong()..floor((top + request.height) / block).toLong()
    for (column in columns) for (row in rows) {
        val x = (column * block - left).toFloat()
        val y = (row * block - top).toFloat()
        val size = block.toFloat()
        val kind = (column * 7 + row * 13).mod(11)
        if (kind < 2) {
            paint.color = if (kind == 0) Color.rgb(196, 224, 180) else Color.rgb(170, 208, 232)
            canvas.drawRect(x, y, x + size, y + size, paint)
        }
        paint.color = Color.WHITE
        canvas.drawRect(x, y, x + size, y + street, paint)
        canvas.drawRect(x, y, x + street, y + size, paint)
        paint.color = Color.rgb(110, 110, 110)
        paint.textSize = size / 8
        canvas.drawText("${column.mod(100)}/${row.mod(100)}", x + size / 4, y + size / 2, paint)
    }
    target.outputStream().use { bitmap.compress(Bitmap.CompressFormat.PNG, 100, it) }
    bitmap.recycle()
}
