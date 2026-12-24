package dev.floatdesk.client.workspace

import java.io.File
import org.json.JSONArray
import org.json.JSONObject

internal class WorkspaceStore(private val file: File) {
    private val lock = Any()
    @Volatile var viewerReference: Pose? = null
    @Volatile var viewerUnitsPerMeter: Float = 1f

    fun load(): WorkspaceFile =
        synchronized(lock) {
            if (!file.exists()) return WorkspaceFile()
            return runCatching {
                val json = JSONObject(file.readText())
                val workspace = decodeWorkspace(json)
                val saved =
                    json.optJSONObject("layout_records")?.let {
                        runCatching { decodeLayoutRecords(it) }.getOrNull()
                    }
                val records = saved ?: workspace.toLayoutRecords()
                val legacyKeys =
                    listOf(
                        "layout_origin",
                        "viewer_reference",
                        "viewer_units_per_meter",
                        "anchor_uuid",
                        "support_basis",
                        "cursor_map_reference",
                    )
                val legacy = json.optInt("schema_version", 1) < 2 || legacyKeys.any(json::has)
                val basis =
                    if (legacy) workspace.inOriginFrame()
                    else workspace.copy(layoutOrigin = Pose(), referenceUnitsPerMeter = 1f)
                val local = basis.withLayoutRecords(records)
                val provisional = local.seatOrigin(Pose(), 1f, 1f)
                val loaded =
                    provisional.copy(
                        schemaVersion = 2,
                        cursorMapReference = provisional.workspaceSeat(1f),
                    )
                val focused =
                    loaded.layouts[loaded.activeLayout]?.firstOrNull()?.let {
                        it.viewCenterU != .5f || it.viewCenterV != .5f
                    } == true
                val prior =
                    if (focused)
                        history
                            .getJSONArray("entries")
                            .optJSONObject(history.optInt("index", -1))
                            ?.optJSONObject("layout")
                            ?.let { decodeLayoutSnapshot(it, loaded) }
                    else null
                var authored = if (prior != null) loaded.withDesktopFrom(prior) else loaded
                // The first reference-size action incorrectly replaced the authored
                // footprint with a fresh view fit. Recover only that exact history
                // entry, preserving subsequent explicit layout edits.
                val entries = history.getJSONArray("entries")
                val index = history.optInt("index", -1)
                val latest = entries.optJSONObject(index)
                val snapshot = latest?.optJSONObject("layout")
                val previous = entries.optJSONObject(index - 1)?.optJSONObject("layout")
                val badReset =
                    latest?.optString("action") == "reset desktop size" &&
                        snapshot != null &&
                        sameLayoutSnapshot(snapshot, encodeLayoutSnapshot(authored))
                if (badReset && previous != null) {
                    val old = decodeLayoutSnapshot(previous, authored)
                    val before =
                        old?.layouts?.get(authored.activeLayout).orEmpty().associateBy {
                            it.logicalMonitorUuid
                        }
                    val rows =
                        authored.layouts[authored.activeLayout]
                            .orEmpty()
                            .map { screen ->
                                before[screen.logicalMonitorUuid]?.let {
                                    screen.copy(
                                        physicalWidthM = it.physicalWidthM,
                                        physicalHeightM = it.physicalHeightM,
                                    )
                                } ?: screen
                            }
                            .toMutableList()
                    if (rows.isNotEmpty() && before.isNotEmpty()) {
                        authored =
                            authored.copy(
                                layouts =
                                    authored.layouts.toMutableMap().also {
                                        it[authored.activeLayout] = rows
                                    }
                            )
                        recordLayout(authored, "repair desktop size reset")
                    }
                }
                if (saved == null || legacy || prior != null || badReset) {
                    runCatching {
                        val normalized =
                            encodeWorkspace(authored).also {
                                if (prior == null && !badReset)
                                    it.put("layout_records", records.toJson())
                            }
                        for (key in normalized.keys()) json.put(key, normalized.get(key))
                        legacyKeys.forEach(json::remove)
                        write(file, json)
                    }
                }
                authored
            }
                .getOrElse { WorkspaceFile() }
        }

    private val historyFile = File(file.parentFile, "layout-history.json")
    private val history by lazy {
        readLayoutFile(historyFile).also {
            if (!it.has("entries")) it.put("entries", JSONArray()).put("index", -1)
        }
    }
    private val savedLayoutsFile = File(file.parentFile, "saved-layouts.json")
    private val savedLayouts by lazy { readLayoutFile(savedLayoutsFile) }

    private fun readLayoutFile(source: File): JSONObject {
        if (source.exists()) {
            val existing = runCatching { JSONObject(source.readText()) }.getOrNull()
            if (existing?.optInt("schema_version", 1) == 2) return existing
            val stem = source.nameWithoutExtension
            val archive =
                generateSequence(0) { it + 1 }
                    .map { suffix ->
                        File(
                            source.parentFile,
                            if (suffix == 0) "$stem.v1.json" else "$stem.v1.$suffix.json",
                        )
                    }
                    .first { !it.exists() }
            java.nio.file.Files.move(source.toPath(), archive.toPath())
        }
        return JSONObject().put("schema_version", 2)
    }

    fun layoutPreviews(): List<FloatArray?> =
        synchronized(lock) {
            (0 until 3).map { slot ->
                savedLayouts.optJSONObject(slot.toString())?.optJSONArray("map")?.let { values ->
                    FloatArray(values.length()) { values.optDouble(it).toFloat() }
                }
            }
        }

    fun saveLayoutSlot(slot: Int, workspace: WorkspaceFile, preview: FloatArray) =
        synchronized(lock) {
            if (workspace.layouts[workspace.activeLayout].isNullOrEmpty()) return
            savedLayouts.put(
                slot.toString(),
                JSONObject()
                    .put("layout", encodeLayoutSnapshot(workspace))
                    .put("map", JSONArray(preview.toList())),
            )
            write(savedLayoutsFile, savedLayouts)
        }

    fun restoreLayoutSlot(slot: Int, workspace: WorkspaceFile): WorkspaceFile? =
        synchronized(lock) {
            val saved =
                savedLayouts.optJSONObject(slot.toString())?.optJSONObject("layout") ?: return null
            val restored = decodeLayoutSnapshot(saved, workspace) ?: return null
            recordLayout(workspace, "before restoring saved layout ${slot+1}")
            recordLayout(restored, "restore saved layout ${slot+1}")
            restored
        }

    fun save(workspace: WorkspaceFile) =
        synchronized(lock) {
            write(file, encodeWorkspace(workspace))
        }

    fun recordLayout(workspace: WorkspaceFile, reason: String) =
        synchronized(lock) {
            val state = workspace.withoutDesktopFocus()
            val snapshot = encodeLayoutSnapshot(state)
            val entries = history.getJSONArray("entries")
            val index = history.getInt("index")
            val current = entries.optJSONObject(index)?.getJSONObject("layout")
            if (current != null && sameLayoutSnapshot(current, snapshot)) return
            val next = JSONArray()
            for (i in maxOf(0, index - 38)..index) next.put(entries.getJSONObject(i))
            next.put(
                JSONObject()
                    .put("time_ms", System.currentTimeMillis())
                    .put("action", reason)
                    .put("layout", snapshot)
            )
            updateHistory(next, next.length() - 1, reason)
            write(file, encodeWorkspace(state))
        }

    fun hasLayoutHistory(): Boolean =
        synchronized(lock) {
            history.getJSONArray("entries").length() > 0
        }

    fun hasPlacementChange(workspace: WorkspaceFile): Boolean =
        synchronized(lock) {
            val current =
                history
                    .getJSONArray("entries")
                    .optJSONObject(history.getInt("index"))
                    ?.getJSONObject("layout") ?: return true
            !sameLayoutSnapshot(current, encodeLayoutSnapshot(workspace))
        }

    fun stepLayout(workspace: WorkspaceFile, delta: Int): WorkspaceFile? =
        synchronized(lock) {
            val entries = history.getJSONArray("entries")
            val currentIndex = history.getInt("index")
            val current = entries.optJSONObject(currentIndex)?.optJSONObject("layout")
            if (
                delta < 0 &&
                    current != null &&
                    !sameLayoutSnapshot(current, encodeLayoutSnapshot(workspace))
            ) {
                recordLayout(workspace, "before undo")
                return stepLayout(workspace, delta)
            }
            if (delta == 0) return null
            var index = currentIndex + delta
            var entry = entries.optJSONObject(index) ?: return null
            while (current != null && sameLayoutSnapshot(current, entry.getJSONObject("layout"))) {
                index += delta
                entry = entries.optJSONObject(index) ?: return null
            }
            val snapshot =
                decodeLayoutSnapshot(entry.getJSONObject("layout"), workspace) ?: return null
            val units = workspace.referenceUnitsPerMeter ?: 1f
            val currentSeat = workspace.workspaceSeat(units)
            val restored =
                if (currentSeat != null && workspace.layoutSeat != snapshot.layoutSeat)
                    snapshot.seatOrigin(currentSeat, units, units)
                else snapshot
            write(file, encodeWorkspace(restored))
            updateHistory(entries, index, if (delta < 0) "undo" else "redo")
            restored
        }

    private fun updateHistory(entries: JSONArray, index: Int, reason: String) {
        history.put("entries", entries).put("index", index)
        write(historyFile, history)
        val snapshot = entries.getJSONObject(index).getJSONObject("layout")
        android.util.Log.i(
            "Floatdesk",
            "layout action=$reason step=${index + 1}/${entries.length()} state=$snapshot",
        )
    }

    private fun write(destination: File, json: JSONObject) {
        destination.parentFile?.mkdirs()
        val temporary = File(destination.parentFile, destination.name + ".tmp")
        temporary.writeText(json.toString(2))
        java.nio.file.Files.move(
            temporary.toPath(),
            destination.toPath(),
            java.nio.file.StandardCopyOption.REPLACE_EXISTING,
            java.nio.file.StandardCopyOption.ATOMIC_MOVE,
        )
    }
}
