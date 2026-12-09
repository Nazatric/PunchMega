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
    @ColumnInfo(defaultValue = "''") val sourceId: String = "",
    @ColumnInfo(defaultValue = "'file'") val saveMode: String = "file",
    val uri: String? = null, @ColumnInfo(defaultValue = "0.0") val speed: Double = 0.0, val status: String = "QUEUED", val error: String? = null
)
@Immutable
@Entity(tableName = "recent_links")
data class RecentLink(@PrimaryKey val link: String, val timestamp: Long)
@Entity(tableName = "download_segments", primaryKeys = ["downloadId", "index"], foreignKeys = [ForeignKey(entity = DownloadEntry::class, parentColumns = ["id"], childColumns = ["downloadId"], onDelete = ForeignKey.CASCADE)])
data class DownloadSegment(val downloadId: Long, val index: Int, val start: Long, val end: Long, val offset: Long)
@Dao interface QueueDao {
    @Query("SELECT * FROM download_segments WHERE downloadId = :id ORDER BY `index`") suspend fun segments(id: Long): List<DownloadSegment>
    @Insert(onConflict = OnConflictStrategy.REPLACE) suspend fun saveSegments(items: List<DownloadSegment>)
    @Query("DELETE FROM download_segments WHERE downloadId = :id") suspend fun deleteSegments(id: Long)
    @Query("SELECT * FROM downloads ORDER BY id DESC") fun observe(): Flow<List<DownloadEntry>>
    @Query("SELECT * FROM downloads WHERE id = :id") suspend fun get(id: Long): DownloadEntry?
    @Query("SELECT * FROM downloads WHERE status IN ('QUEUED','ACTIVE','PUBLISHING') ORDER BY id") suspend fun pending(): List<DownloadEntry>
    @Insert suspend fun insert(item: DownloadEntry): Long
    @Query("SELECT COUNT(*) FROM downloads WHERE sourceId = :source AND nodeId = :node AND saveMode = :mode AND status IN ('QUEUED','ACTIVE','PAUSED','QUOTA','PUBLISHING')")
    suspend fun pendingDuplicates(source: String, node: String, mode: String): Int
    @Transaction suspend fun insertUnique(items: List<DownloadEntry>): Int {
        var inserted = 0
        for (item in items) if (pendingDuplicates(item.sourceId, item.nodeId, item.saveMode) == 0) { insert(item); inserted++ }
        return inserted
    }
    @Update suspend fun update(item: DownloadEntry)
    @Query("SELECT * FROM recent_links ORDER BY timestamp DESC LIMIT 20") fun recent(): Flow<List<RecentLink>>
    @Insert(onConflict = OnConflictStrategy.REPLACE) suspend fun remember(item: RecentLink)
}
@Database(entities = [DownloadEntry::class, RecentLink::class, DownloadSegment::class], version = 4, exportSchema = false)
abstract class QueueDatabase : RoomDatabase() {
    abstract fun queue(): QueueDao
    companion object {
        @Volatile private var instance: QueueDatabase? = null
        fun get(context: Context): QueueDatabase = instance ?: synchronized(this) {
            instance ?: Room.databaseBuilder(context.applicationContext, QueueDatabase::class.java, "punchmega.db")
                .addMigrations(object : Migration(1, 2) { override fun migrate(db: SupportSQLiteDatabase) { db.execSQL("ALTER TABLE downloads ADD COLUMN speed REAL NOT NULL DEFAULT 0.0") } }, object : Migration(2, 3) { override fun migrate(db: SupportSQLiteDatabase) { db.execSQL("CREATE TABLE IF NOT EXISTS download_segments (downloadId INTEGER NOT NULL, `index` INTEGER NOT NULL, start INTEGER NOT NULL, end INTEGER NOT NULL, offset INTEGER NOT NULL, PRIMARY KEY(downloadId, `index`), FOREIGN KEY(downloadId) REFERENCES downloads(id) ON UPDATE NO ACTION ON DELETE CASCADE)") } }, object : Migration(3, 4) { override fun migrate(db: SupportSQLiteDatabase) {
                    db.execSQL("ALTER TABLE downloads ADD COLUMN sourceId TEXT NOT NULL DEFAULT ''")
                    db.execSQL("ALTER TABLE downloads ADD COLUMN saveMode TEXT NOT NULL DEFAULT 'file'")
                    db.execSQL("UPDATE downloads SET sourceId = CASE WHEN instr(link, '/folder/') > 0 THEN substr(link, instr(link, '/folder/') + 8, instr(substr(link, instr(link, '/folder/') + 8), '#') - 1) WHEN instr(link, '/file/') > 0 THEN substr(link, instr(link, '/file/') + 6, instr(substr(link, instr(link, '/file/') + 6), '#') - 1) WHEN instr(link, '#F!') > 0 THEN substr(link, instr(link, '#F!') + 3, instr(substr(link, instr(link, '#F!') + 3), '!') - 1) WHEN instr(link, '#!') > 0 THEN substr(link, instr(link, '#!') + 2, instr(substr(link, instr(link, '#!') + 2), '!') - 1) ELSE '' END")
                } }).build().also { instance = it }
        }
    }
}
