package com.ttapp.data

import android.content.Context
import android.net.Uri
import androidx.room.withTransaction
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject

/** Versioned, local-only, human-readable backup. Supports restoring both v1 and v2 formats. */
object BackupIO {
    suspend fun write(context: Context, repo: TrackerRepository, uri: Uri) =
        withContext(Dispatchers.IO) {
            val root = repo.db.withTransaction {
                val dao = repo.dao
                val snapshot = JSONObject().put("format", "TTApp").put("version", 2)
                val projects = dao.allProjects()
                val labels = dao.allLabels()
                val tasks = dao.allTasks()
                val sessions = dao.allSessions()
                val taskLabels = dao.allTaskLabels()
                val intervals = dao.allIntervals().toMutableList()
                val activeTrackers = dao.allActiveTrackers()
                val settings = dao.settings() ?: AppSettingsEntity()

                for (tracker in activeTrackers) {
                    if (tracker.running) {
                        val duration = repo.elapsed(tracker)
                        if (duration > 0) {
                            intervals.add(
                                TimeIntervalEntity(
                                    taskId = tracker.taskId,
                                    sessionId = tracker.sessionId,
                                    startedAt = tracker.startWallMs,
                                    endedAt = tracker.startWallMs + duration,
                                    durationMs = duration
                                )
                            )
                        }
                    }
                }

                fun array(values: List<JSONObject>): JSONArray =
                    JSONArray().apply { values.forEach { put(it) } }

                snapshot.put("projects", array(projects.map {
                    JSONObject().put("id", it.id).put("name", it.name).put("color", it.color)
                }))
                snapshot.put("labels", array(labels.map {
                    JSONObject().put("id", it.id).put("name", it.name).put("color", it.color)
                }))
                snapshot.put("tasks", array(tasks.map {
                    JSONObject()
                        .put("id", it.id).put("title", it.title).put("description", it.description)
                        .put("projectId", it.projectId).put("createdAt", it.createdAt)
                        .put("updatedAt", it.updatedAt)
                }))
                snapshot.put("taskLabels", array(taskLabels.map {
                    JSONObject().put("taskId", it.taskId).put("labelId", it.labelId)
                }))
                snapshot.put("sessions", array(sessions.map {
                    JSONObject()
                        .put("id", it.id).put("taskId", it.taskId).put("startedAt", it.startedAt)
                        .put("endedAt", it.endedAt).put("notes", it.notes)
                        .put("workDayOverride", it.workDayOverride)
                        .put("isManual", it.isManual)
                        .put("hasTimeRange", it.hasTimeRange)
                }))
                snapshot.put("intervals", array(intervals.map {
                    JSONObject()
                        .put("id", it.id).put("taskId", it.taskId).put("sessionId", it.sessionId)
                        .put("startedAt", it.startedAt).put("endedAt", it.endedAt)
                        .put("durationMs", it.durationMs).put("notes", it.notes)
                }))
                snapshot.put("activeTrackers", array(activeTrackers.map {
                    JSONObject()
                        .put("taskId", it.taskId)
                        .put("sessionId", it.sessionId)
                        .put("lastInteractedAt", it.lastInteractedAt)
                }))
                snapshot.put(
                    "settings",
                    JSONObject()
                        .put("dayCutoffHour", settings.dayCutoffHour)
                        .put("dayCutoffMinute", settings.dayCutoffMinute)
                        .put("themeId", settings.themeId)
                )
                // Legacy single-tracker keys for v1 compatibility inspection
                val primary = activeTrackers.firstOrNull()
                snapshot.put("pausedTaskId", primary?.taskId)
                snapshot.put("pausedSessionId", primary?.sessionId)
                snapshot
            }
            context.contentResolver.openOutputStream(uri)?.bufferedWriter()?.use {
                it.write(root.toString(2))
            } ?: error("Could not open backup destination")
        }

    suspend fun restore(context: Context, repo: TrackerRepository, uri: Uri) =
        withContext(Dispatchers.IO) {
            val data = context.contentResolver.openInputStream(uri)?.bufferedReader()?.use {
                it.readText()
            } ?: error("Could not open backup file")
            val root = JSONObject(data)
            val version = root.getInt("version")
            require(root.getString("format") == "TTApp" && (version == 1 || version == 2)) {
                "Not a supported TTApp backup"
            }

            fun items(key: String): List<JSONObject> {
                if (!root.has(key) || root.isNull(key)) return emptyList()
                val array = root.getJSONArray(key)
                return (0 until array.length()).map { array.getJSONObject(it) }
            }

            fun nullableLong(obj: JSONObject, key: String): Long? =
                if (obj.isNull(key) || !obj.has(key)) null else obj.getLong(key)

            fun nullableString(obj: JSONObject, key: String): String? =
                if (obj.isNull(key) || !obj.has(key)) null else obj.getString(key).takeIf { it.isNotBlank() }

            val projects = items("projects").map {
                ProjectEntity(it.getLong("id"), it.getString("name"), it.getString("color"))
            }
            val labels = items("labels").map {
                LabelEntity(it.getLong("id"), it.getString("name"), it.getString("color"))
            }
            val tasks = items("tasks").map {
                TaskEntity(
                    it.getLong("id"), it.getString("title"), it.optString("description", ""),
                    nullableLong(it, "projectId"), it.getLong("createdAt"), it.getLong("updatedAt")
                )
            }
            val links = items("taskLabels").map {
                TaskLabelEntity(it.getLong("taskId"), it.getLong("labelId"))
            }
            val tasksById = tasks.associateBy { it.id }
            val sessions = items("sessions").map {
                val taskId = it.getLong("taskId")
                val rawNotes = it.optString("notes", "")
                val migratedNotes = if (version == 1 && rawNotes.isBlank()) {
                    tasksById[taskId]?.description ?: ""
                } else rawNotes
                WorkSessionEntity(
                    id = it.getLong("id"),
                    taskId = taskId,
                    startedAt = it.getLong("startedAt"),
                    endedAt = nullableLong(it, "endedAt"),
                    notes = migratedNotes,
                    workDayOverride = nullableString(it, "workDayOverride"),
                    isManual = it.optBoolean("isManual", false),
                    hasTimeRange = it.optBoolean("hasTimeRange", true)
                )
            }
            val intervals = items("intervals").map {
                TimeIntervalEntity(
                    it.getLong("id"), it.getLong("taskId"), it.getLong("sessionId"),
                    it.getLong("startedAt"), it.getLong("endedAt"), it.getLong("durationMs"),
                    it.optString("notes", "")
                )
            }
            val taskIds = tasks.map { it.id }.toSet()
            val sessionsById = sessions.associateBy { it.id }
            require(sessions.all { it.taskId in taskIds })
            require(intervals.all {
                sessionsById[it.sessionId]?.taskId == it.taskId &&
                    it.durationMs >= 0 && it.endedAt >= it.startedAt
            })

            val restoredActiveTrackers = mutableListOf<ActiveTrackerEntity>()
            if (root.has("activeTrackers") && !root.isNull("activeTrackers")) {
                for (item in items("activeTrackers")) {
                    val tId = item.getLong("taskId")
                    val sId = item.getLong("sessionId")
                    if (tId in taskIds && sessionsById[sId]?.let { it.taskId == tId && it.endedAt == null } == true) {
                        restoredActiveTrackers.add(
                            ActiveTrackerEntity(
                                taskId = tId,
                                sessionId = sId,
                                running = false,
                                lastInteractedAt = item.optLong("lastInteractedAt", 0L)
                            )
                        )
                    }
                }
            } else {
                val pausedTask = nullableLong(root, "pausedTaskId")?.takeIf { it in taskIds }
                val pausedSession = nullableLong(root, "pausedSessionId")
                    ?.takeIf { sessionsById[it]?.let { s -> s.taskId == pausedTask && s.endedAt == null } == true }
                if (pausedTask != null && pausedSession != null) {
                    restoredActiveTrackers.add(
                        ActiveTrackerEntity(
                            taskId = pausedTask,
                            sessionId = pausedSession,
                            running = false
                        )
                    )
                }
            }

            val restoredSettings = if (root.has("settings") && !root.isNull("settings")) {
                val s = root.getJSONObject("settings")
                AppSettingsEntity(
                    id = 1,
                    dayCutoffHour = s.optInt("dayCutoffHour", 1).coerceIn(0, 12),
                    dayCutoffMinute = s.optInt("dayCutoffMinute", 0).coerceIn(0, 59),
                    themeId = s.optString("themeId", "CYAN").ifBlank { "CYAN" }
                )
            } else {
                AppSettingsEntity(id = 1, dayCutoffHour = 1, dayCutoffMinute = 0, themeId = "CYAN")
            }

            repo.db.withTransaction {
                val dao = repo.dao
                dao.clearActiveTrackers()
                dao.setTracking(TrackingEntity())
                dao.clearTaskLabels()
                dao.clearIntervals()
                dao.clearSessions()
                dao.clearTasks()
                dao.clearLabels()
                dao.clearProjects()
                projects.forEach { dao.insertProject(it) }
                labels.forEach { dao.insertLabel(it) }
                tasks.forEach { dao.insertTask(it) }
                links.forEach { dao.addLabel(it) }
                sessions.forEach { dao.insertSession(it) }
                intervals.forEach { dao.insertInterval(it) }
                restoredActiveTrackers.forEach { dao.insertActiveTracker(it) }
                val primary = restoredActiveTrackers.firstOrNull()
                if (primary != null) {
                    dao.setTracking(
                        TrackingEntity(
                            taskId = primary.taskId,
                            sessionId = primary.sessionId,
                            running = false
                        )
                    )
                }
                dao.setSettings(restoredSettings)
            }
        }
}
