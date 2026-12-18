package com.ttapp.data

import androidx.room.*
import androidx.room.migration.Migration
import androidx.sqlite.db.SupportSQLiteDatabase
import kotlinx.coroutines.flow.Flow

@Entity(tableName = "projects")
data class ProjectEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val name: String,
    val color: String = "#00D9E8"
)

@Entity(tableName = "tasks", foreignKeys = [
    ForeignKey(entity = ProjectEntity::class, parentColumns = ["id"], childColumns = ["projectId"], onDelete = ForeignKey.SET_NULL)
], indices = [Index("projectId")])
data class TaskEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val title: String,
    val description: String = "",
    val projectId: Long? = null,
    val createdAt: Long,
    val updatedAt: Long
)

@Entity(tableName = "labels")
data class LabelEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val name: String,
    val color: String = "#00D9E8"
)

@Entity(tableName = "task_labels", primaryKeys = ["taskId", "labelId"], foreignKeys = [
    ForeignKey(entity = TaskEntity::class, parentColumns = ["id"], childColumns = ["taskId"], onDelete = ForeignKey.CASCADE),
    ForeignKey(entity = LabelEntity::class, parentColumns = ["id"], childColumns = ["labelId"], onDelete = ForeignKey.CASCADE)
], indices = [Index("labelId")])
data class TaskLabelEntity(val taskId: Long, val labelId: Long)

@Entity(tableName = "sessions", foreignKeys = [
    ForeignKey(entity = TaskEntity::class, parentColumns = ["id"], childColumns = ["taskId"], onDelete = ForeignKey.CASCADE)
], indices = [Index("taskId")])
data class WorkSessionEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val taskId: Long,
    val startedAt: Long,
    val endedAt: Long? = null,
    val notes: String = "",
    val workDayOverride: String? = null,
    val isManual: Boolean = false,
    val hasTimeRange: Boolean = true
)

@Entity(tableName = "intervals", foreignKeys = [
    ForeignKey(entity = WorkSessionEntity::class, parentColumns = ["id"], childColumns = ["sessionId"], onDelete = ForeignKey.CASCADE),
    ForeignKey(entity = TaskEntity::class, parentColumns = ["id"], childColumns = ["taskId"], onDelete = ForeignKey.CASCADE)
], indices = [Index("sessionId"), Index("taskId")])
data class TimeIntervalEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val taskId: Long,
    val sessionId: Long,
    val startedAt: Long,
    val endedAt: Long,
    val durationMs: Long,
    val notes: String = ""
)

/** Legacy singleton table kept for seamless v1->v2 compatibility; primary active timers live in [ActiveTrackerEntity]. */
@Entity(tableName = "tracking")
data class TrackingEntity(
    @PrimaryKey val id: Int = 1,
    val taskId: Long? = null,
    val sessionId: Long? = null,
    val running: Boolean = false,
    val startWallMs: Long = 0,
    val startElapsedMs: Long = 0,
    val startBootId: Int = -1
)

/** Supports multiple simultaneous running/paused timers without stopping one another. */
@Entity(
    tableName = "active_trackers",
    foreignKeys = [
        ForeignKey(entity = TaskEntity::class, parentColumns = ["id"], childColumns = ["taskId"], onDelete = ForeignKey.CASCADE),
        ForeignKey(entity = WorkSessionEntity::class, parentColumns = ["id"], childColumns = ["sessionId"], onDelete = ForeignKey.CASCADE)
    ],
    indices = [Index("taskId"), Index("sessionId", unique = true)]
)
data class ActiveTrackerEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val taskId: Long,
    val sessionId: Long,
    val running: Boolean = false,
    val startWallMs: Long = 0,
    val startElapsedMs: Long = 0,
    val startBootId: Int = -1,
    val lastInteractedAt: Long = 0
)

@Entity(tableName = "app_settings")
data class AppSettingsEntity(
    @PrimaryKey val id: Int = 1,
    val dayCutoffHour: Int = 1,
    val dayCutoffMinute: Int = 0,
    val themeId: String = "CYAN"
)

data class TaskTotal(val taskId: Long, val totalMs: Long)
data class SessionTotal(val sessionId: Long, val totalMs: Long)

@Dao
interface TrackerDao {
    @Query("SELECT * FROM tasks ORDER BY updatedAt DESC")
    fun tasks(): Flow<List<TaskEntity>>
    @Query("SELECT * FROM tasks ORDER BY updatedAt DESC")
    suspend fun allTasks(): List<TaskEntity>
    @Query("SELECT * FROM tasks WHERE id = :id")
    suspend fun task(id: Long): TaskEntity?
    @Insert suspend fun insertTask(item: TaskEntity): Long
    @Update suspend fun updateTask(item: TaskEntity)
    @Query("DELETE FROM tasks WHERE id = :id") suspend fun deleteTask(id: Long)

    @Query("SELECT * FROM tracking WHERE id = 1")
    fun trackingFlow(): Flow<TrackingEntity?>
    @Query("SELECT * FROM tracking WHERE id = 1")
    suspend fun tracking(): TrackingEntity?
    @Insert(onConflict = OnConflictStrategy.REPLACE) suspend fun setTracking(item: TrackingEntity)

    @Query("SELECT * FROM active_trackers ORDER BY running DESC, lastInteractedAt DESC, id DESC")
    fun activeTrackersFlow(): Flow<List<ActiveTrackerEntity>>
    @Query("SELECT * FROM active_trackers ORDER BY running DESC, lastInteractedAt DESC, id DESC")
    suspend fun allActiveTrackers(): List<ActiveTrackerEntity>
    @Query("SELECT * FROM active_trackers WHERE id = :id")
    suspend fun activeTracker(id: Long): ActiveTrackerEntity?
    @Query("SELECT * FROM active_trackers WHERE taskId = :taskId ORDER BY lastInteractedAt DESC, id DESC LIMIT 1")
    suspend fun activeTrackerForTask(taskId: Long): ActiveTrackerEntity?
    @Query("SELECT * FROM active_trackers WHERE sessionId = :sessionId LIMIT 1")
    suspend fun activeTrackerForSession(sessionId: Long): ActiveTrackerEntity?
    @Insert(onConflict = OnConflictStrategy.REPLACE) suspend fun insertActiveTracker(item: ActiveTrackerEntity): Long
    @Update suspend fun updateActiveTracker(item: ActiveTrackerEntity)
    @Query("DELETE FROM active_trackers WHERE id = :id") suspend fun deleteActiveTracker(id: Long)
    @Query("DELETE FROM active_trackers WHERE sessionId = :sessionId") suspend fun deleteActiveTrackerBySession(sessionId: Long)
    @Query("DELETE FROM active_trackers WHERE taskId = :taskId") suspend fun deleteActiveTrackersForTask(taskId: Long)
    @Query("UPDATE active_trackers SET taskId = :targetTaskId WHERE taskId = :sourceTaskId")
    suspend fun reassignActiveTrackers(sourceTaskId: Long, targetTaskId: Long)
    @Query("DELETE FROM active_trackers") suspend fun clearActiveTrackers()

    @Query("SELECT * FROM app_settings WHERE id = 1")
    fun settingsFlow(): Flow<AppSettingsEntity?>
    @Query("SELECT * FROM app_settings WHERE id = 1")
    suspend fun settings(): AppSettingsEntity?
    @Insert(onConflict = OnConflictStrategy.REPLACE) suspend fun setSettings(item: AppSettingsEntity)

    @Insert suspend fun insertSession(item: WorkSessionEntity): Long
    @Update suspend fun updateSession(item: WorkSessionEntity)
    @Query("SELECT * FROM sessions WHERE id = :id") suspend fun session(id: Long): WorkSessionEntity?
    @Query("SELECT * FROM sessions WHERE taskId = :taskId AND endedAt IS NULL ORDER BY startedAt DESC LIMIT 1")
    suspend fun openSession(taskId: Long): WorkSessionEntity?
    @Query("SELECT * FROM sessions WHERE taskId = :taskId ORDER BY startedAt DESC")
    fun sessions(taskId: Long): Flow<List<WorkSessionEntity>>
    @Query("SELECT * FROM sessions WHERE taskId = :taskId ORDER BY startedAt DESC")
    suspend fun sessionsForTask(taskId: Long): List<WorkSessionEntity>
    @Query("SELECT COUNT(*) FROM sessions WHERE taskId = :taskId")
    suspend fun sessionCountForTask(taskId: Long): Int
    @Query("UPDATE sessions SET taskId = :targetTaskId WHERE taskId = :sourceTaskId")
    suspend fun reassignSessions(sourceTaskId: Long, targetTaskId: Long)
    @Query("SELECT * FROM sessions ORDER BY startedAt DESC")
    fun sessionsFlow(): Flow<List<WorkSessionEntity>>
    @Query("SELECT * FROM sessions ORDER BY startedAt DESC")
    suspend fun allSessions(): List<WorkSessionEntity>
    @Query("DELETE FROM sessions WHERE id = :id") suspend fun deleteSession(id: Long)

    @Insert suspend fun insertInterval(item: TimeIntervalEntity): Long
    @Query("SELECT MAX(endedAt) FROM intervals WHERE sessionId = :sessionId")
    suspend fun lastIntervalEnd(sessionId: Long): Long?
    @Update suspend fun updateInterval(item: TimeIntervalEntity)
    @Query("SELECT * FROM intervals WHERE id = :id") suspend fun interval(id: Long): TimeIntervalEntity?
    @Query("SELECT * FROM intervals WHERE sessionId = :sessionId ORDER BY startedAt DESC")
    fun intervals(sessionId: Long): Flow<List<TimeIntervalEntity>>
    @Query("SELECT * FROM intervals WHERE sessionId = :sessionId ORDER BY startedAt ASC")
    suspend fun intervalsForSession(sessionId: Long): List<TimeIntervalEntity>
    @Query("SELECT * FROM intervals WHERE taskId = :taskId ORDER BY startedAt ASC")
    suspend fun intervalsForTask(taskId: Long): List<TimeIntervalEntity>
    @Query("UPDATE intervals SET taskId = :targetTaskId WHERE taskId = :sourceTaskId")
    suspend fun reassignIntervals(sourceTaskId: Long, targetTaskId: Long)
    @Query("DELETE FROM intervals WHERE sessionId = :sessionId")
    suspend fun deleteIntervalsForSession(sessionId: Long)
    @Query("SELECT * FROM intervals ORDER BY startedAt ASC") suspend fun allIntervals(): List<TimeIntervalEntity>
    @Query("SELECT * FROM intervals ORDER BY startedAt ASC") fun intervalsFlow(): Flow<List<TimeIntervalEntity>>
    @Query("DELETE FROM intervals WHERE id = :id") suspend fun deleteInterval(id: Long)
    @Query("SELECT COALESCE(SUM(durationMs), 0) FROM intervals WHERE taskId = :taskId")
    suspend fun taskMs(taskId: Long): Long
    @Query("SELECT COALESCE(SUM(durationMs), 0) FROM intervals WHERE sessionId = :sessionId")
    suspend fun sessionMs(sessionId: Long): Long
    @Query("SELECT taskId, COALESCE(SUM(durationMs), 0) AS totalMs FROM intervals GROUP BY taskId")
    fun totals(): Flow<List<TaskTotal>>

    @Query("SELECT * FROM projects ORDER BY name")
    fun projects(): Flow<List<ProjectEntity>>
    @Query("SELECT * FROM projects ORDER BY name") suspend fun allProjects(): List<ProjectEntity>
    @Insert suspend fun insertProject(item: ProjectEntity): Long
    @Query("SELECT * FROM labels ORDER BY name")
    fun labels(): Flow<List<LabelEntity>>
    @Query("SELECT * FROM labels ORDER BY name") suspend fun allLabels(): List<LabelEntity>
    @Insert suspend fun insertLabel(item: LabelEntity): Long
    @Insert(onConflict = OnConflictStrategy.IGNORE) suspend fun addLabel(item: TaskLabelEntity)
    @Query("SELECT * FROM task_labels") fun taskLabels(): Flow<List<TaskLabelEntity>>
    @Query("SELECT * FROM task_labels") suspend fun allTaskLabels(): List<TaskLabelEntity>
    @Query("SELECT labelId FROM task_labels WHERE taskId = :taskId") suspend fun labelIdsForTask(taskId: Long): List<Long>
    @Query("DELETE FROM task_labels WHERE taskId = :taskId AND labelId = :labelId")
    suspend fun removeLabel(taskId: Long, labelId: Long)
    @Query("SELECT * FROM projects WHERE id = :id") suspend fun project(id: Long): ProjectEntity?

    @Query("DELETE FROM task_labels") suspend fun clearTaskLabels()
    @Query("DELETE FROM intervals") suspend fun clearIntervals()
    @Query("DELETE FROM sessions") suspend fun clearSessions()
    @Query("DELETE FROM tasks") suspend fun clearTasks()
    @Query("DELETE FROM labels") suspend fun clearLabels()
    @Query("DELETE FROM projects") suspend fun clearProjects()
}

@Database(
    entities = [
        TaskEntity::class,
        ProjectEntity::class,
        LabelEntity::class,
        TaskLabelEntity::class,
        WorkSessionEntity::class,
        TimeIntervalEntity::class,
        TrackingEntity::class,
        ActiveTrackerEntity::class,
        AppSettingsEntity::class
    ],
    version = 3,
    exportSchema = false
)
abstract class TrackerDatabase : RoomDatabase() {
    abstract fun dao(): TrackerDao

    companion object {
        val MIGRATION_2_3 = object : Migration(2, 3) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE `app_settings` ADD COLUMN `themeId` TEXT NOT NULL DEFAULT 'CYAN'")
            }
        }

        val MIGRATION_1_2 = object : Migration(1, 2) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE `sessions` ADD COLUMN `workDayOverride` TEXT")
                db.execSQL("ALTER TABLE `sessions` ADD COLUMN `isManual` INTEGER NOT NULL DEFAULT 0")
                db.execSQL("ALTER TABLE `sessions` ADD COLUMN `hasTimeRange` INTEGER NOT NULL DEFAULT 1")
                db.execSQL(
                    """
                    UPDATE `sessions`
                    SET `notes` = (SELECT `description` FROM `tasks` WHERE `tasks`.`id` = `sessions`.`taskId`)
                    WHERE `notes` = ''
                      AND EXISTS (
                          SELECT 1 FROM `tasks`
                          WHERE `tasks`.`id` = `sessions`.`taskId` AND `description` != ''
                      )
                    """.trimIndent()
                )
                db.execSQL(
                    """
                    CREATE TABLE IF NOT EXISTS `active_trackers` (
                        `id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL,
                        `taskId` INTEGER NOT NULL,
                        `sessionId` INTEGER NOT NULL,
                        `running` INTEGER NOT NULL,
                        `startWallMs` INTEGER NOT NULL,
                        `startElapsedMs` INTEGER NOT NULL,
                        `startBootId` INTEGER NOT NULL,
                        `lastInteractedAt` INTEGER NOT NULL,
                        FOREIGN KEY(`taskId`) REFERENCES `tasks`(`id`) ON UPDATE NO ACTION ON DELETE CASCADE,
                        FOREIGN KEY(`sessionId`) REFERENCES `sessions`(`id`) ON UPDATE NO ACTION ON DELETE CASCADE
                    )
                    """.trimIndent()
                )
                db.execSQL("CREATE INDEX IF NOT EXISTS `index_active_trackers_taskId` ON `active_trackers` (`taskId`)")
                db.execSQL("CREATE UNIQUE INDEX IF NOT EXISTS `index_active_trackers_sessionId` ON `active_trackers` (`sessionId`)")
                db.execSQL(
                    """
                    INSERT INTO `active_trackers` (
                        `taskId`, `sessionId`, `running`, `startWallMs`, `startElapsedMs`, `startBootId`, `lastInteractedAt`
                    )
                    SELECT `taskId`, `sessionId`, `running`, `startWallMs`, `startElapsedMs`, `startBootId`, `startWallMs`
                    FROM `tracking`
                    WHERE `taskId` IS NOT NULL AND `sessionId` IS NOT NULL
                      AND EXISTS (SELECT 1 FROM `tasks` WHERE `tasks`.`id` = `tracking`.`taskId`)
                      AND EXISTS (SELECT 1 FROM `sessions` WHERE `sessions`.`id` = `tracking`.`sessionId`)
                    """.trimIndent()
                )
                db.execSQL(
                    """
                    CREATE TABLE IF NOT EXISTS `app_settings` (
                        `id` INTEGER PRIMARY KEY NOT NULL,
                        `dayCutoffHour` INTEGER NOT NULL,
                        `dayCutoffMinute` INTEGER NOT NULL
                    )
                    """.trimIndent()
                )
                db.execSQL(
                    "INSERT OR IGNORE INTO `app_settings` (`id`, `dayCutoffHour`, `dayCutoffMinute`) VALUES (1, 1, 0)"
                )
            }
        }
    }
}
