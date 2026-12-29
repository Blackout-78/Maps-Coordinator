package app.mapscoordinator

import android.content.Context
import android.database.sqlite.SQLiteDatabase
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.util.LruCache
import java.io.File
import java.util.concurrent.Executors

/** Aerial photos from files on this phone (.mbtiles). Nothing is downloaded. */
object Photos {
    @Volatile private var dbs: List<SQLiteDatabase> = emptyList()
    var minZoom = 10; private set
    var maxZoom = 16; private set
    /** Year of the photo set, as written in the file. */
    var year = ""; private set
    val ready get() = dbs.isNotEmpty()

    private val cache = object : LruCache<Long, Bitmap>(48 * 1024) {
        override fun sizeOf(key: Long, value: Bitmap): Int = value.byteCount / 1024
    }
    private val waiting = HashSet<Long>()
    private val loader = Executors.newSingleThreadExecutor()

    fun folder(ctx: Context) = File(ctx.filesDir, "photos").apply { mkdirs() }
    fun files(ctx: Context): List<File> = folder(ctx).listFiles { f -> f.name.endsWith(".mbtiles") }?.sortedBy { it.name } ?: emptyList()

    /** Opens every photo file there is. False when there is none. */
    fun open(ctx: Context): Boolean {
        close()
        var lo = 99
        var hi = 0
        dbs = files(ctx).mapNotNull { f ->
            try {
                val d = SQLiteDatabase.openDatabase(f.path, null, SQLiteDatabase.OPEN_READONLY or SQLiteDatabase.NO_LOCALIZED_COLLATORS)
                val meta = HashMap<String, String>()
                d.rawQuery("SELECT name, value FROM metadata", null).use { while (it.moveToNext()) meta[it.getString(0)] = it.getString(1) }
                d.rawQuery("SELECT tile_data FROM tiles LIMIT 1", null).use { if (!it.moveToFirst()) throw IllegalStateException("empty") }
                lo = minOf(lo, meta["minzoom"]?.toIntOrNull() ?: 10)
                hi = maxOf(hi, meta["maxzoom"]?.toIntOrNull() ?: 16)
                year = meta["year"] ?: ""
                d
            } catch (e: Exception) {
                null
            }
        }
        if (dbs.isNotEmpty()) { minZoom = lo; maxZoom = hi }
        return ready
    }

    fun close() {
        val old = dbs
        dbs = emptyList()
        old.forEach { it.close() }
        cache.evictAll()
        synchronized(waiting) { waiting.clear() }
    }

    /** True when the file is a photo file. */
    fun isPhotoFile(f: File): Boolean = try {
        SQLiteDatabase.openDatabase(f.path, null, SQLiteDatabase.OPEN_READONLY or SQLiteDatabase.NO_LOCALIZED_COLLATORS).use { d ->
            d.rawQuery("SELECT tile_data FROM tiles LIMIT 1", null).use { it.moveToFirst() }
        }
    } catch (e: Exception) {
        false
    }

    /** The tile if it is in memory; otherwise it is read in the background and [done] is called. */
    fun tile(z: Int, x: Int, y: Int, done: () -> Unit): Bitmap? {
        val key = (z.toLong() shl 48) or (x.toLong() shl 24) or y.toLong()
        cache.get(key)?.let { return it }
        val all = dbs
        if (all.isEmpty()) return null
        synchronized(waiting) { if (!waiting.add(key)) return null }
        loader.execute {
            val bytes = try {
                val sql = "SELECT tile_data FROM tiles WHERE zoom_level=$z AND tile_column=$x AND tile_row=${PhotoMath.tmsRow(y, z)}"
                all.firstNotNullOfOrNull { d -> d.rawQuery(sql, null).use { if (it.moveToFirst()) it.getBlob(0) else null } }
            } catch (e: Exception) {
                null   // the files were closed meanwhile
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
