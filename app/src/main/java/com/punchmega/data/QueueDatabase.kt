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
    @ColumnInfo(defaultValue = "0") val packedFiles: Int = 0,
    @ColumnInfo(defaultValue = "0") val totalFiles: Int = 0,
    val uri: String? = null, @ColumnInfo(defaultValue = "0.0") val speed: Double = 0.0, val status: String = "QUEUED", val error: String? = null
)
@Immutable
@Entity(tableName = "recent_links")
data class RecentLink(@PrimaryKey val link: String, val timestamp: Long)
@Entity(tableName = "download_segments", primaryKeys = ["downloadId", "index"], foreignKeys = [ForeignKey(entity = DownloadEntry::class, parentColumns = ["id"], childColumns = ["downloadId"], onDelete = ForeignKey.CASCADE)])
data class DownloadSegment(val downloadId: Long, val index: Int, val start: Long, val end: Long, val offset: Long)
@Entity(tableName = "archive_items", primaryKeys = ["downloadId", "index"], foreignKeys = [ForeignKey(entity = DownloadEntry::class, parentColumns = ["id"], childColumns = ["downloadId"], onDelete = ForeignKey.CASCADE)])
data class ArchiveItem(val downloadId: Long, val index: Int, val nodeId: String, val nodeKey: String, val path: String, val size: Long)
@Entity(tableName = "zip_entries", primaryKeys = ["downloadId", "index"], foreignKeys = [ForeignKey(entity = DownloadEntry::class, parentColumns = ["id"], childColumns = ["downloadId"], onDelete = ForeignKey.CASCADE)])
data class ZipEntryEntity(val downloadId: Long, val index: Int, val path: String, val crc32: Long, val size: Long, val localHeaderOffset: Long, val nextWriteOffset: Long)
object QueueIdentity {
    fun lazy(section: String, id: String) = "${section}_$id"
    fun pendingKey(item: DownloadEntry) = "${item.sourceId}:${item.nodeId}:${item.saveMode}"
    fun distinctPending(items: List<DownloadEntry>) = items.distinctBy(::pendingKey)
}
data class QueueSummary(val total: Int, val active: Int, val paused: Int, val done: Int, val completed: Int, val speed: Double, val downloaded: Long, val bytes: Long)
@Dao interface QueueDao {
    @Insert suspend fun insertArchiveItems(items: List<ArchiveItem>)
    @Query("SELECT * FROM zip_entries WHERE downloadId = :id ORDER BY `index`") suspend fun zipEntries(id: Long): List<ZipEntryEntity>
    @Insert suspend fun insertZipEntry(item: ZipEntryEntity)
    @Query("DELETE FROM zip_entries WHERE downloadId = :id") suspend fun clearZipEntries(id: Long)
    @Query("DELETE FROM archive_items WHERE downloadId = :id") suspend fun clearArchiveItems(id: Long)
    @Query("SELECT * FROM archive_items WHERE downloadId = :id AND `index` > :after ORDER BY `index` LIMIT 50") suspend fun archivePage(id: Long, after: Int): List<ArchiveItem>
    @Transaction suspend fun insertArchive(entry: DownloadEntry, items: List<ArchiveItem>): Long {
        if (pendingDuplicates(entry.sourceId, entry.nodeId, entry.saveMode) != 0) return 0
        val id = insert(entry)
        insertArchiveItems(items.map { it.copy(downloadId = id) })
        return id
    }
    @Query("SELECT COUNT(*) AS total, COALESCE(SUM(CASE WHEN status IN ('ACTIVE','QUEUED','PUBLISHING','VERIFYING') THEN 1 ELSE 0 END),0) AS active, COALESCE(SUM(CASE WHEN status IN ('PAUSED','QUOTA','FAILED') THEN 1 ELSE 0 END),0) AS paused, COALESCE(SUM(CASE WHEN status IN ('COMPLETED','CANCELLED') THEN 1 ELSE 0 END),0) AS done, COALESCE(SUM(CASE WHEN status = 'COMPLETED' THEN 1 ELSE 0 END),0) AS completed, COALESCE(SUM(CASE WHEN status = 'ACTIVE' THEN speed ELSE 0 END),0) AS speed, COALESCE(SUM(downloaded),0) AS downloaded, COALESCE(SUM(total),0) AS bytes FROM downloads") fun summary(): Flow<QueueSummary>
    @Query("SELECT * FROM downloads WHERE (:filter = 'All' OR (:filter = 'Active' AND status IN ('ACTIVE','QUEUED','PUBLISHING','VERIFYING')) OR (:filter IN ('Paused','Paused/Failed') AND status IN ('PAUSED','QUOTA','FAILED')) OR (:filter = 'Done' AND status IN ('COMPLETED','CANCELLED'))) ORDER BY id DESC LIMIT :limit OFFSET :offset") fun observePage(filter: String, limit: Int, offset: Int): Flow<List<DownloadEntry>>
    @Query("UPDATE downloads SET status = 'PAUSED', speed = 0 WHERE status IN ('QUEUED','ACTIVE','VERIFYING')") suspend fun pauseAll()
    @Query("UPDATE downloads SET status = 'QUEUED', error = NULL WHERE status IN ('PAUSED','QUOTA','FAILED') AND (:failedOnly = 0 OR error IS NOT NULL)") suspend fun resumeAll(failedOnly: Boolean)
    @Query("SELECT * FROM downloads WHERE id > :afterId AND status NOT IN ('COMPLETED','CANCELLED') ORDER BY id LIMIT 100") suspend fun unfinishedPage(afterId: Long): List<DownloadEntry>
    @Query("DELETE FROM downloads WHERE status IN ('COMPLETED','CANCELLED')") suspend fun clearDone()
    @Query("SELECT * FROM download_segments WHERE downloadId = :id ORDER BY `index`") suspend fun segments(id: Long): List<DownloadSegment>
    @Insert(onConflict = OnConflictStrategy.REPLACE) suspend fun saveSegments(items: List<DownloadSegment>)
    @Query("DELETE FROM download_segments WHERE downloadId = :id") suspend fun deleteSegments(id: Long)
    @Query("SELECT * FROM downloads ORDER BY id DESC") fun observe(): Flow<List<DownloadEntry>>
    @Query("SELECT * FROM downloads WHERE id = :id") suspend fun get(id: Long): DownloadEntry?
    @Query("SELECT * FROM downloads WHERE status IN ('QUEUED','ACTIVE','PUBLISHING','VERIFYING') ORDER BY id LIMIT 50") suspend fun pending(): List<DownloadEntry>
    @Query("UPDATE downloads SET status = :status, error = :reason, speed = 0 WHERE status = 'QUEUED'") suspend fun pauseQueued(status: String, reason: String)
    @Insert suspend fun insert(item: DownloadEntry): Long
    @Query("SELECT COUNT(*) FROM downloads WHERE sourceId = :source AND nodeId = :node AND saveMode = :mode AND status IN ('QUEUED','ACTIVE','PAUSED','QUOTA','FAILED','PUBLISHING')")
    suspend fun pendingDuplicates(source: String, node: String, mode: String): Int
    @Transaction suspend fun insertUnique(items: List<DownloadEntry>): Int {
        var inserted = 0
        for (item in QueueIdentity.distinctPending(items)) if (pendingDuplicates(item.sourceId, item.nodeId, item.saveMode) == 0) { insert(item); inserted++ }
        return inserted
    }
    @Update suspend fun update(item: DownloadEntry)
    @Query("SELECT * FROM recent_links ORDER BY timestamp DESC LIMIT 20") fun recent(): Flow<List<RecentLink>>
    @Insert(onConflict = OnConflictStrategy.REPLACE) suspend fun remember(item: RecentLink)
}
@Database(entities = [DownloadEntry::class, RecentLink::class, DownloadSegment::class, ArchiveItem::class, ZipEntryEntity::class], version = 7, exportSchema = false)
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
                } }, object : Migration(4, 5) { override fun migrate(db: SupportSQLiteDatabase) {
                    db.execSQL("ALTER TABLE downloads ADD COLUMN packedFiles INTEGER NOT NULL DEFAULT 0")
                    db.execSQL("ALTER TABLE downloads ADD COLUMN totalFiles INTEGER NOT NULL DEFAULT 0")
                    db.execSQL("CREATE TABLE IF NOT EXISTS archive_items (downloadId INTEGER NOT NULL, `index` INTEGER NOT NULL, nodeId TEXT NOT NULL, nodeKey TEXT NOT NULL, path TEXT NOT NULL, size INTEGER NOT NULL, PRIMARY KEY(downloadId, `index`), FOREIGN KEY(downloadId) REFERENCES downloads(id) ON UPDATE NO ACTION ON DELETE CASCADE)")
                } }, object : Migration(5, 6) { override fun migrate(db: SupportSQLiteDatabase) {
                    val columns = QueueMigrationCompatibility.columns(db, "downloads")
                    val segmentBackup = QueueMigrationCompatibility.backupTable(db, "download_segments", "pm_segments_backup")
                    val archiveBackup = QueueMigrationCompatibility.backupTable(db, "archive_items", "pm_archive_backup")
                    if (segmentBackup) db.execSQL("DROP TABLE download_segments")
                    if (archiveBackup) db.execSQL("DROP TABLE archive_items")
                    db.execSQL("CREATE TABLE downloads_new (id INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL, link TEXT NOT NULL, nodeId TEXT NOT NULL, nodeKey TEXT NOT NULL, name TEXT NOT NULL, relativePath TEXT NOT NULL, total INTEGER NOT NULL, downloaded INTEGER NOT NULL, sourceId TEXT NOT NULL DEFAULT '', saveMode TEXT NOT NULL DEFAULT 'file', packedFiles INTEGER NOT NULL DEFAULT 0, totalFiles INTEGER NOT NULL DEFAULT 0, uri TEXT, speed REAL NOT NULL DEFAULT 0.0, status TEXT NOT NULL, error TEXT)")
                    val source = QueueMigrationCompatibility.sourceExpression(columns)
                    val mode = QueueMigrationCompatibility.modeExpression(columns)
                    val packed = if ("packedFiles" in columns) "packedFiles" else "0"
                    val totalFiles = if ("totalFiles" in columns) "totalFiles" else "0"
                    val speed = if ("speed" in columns) "speed" else "0.0"
                    db.execSQL("INSERT INTO downloads_new (id,link,nodeId,nodeKey,name,relativePath,total,downloaded,sourceId,saveMode,packedFiles,totalFiles,uri,speed,status,error) SELECT id,link,nodeId,nodeKey,name,relativePath,total,downloaded,$source,$mode,$packed,$totalFiles,uri,$speed,status,error FROM downloads")
                    db.execSQL("DROP TABLE downloads")
                    db.execSQL("ALTER TABLE downloads_new RENAME TO downloads")
                    db.execSQL("CREATE TABLE IF NOT EXISTS download_segments (downloadId INTEGER NOT NULL, `index` INTEGER NOT NULL, start INTEGER NOT NULL, end INTEGER NOT NULL, offset INTEGER NOT NULL, PRIMARY KEY(downloadId, `index`), FOREIGN KEY(downloadId) REFERENCES downloads(id) ON UPDATE NO ACTION ON DELETE CASCADE)")
                    db.execSQL("CREATE TABLE IF NOT EXISTS archive_items (downloadId INTEGER NOT NULL, `index` INTEGER NOT NULL, nodeId TEXT NOT NULL, nodeKey TEXT NOT NULL, path TEXT NOT NULL, size INTEGER NOT NULL, PRIMARY KEY(downloadId, `index`), FOREIGN KEY(downloadId) REFERENCES downloads(id) ON UPDATE NO ACTION ON DELETE CASCADE)")
                    if (segmentBackup) db.execSQL("INSERT INTO download_segments SELECT * FROM pm_segments_backup")
                    if (archiveBackup) db.execSQL("INSERT INTO archive_items SELECT * FROM pm_archive_backup")
                    if (segmentBackup) db.execSQL("DROP TABLE pm_segments_backup")
                    if (archiveBackup) db.execSQL("DROP TABLE pm_archive_backup")
                } }, object : Migration(6, 7) { override fun migrate(db: SupportSQLiteDatabase) {
                    val columns = QueueMigrationCompatibility.columns(db, "downloads")
                    if (QueueMigrationCompatibility.requiresDownloadTableRebuild(columns)) QueueMigrationCompatibility.rebuildDownloads(db)
                    db.execSQL("CREATE TABLE IF NOT EXISTS zip_entries (downloadId INTEGER NOT NULL, `index` INTEGER NOT NULL, path TEXT NOT NULL, crc32 INTEGER NOT NULL, size INTEGER NOT NULL, localHeaderOffset INTEGER NOT NULL, nextWriteOffset INTEGER NOT NULL, PRIMARY KEY(downloadId, `index`), FOREIGN KEY(downloadId) REFERENCES downloads(id) ON UPDATE NO ACTION ON DELETE CASCADE)")
                } }).fallbackToDestructiveMigration(dropAllTables = true).fallbackToDestructiveMigrationOnDowngrade(dropAllTables = true).build().also { instance = it }
        }
    }
}

/** Pure compatibility rules kept separate so legacy Room schemas can be regression-tested without a device. */
internal object QueueMigrationCompatibility {
    private val expectedDownloadColumns = setOf("id", "link", "nodeId", "nodeKey", "name", "relativePath", "total", "downloaded", "sourceId", "saveMode", "packedFiles", "totalFiles", "uri", "speed", "status", "error")

    fun requiresDownloadTableRebuild(columns: Set<String>): Boolean = columns != expectedDownloadColumns

    /** Normalizes pre-release v6 queue shapes while retaining queue rows and all child checkpoint records. */
    fun rebuildDownloads(db: SupportSQLiteDatabase) {
        val columns = columns(db, "downloads")
        val segmentBackup = backupTable(db, "download_segments", "pm_segments_v6_backup")
        val archiveBackup = backupTable(db, "archive_items", "pm_archive_v6_backup")
        val zipBackup = backupTable(db, "zip_entries", "pm_zip_v6_backup")
        if (segmentBackup) db.execSQL("DROP TABLE download_segments")
        if (archiveBackup) db.execSQL("DROP TABLE archive_items")
        if (zipBackup) db.execSQL("DROP TABLE zip_entries")

        db.execSQL("CREATE TABLE downloads_new (id INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL, link TEXT NOT NULL, nodeId TEXT NOT NULL, nodeKey TEXT NOT NULL, name TEXT NOT NULL, relativePath TEXT NOT NULL, total INTEGER NOT NULL, downloaded INTEGER NOT NULL, sourceId TEXT NOT NULL DEFAULT '', saveMode TEXT NOT NULL DEFAULT 'file', packedFiles INTEGER NOT NULL DEFAULT 0, totalFiles INTEGER NOT NULL DEFAULT 0, uri TEXT, speed REAL NOT NULL DEFAULT 0.0, status TEXT NOT NULL, error TEXT)")
        fun column(name: String, fallback: String): String = if (name in columns) name else fallback
        val source = sourceExpression(columns)
        val mode = modeExpression(columns)
        val packed = column("packedFiles", "0")
        val totalFiles = column("totalFiles", "0")
        val speed = column("speed", "0.0")
        val uri = column("uri", "NULL")
        val error = column("error", "NULL")
        val status = column("status", "'QUEUED'")
        db.execSQL("INSERT INTO downloads_new (id,link,nodeId,nodeKey,name,relativePath,total,downloaded,sourceId,saveMode,packedFiles,totalFiles,uri,speed,status,error) SELECT id,link,nodeId,nodeKey,name,relativePath,total,downloaded,$source,$mode,$packed,$totalFiles,$uri,$speed,$status,$error FROM downloads")
        db.execSQL("DROP TABLE downloads")
        db.execSQL("ALTER TABLE downloads_new RENAME TO downloads")

        db.execSQL("CREATE TABLE IF NOT EXISTS download_segments (downloadId INTEGER NOT NULL, `index` INTEGER NOT NULL, start INTEGER NOT NULL, end INTEGER NOT NULL, offset INTEGER NOT NULL, PRIMARY KEY(downloadId, `index`), FOREIGN KEY(downloadId) REFERENCES downloads(id) ON UPDATE NO ACTION ON DELETE CASCADE)")
        db.execSQL("CREATE TABLE IF NOT EXISTS archive_items (downloadId INTEGER NOT NULL, `index` INTEGER NOT NULL, nodeId TEXT NOT NULL, nodeKey TEXT NOT NULL, path TEXT NOT NULL, size INTEGER NOT NULL, PRIMARY KEY(downloadId, `index`), FOREIGN KEY(downloadId) REFERENCES downloads(id) ON UPDATE NO ACTION ON DELETE CASCADE)")
        db.execSQL("CREATE TABLE IF NOT EXISTS zip_entries (downloadId INTEGER NOT NULL, `index` INTEGER NOT NULL, path TEXT NOT NULL, crc32 INTEGER NOT NULL, size INTEGER NOT NULL, localHeaderOffset INTEGER NOT NULL, nextWriteOffset INTEGER NOT NULL, PRIMARY KEY(downloadId, `index`), FOREIGN KEY(downloadId) REFERENCES downloads(id) ON UPDATE NO ACTION ON DELETE CASCADE)")
        if (segmentBackup) { db.execSQL("INSERT INTO download_segments SELECT * FROM pm_segments_v6_backup"); db.execSQL("DROP TABLE pm_segments_v6_backup") }
        if (archiveBackup) { db.execSQL("INSERT INTO archive_items SELECT * FROM pm_archive_v6_backup"); db.execSQL("DROP TABLE pm_archive_v6_backup") }
        if (zipBackup) { db.execSQL("INSERT INTO zip_entries SELECT * FROM pm_zip_v6_backup"); db.execSQL("DROP TABLE pm_zip_v6_backup") }
    }

    fun columns(db: SupportSQLiteDatabase, table: String): Set<String> {
        val result = linkedSetOf<String>()
        db.query("PRAGMA table_info(`$table`)").use { cursor ->
            val nameIndex = cursor.getColumnIndex("name")
            while (cursor.moveToNext()) if (nameIndex >= 0) result += cursor.getString(nameIndex)
        }
        return result
    }
    fun sourceExpression(columns: Set<String>): String {
        val source = if ("sourceId" in columns) "NULLIF(sourceId, '')" else null
        val legacyFolder = if ("folderId" in columns) "NULLIF(folderId, '')" else null
        return (listOfNotNull(source, legacyFolder).takeIf { it.isNotEmpty() }?.joinToString(prefix = "COALESCE(", postfix = ", '')") ?: "''")
    }
    fun modeExpression(columns: Set<String>): String = if ("saveMode" in columns) "CASE WHEN lower(saveMode) = 'zip' THEN 'zip' ELSE 'file' END" else "'file'"
    fun backupTable(db: SupportSQLiteDatabase, table: String, backup: String): Boolean {
        val exists = db.query("SELECT 1 FROM sqlite_master WHERE type='table' AND name='$table'").use { it.moveToFirst() }
        if (exists) db.execSQL("CREATE TEMP TABLE $backup AS SELECT * FROM $table")
        return exists
    }
}
