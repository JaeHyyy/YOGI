package com.example.front

import android.content.res.AssetManager
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.util.LruCache
import java.io.DataInputStream
import java.net.URL
import javax.net.ssl.HttpsURLConnection
import kotlin.math.PI
import kotlin.math.floor
import kotlin.math.ln
import kotlin.math.tan

internal class TerrainElevation(assets: AssetManager) {
    // Called on the activity's single elevation worker. Terrarium RGB samples are
    // approximately EGM96 orthometric heights. ARCore expects WGS84 ellipsoidal heights.
    private val tiles = LruCache<String, Bitmap>(16)
    private val geoid by lazy {
        // Public domain NGA EGM96 via OSGeo egm96_15.gtx, sampled every degree
        // in south-to-north rows and west-to-east columns, in signed centimeters.
        DataInputStream(assets.open("egm96-1deg.bin").buffered()).use { input ->
            ShortArray(181 * 360) { input.readShort() }
        }
    }

    fun groundAltitude(latitude: Double, longitude: Double): Double? {
        if (latitude !in -85.0..85.0 || longitude !in -180.0..180.0) return null
        val zoom = 13
        val tileCount = 1 shl zoom
        val tileX = ((longitude + 180.0) / 360.0 * tileCount) % tileCount
        val tileY = (1 - ln(tan(PI / 4 + Math.toRadians(latitude) / 2)) / PI) / 2 * tileCount
        val x = floor(tileX).toInt()
        val y = floor(tileY).toInt()
        val key = "$zoom/$x/$y.png"
        val tile = tiles.get(key) ?: (download(key) ?: return null).also { tiles.put(key, it) }
        val pixelX = ((tileX - x) * tile.width).toInt().coerceIn(0, tile.width - 1)
        val pixelY = ((tileY - y) * tile.height).toInt().coerceIn(0, tile.height - 1)
        // Urban terrain rasters can include rooftops. A lower quartile of nearby
        // samples reduces tall-building spikes without taking the lowest pixel.
        val heights = mutableListOf<Double>()
        for (row in maxOf(0, pixelY - 2)..minOf(tile.height - 1, pixelY + 2)) {
            for (column in maxOf(0, pixelX - 2)..minOf(tile.width - 1, pixelX + 2)) {
                val height = decodeHeight(tile.getPixel(column, row))
                if (height in -500.0..9000.0) heights.add(height)
            }
        }
        if (heights.isEmpty()) return null
        heights.sort()
        return heights[(heights.size - 1) / 4] + geoidOffset(latitude, longitude)
    }

    private fun decodeHeight(pixel: Int): Double {
        val red = (pixel ushr 16) and 255
        val green = (pixel ushr 8) and 255
        val blue = pixel and 255
        return red * 256 + green + blue / 256.0 - 32768
    }

    private fun geoidOffset(latitude: Double, longitude: Double): Double {
        val row = latitude + 90
        val column = (longitude + 180) % 360
        val south = floor(row).toInt()
        val west = floor(column).toInt()
        val east = (west + 1) % 360
        val dx = column - west
        val dy = row - south
        val bottom = geoid[south * 360 + west] * (1 - dx) + geoid[south * 360 + east] * dx
        val top = geoid[(south + 1) * 360 + west] * (1 - dx) + geoid[(south + 1) * 360 + east] * dx
        return (bottom * (1 - dy) + top * dy) / 100
    }

    private fun download(key: String): Bitmap? {
        val url = URL("https://s3.amazonaws.com/elevation-tiles-prod/terrarium/$key")
        val connection = url.openConnection() as HttpsURLConnection
        connection.connectTimeout = 3500
        connection.readTimeout = 3500
        return try {
            if (connection.responseCode != 200) return null
            connection.inputStream.use { BitmapFactory.decodeStream(it) }
        } finally {
            connection.disconnect()
        }
    }
}
