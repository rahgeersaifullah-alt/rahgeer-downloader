package com.rahgeer.downloader

import android.content.ContentValues
import android.content.Context
import android.net.Uri
import android.provider.MediaStore
import androidx.room.*
import kotlinx.coroutines.flow.Flow
import java.io.InputStream

@Entity(tableName = "downloads")
data class DownloadItem(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val dmId: Long = -1,
    val title: String,
    val url: String,
    val mime: String,
    val status: String,          // QUEUED, RUNNING, PAUSED, COMPLETED, FAILED, CANCELED
    val progress: Int = 0,
    val uri: String? = null,
    val size: Long = 0,
    val createdAt: Long = System.currentTimeMillis()
)

@Dao
interface DownloadDao {
    @Query("SELECT * FROM downloads ORDER BY createdAt DESC")
    fun all(): Flow<List<DownloadItem>>

    @Query("SELECT * FROM downloads WHERE status = 'RUNNING'")
    suspend fun running(): List<DownloadItem>

    @Insert
    suspend fun insert(item: DownloadItem): Long

    @Update
    suspend fun update(item: DownloadItem)

    @Delete
    suspend fun delete(item: DownloadItem)
}

@Database(entities = [DownloadItem::class], version = 1, exportSchema = false)
abstract class AppDb : RoomDatabase() {
    abstract fun dao(): DownloadDao

    companion object {
        @Volatile private var instance: AppDb? = null
        fun get(context: Context): AppDb = instance ?: synchronized(this) {
            instance ?: Room.databaseBuilder(context.applicationContext, AppDb::class.java, "rahgeer.db")
                .build().also { instance = it }
        }
    }
}

object Prefs {
    private fun sp(c: Context) = c.getSharedPreferences("rahgeer", Context.MODE_PRIVATE)
    fun isDark(c: Context) = sp(c).getBoolean("dark", true)
    fun setDark(c: Context, v: Boolean) = sp(c).edit().putBoolean("dark", v).apply()
    fun tree(c: Context): String? = sp(c).getString("tree", null)
    fun setTree(c: Context, v: String) = sp(c).edit().putString("tree", v).apply()
}

/** Saves a stream into the matching MediaStore folder (Movies / Pictures / Music / Download, under RAHGEER). */
fun saveToDownloads(ctx: Context, input: InputStream, name: String, mime: String): Uri? {
    val (collection, rel) = Storage.target(name, mime)
    val values = ContentValues().apply {
        put(MediaStore.MediaColumns.DISPLAY_NAME, name)
        put(MediaStore.MediaColumns.MIME_TYPE, mime)
        put(MediaStore.MediaColumns.RELATIVE_PATH, rel)
        put(MediaStore.MediaColumns.IS_PENDING, 1)
    }
    val resolver = ctx.contentResolver
    val uri = resolver.insert(collection, values) ?: return null
    return try {
        val out = resolver.openOutputStream(uri, "wt")
        if (out == null) {
            resolver.delete(uri, null, null)
            null
        } else {
            out.use { input.copyTo(it) }
            val done = ContentValues().apply { put(MediaStore.MediaColumns.IS_PENDING, 0) }
            resolver.update(uri, done, null, null)
            uri
        }
    } catch (e: Exception) {
        resolver.delete(uri, null, null)
        null
    }
}
