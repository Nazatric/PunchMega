package com.punchmega.data

import android.content.Context
import androidx.room.*
import androidx.compose.runtime.Immutable
import androidx.room.migration.Migration
import androidx.sqlite.db.SupportSQLiteDatabase
import kotlinx.coroutines.flow.Flow

@Immutable
@Entity(tableName = "downloads")
data class DownloadEntry(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val link: String, val nodeId: String, val nodeKey: String, val name: String,
    val relativePath: String, val total: Long, val downloaded: Long = 0,
    val uri: String? = null, @ColumnInfo(defaultValue = "0.0") val speed: Double = 0.0, val status: String = "QUEUED", val error: String? = null
)
@Immutable
@Entity(tableName = "recent_links")
data class RecentLink(@PrimaryKey val link: String, val timestamp: Long)
@Dao interface QueueDao {
    @Query("SELECT * FROM downloads ORDER BY id DESC") fun observe(): Flow<List<DownloadEntry>>
    @Query("SELECT * FROM downloads WHERE id = :id") suspend fun get(id: Long): DownloadEntry?
    @Query("SELECT * FROM downloads WHERE status IN ('QUEUED','ACTIVE','PUBLISHING') ORDER BY id") suspend fun pending(): List<DownloadEntry>
    @Insert suspend fun insert(item: DownloadEntry): Long
    @Update suspend fun update(item: DownloadEntry)
    @Query("SELECT * FROM recent_links ORDER BY timestamp DESC LIMIT 20") fun recent(): Flow<List<RecentLink>>
    @Insert(onConflict = OnConflictStrategy.REPLACE) suspend fun remember(item: RecentLink)
}
@Database(entities = [DownloadEntry::class, RecentLink::class], version = 2, exportSchema = false)
abstract class QueueDatabase : RoomDatabase() {
    abstract fun queue(): QueueDao
    companion object {
        @Volatile private var instance: QueueDatabase? = null
        fun get(context: Context): QueueDatabase = instance ?: synchronized(this) {
            instance ?: Room.databaseBuilder(context.applicationContext, QueueDatabase::class.java, "punchmega.db")
                .addMigrations(object : Migration(1, 2) { override fun migrate(db: SupportSQLiteDatabase) { db.execSQL("ALTER TABLE downloads ADD COLUMN speed REAL NOT NULL DEFAULT 0.0") } }).build().also { instance = it }
        }
    }
}
