package com.signalmapper.app

import android.content.ClipData
import android.content.Context
import android.content.Intent
import androidx.core.content.FileProvider
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

object CsvExport {
    /** Writes [points] to a file in the cache folder. Call off the main thread. */
    fun write(context: Context, points: List<SignalPoint>): File {
        val dir = File(context.cacheDir, "exports")
        dir.deleteRecursively() // keep only the latest export
        dir.mkdirs()
        val file = File(dir, "signal_${SimpleDateFormat("yyyy-MM-dd_HHmmss", Locale.US).format(Date())}.csv")
        val iso = SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ssXXX", Locale.US)
        file.bufferedWriter().use { out ->
            out.write("time,trip,latitude,longitude,accuracy_m,dbm,level,signal,network,carrier\r\n")
            for (p in points) {
                val s = p.signal
                out.write(
                    listOf(
                        iso.format(Date(p.time)), p.sessionId,
                        "%.6f".format(Locale.US, p.lat), "%.6f".format(Locale.US, p.lon),
                        "%.1f".format(Locale.US, p.accuracy), s.dbm ?: "", s.level,
                        Level.of(s.level).label, s.network, quote(s.carrier)
                    ).joinToString(",")
                )
                out.write("\r\n")
            }
        }
        return file
    }

    fun shareIntent(context: Context, file: File): Intent {
        val uri = FileProvider.getUriForFile(context, "${context.packageName}.files", file)
        val send = Intent(Intent.ACTION_SEND).apply {
            type = "text/csv"
            putExtra(Intent.EXTRA_STREAM, uri)
            putExtra(Intent.EXTRA_SUBJECT, file.name)
            clipData = ClipData.newRawUri(file.name, uri)
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
        return Intent.createChooser(send, "Export CSV")
    }

    private fun quote(s: String) =
        if (s.any { it in ",\"\r\n" }) "\"" + s.replace("\"", "\"\"") + "\"" else s
}
