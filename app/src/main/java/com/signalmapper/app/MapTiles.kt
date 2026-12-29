package com.signalmapper.app

import android.content.Context
import android.net.Uri
import org.osmdroid.tileprovider.tilesource.XYTileSource
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL

/** CARTO map tiles. CARTO needs a (free) key since September 2026; it is entered in the app. */
object MapTiles {
    const val KEY_PAGE = "https://carto.com/basemaps/apikey/"
    private const val PATH = "basemaps.cartocdn.com/rastertiles/voyager/"

    private fun prefs(context: Context) = context.getSharedPreferences("map", Context.MODE_PRIVATE)

    fun key(context: Context): String = prefs(context).getString("carto_key", "").orEmpty()

    fun saveKey(context: Context, key: String) = prefs(context).edit().putString("carto_key", key).apply()

    fun source(key: String) = XYTileSource(
        // The name is part of the tile cache's key, so a new key never shows tiles cached with an old one.
        "CartoVoyager-${key.hashCode()}", 0, 20, 256, ".png?key=${Uri.encode(key)}",
        Array(4) { "https://${'a' + it}.$PATH" },
        "© OpenStreetMap contributors © CARTO"
    )

    /**
     * Asks CARTO for a tile with [key]. A bad key is not an error there: it returns the same
     * watermarked image as no key at all, so the two are compared. Call off the main thread.
     */
    @Throws(IOException::class)
    fun isKeyAccepted(key: String): Boolean {
        val tile = "https://a.${PATH}12/1206/1539.png"
        return !fetch("$tile?key=${Uri.encode(key)}").contentEquals(fetch(tile))
    }

    private fun fetch(url: String): ByteArray {
        val connection = URL(url).openConnection() as HttpURLConnection
        try {
            connection.connectTimeout = 15_000
            connection.readTimeout = 15_000
            connection.setRequestProperty("User-Agent", Tuning.USER_AGENT)
            if (connection.responseCode != 200) throw IOException("CARTO answered ${connection.responseCode}")
            return connection.inputStream.use { it.readBytes() }
        } finally {
            connection.disconnect()
        }
    }
}
