package app.mapscoordinator

import android.content.Context
import android.database.sqlite.SQLiteDatabase
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.util.LruCache
import java.io.File
import java.util.concurrent.Executors

/** Aerial photos from a file on this phone (.mbtiles). Nothing is downloaded. */
object Photos {
    private var db: SQLiteDatabase? = null
    var minZoom = 10; private set
    var maxZoom = 16; private set
    /** Year of the photo set, as written in the file. */
    var year = ""; private set
    val ready get() = db != null

    private val cache = object : LruCache<Long, Bitmap>(48 * 1024) {
        override fun sizeOf(key: Long, value: Bitmap): Int = value.byteCount / 1024
    }
    private val waiting = HashSet<Long>()
    private val loader = Executors.newSingleThreadExecutor()

    fun file(ctx: Context) = File(ctx.filesDir, "photos.mbtiles")

    /** Opens the photo file if there is one. False when there is none or it is not a photo file. */
    fun open(ctx: Context): Boolean {
        close()
        val f = file(ctx)
        if (!f.exists()) return false
        return try {
            val d = SQLiteDatabase.openDatabase(f.path, null, SQLiteDatabase.OPEN_READONLY or SQLiteDatabase.NO_LOCALIZED_COLLATORS)
            val meta = HashMap<String, String>()
            d.rawQuery("SELECT name, value FROM metadata", null).use { while (it.moveToNext()) meta[it.getString(0)] = it.getString(1) }
            d.rawQuery("SELECT tile_data FROM tiles LIMIT 1", null).use { if (!it.moveToFirst()) throw IllegalStateException("empty") }
            minZoom = meta["minzoom"]?.toIntOrNull() ?: 10
            maxZoom = meta["maxzoom"]?.toIntOrNull() ?: 16
            year = meta["year"] ?: ""
            db = d
            true
        } catch (e: Exception) {
            false
        }
    }

    fun close() {
        db?.close()
        db = null
        cache.evictAll()
        synchronized(waiting) { waiting.clear() }
    }

    /** The tile if it is in memory; otherwise it is read in the background and [done] is called. */
    fun tile(z: Int, x: Int, y: Int, done: () -> Unit): Bitmap? {
        val key = (z.toLong() shl 48) or (x.toLong() shl 24) or y.toLong()
        cache.get(key)?.let { return it }
        val d = db ?: return null
        synchronized(waiting) { if (!waiting.add(key)) return null }
        loader.execute {
            val bytes = try {
                d.rawQuery("SELECT tile_data FROM tiles WHERE zoom_level=$z AND tile_column=$x AND tile_row=${PhotoMath.tmsRow(y, z)}", null)
                    .use { if (it.moveToFirst()) it.getBlob(0) else null }
            } catch (e: Exception) {
                null   // the file was closed meanwhile
            }
            val bmp = bytes?.let { BitmapFactory.decodeByteArray(it, 0, it.size) }
            if (bmp != null) {
                cache.put(key, bmp)
                synchronized(waiting) { waiting.remove(key) }
                done()
            }   // a spot with no photo stays in "waiting", so it is not asked for again
        }
        return null
    }
}
