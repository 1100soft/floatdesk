package dev.floatdesk.client.workspace

import android.util.Log
import java.io.File
import java.io.IOException
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.StandardCopyOption
import org.json.JSONArray
import org.json.JSONException
import org.json.JSONObject

private const val LogTag = "Floatdesk"

/** Undo history length, counting the entry being added. */
private const val MaxHistoryEntries = 40

/**
 * Loads and saves the workspace file, its undo history and the three layout slots.
 *
 * The files live beside each other: `workspace.json`, `layout-history.json`, `saved-layouts.json`
 * and `room-origin.json`. `MainActivity` creates one store and the client keeps the loaded
 * [WorkspaceFile] in Compose state, calling back here after each edit. Every method takes the same
 * lock and may be called from any thread, although all current callers use the main thread.
 *
 * Only authored placement is saved, relative to the origin frame. Where the origin is in the room
 * is kept apart from it, in a file that may be lost. No method throws for a damaged file or a
 * failed write.
 */
internal class WorkspaceStore(private val file: File) {
    private val lock = Any()

    /**
     * The latest reliable head pose in desk space, held here for the running session only and never
     * written to disk. `WorkspaceTrackingPlacement` sets it on every reliable frame.
     *
     * Three places read it: Reset, when no viewer pose has been published for the frame; the focus
     * reply effect, to frame the focused region; and [monitorPlaced], to keep the desktop at its
     * fixed viewing distance outside layout mode.
     */
    @Volatile var viewerReference: Pose? = null

    /** Desk-space units per meter that belong to [viewerReference]. */
    @Volatile var viewerUnitsPerMeter: Float = 1f

    /**
     * Files whose current contents this version could not use. They are copied beside the original
     * before the first write replaces them.
     */
    private val archiveBeforeWrite = mutableSetOf<File>()
    private var workspaceChecked = false

    private val historyFile = File(file.parentFile, "layout-history.json")
    private var history = JSONObject().put("entries", JSONArray()).put("index", -1)
    private var historyLoaded = false

    private fun ensureHistory() {
        if (!historyLoaded) {
            history = readHistory()
            historyLoaded = true
        }
    }

    private val roomFile = File(file.parentFile, "room-origin.json")

    private val savedLayoutsFile = File(file.parentFile, "saved-layouts.json")
    private var savedLayouts = JSONObject()
    private var slotsLoaded = false

    private fun ensureSlots() {
        if (!slotsLoaded) {
            savedLayouts = readLayoutFile(savedLayoutsFile)
            slotsLoaded = true
        }
    }

    /**
     * Read the saved workspace, placed around the default seat until tracking seats it.
     *
     * A damaged row or field costs only itself. A file that cannot be read at all gives the default
     * workspace, and its contents are archived before the next save.
     */
    fun load(): WorkspaceFile =
        synchronized(lock) {
            val json = readWorkspace() ?: return WorkspaceFile()
            restore(json)
        }

    /** Parse the existing workspace once before any replacement, even if save precedes load. */
    private fun readWorkspace(): JSONObject? {
        workspaceChecked = true
        if (!file.exists()) return null
        return try {
            JSONObject(file.readText())
        } catch (error: IOException) {
            markUnreadableWorkspace(error)
            null
        } catch (error: JSONException) {
            markUnreadableWorkspace(error)
            null
        }
    }

    private fun markUnreadableWorkspace(error: Exception) {
        Log.w(LogTag, "Could not read ${file.name}; it is kept as an archive", error)
        archiveBeforeWrite += file
    }

    /** Decode [json], apply the repairs that need layout history, and rewrite an outdated file. */
    private fun restore(json: JSONObject): WorkspaceFile {
        val saved = readSavedWorkspace(json)
        ensureHistory()
        val beforeFocus =
            if (saved.workspace.hasSavedFocus())
                historyLayout(0)?.let { decodeLayoutSnapshot(it, saved.workspace) }
            else null
        var workspace =
            if (beforeFocus != null) saved.workspace.withDesktopFrom(beforeFocus)
            else saved.workspace
        val wrongResize =
            attempt("checking desktop size history", false) { isWrongDesktopResize(workspace) }
        if (wrongResize) {
            val repaired =
                historyLayout(-1)
                    ?.let { decodeLayoutSnapshot(it, workspace) }
                    ?.let(workspace::withDesktopSizesFrom)
            if (repaired != null) {
                workspace = repaired
                recordLayout(workspace, "repair desktop size reset")
            }
        }
        val desktopRepaired = beforeFocus != null || wrongResize
        if (saved.outdated || desktopRepaired)
            attempt("rewrite of ${file.name}", Unit) {
                val current = encodeWorkspace(workspace)
                // Keep the exact records when nothing moved, so loading adds no rounding.
                if (!desktopRepaired) current.put("layout_records", saved.records.toJson())
                for (key in current.keys()) json.put(key, current.get(key))
                LegacyPlacementKeys.forEach(json::remove)
                write(file, json)
            }
        return workspace
    }

    /** The layout [offset] steps from the current history entry, or null when there is none. */
    private fun historyLayout(offset: Int): JSONObject? =
        history
            .getJSONArray("entries")
            .optJSONObject(history.getInt("index") + offset)
            ?.optJSONObject("layout")

    /**
     * Whether the current layout is the direct result of the first "reset desktop size" action.
     * That action replaced the authored size with a fresh fit to the view. Later edits are left
     * alone.
     */
    private fun isWrongDesktopResize(workspace: WorkspaceFile): Boolean {
        val latest = history.getJSONArray("entries").optJSONObject(history.getInt("index"))
        val layout = latest?.optJSONObject("layout") ?: return false
        return latest.optString("action") == "reset desktop size" &&
            sameLayoutSnapshot(layout, encodeLayoutSnapshot(workspace))
    }

    /**
     * Read the layout history, dropping entries without a layout. The result always has an
     * `entries` array of objects and an `index` that is -1 or points into it.
     */
    private fun readHistory(): JSONObject {
        val saved = readLayoutFile(historyFile)
        val entries = saved.optJSONArray("entries")
        if (entries == null && saved.has("entries")) archiveLayoutFile(historyFile)
        val usable = JSONArray()
        var index = -1
        if (entries != null) {
            val savedIndex =
                saved.optInt("index", -1).takeIf { it in 0 until entries.length() } ?: -1
            for (i in 0 until entries.length()) {
                val entry = entries.optJSONObject(i) ?: continue
                if (entry.optJSONObject("layout") == null) continue
                usable.put(entry)
                if (i <= savedIndex) index = usable.length() - 1
            }
        }
        return saved.put("entries", usable).put("index", index)
    }

    /** Read a history or slot file. Anything but schema 2 starts empty and is archived. */
    private fun readLayoutFile(source: File): JSONObject {
        if (source.exists()) {
            val existing = attempt("reading ${source.name}", null) { JSONObject(source.readText()) }
            if (existing?.optInt("schema_version", 1) == 2) return existing
            archiveLayoutFile(source)
        }
        return JSONObject().put("schema_version", 2)
    }

    /** Preserve the original immediate archive behavior for unusable history and slots. */
    private fun archiveLayoutFile(source: File) {
        archiveBeforeWrite += source
        attempt("archiving ${source.name}", Unit) {
            Files.move(source.toPath(), freeArchive(source))
            archiveBeforeWrite -= source
        }
    }

    /** Where the layout was in the room when the app last ran, or null. */
    fun loadRoomPlacement(): RoomPlacement? =
        attempt("reading ${roomFile.name}", null) {
            if (!roomFile.exists()) return@attempt null
            val json = JSONObject(roomFile.readText())
            val numbers = json.getJSONArray("origin")
            val origin = FloatArray(7) { numbers.getDouble(it).toFloat() }
            RoomPlacement(
                Pose(origin.copyOfRange(0, 3), origin.copyOfRange(3, 7)),
                RoomClock(json.getLong("elapsed_ms"), json.getLong("booted_at_ms")),
            )
        }

    fun saveRoomPlacement(place: RoomPlacement): Unit =
        attempt("saving ${roomFile.name}", Unit) {
            val origin = place.origin.position.toList() + place.origin.rotation.toList()
            write(
                roomFile,
                JSONObject()
                    .put("origin", JSONArray(origin))
                    .put("elapsed_ms", place.clock.elapsed)
                    .put("booted_at_ms", place.clock.bootedAt),
            )
        }

    fun layoutPreviews(): List<FloatArray?> =
        synchronized(lock) {
            ensureSlots()
            (0 until 3).map { slot ->
                savedLayouts.optJSONObject(slot.toString())?.optJSONArray("map")?.let { values ->
                    FloatArray(values.length()) { values.optDouble(it).toFloat() }
                        .takeIf { preview -> preview.all { it.isFinite() } }
                }
            }
        }

    fun saveLayoutSlot(slot: Int, workspace: WorkspaceFile, preview: FloatArray): Unit =
        attempt("saving layout ${slot + 1}", Unit) {
            if (workspace.layouts[workspace.activeLayout].isNullOrEmpty()) return
            ensureSlots()
            val next =
                JSONObject(savedLayouts.toString(2))
                    .put(
                        slot.toString(),
                        JSONObject()
                            .put("layout", encodeLayoutSnapshot(workspace))
                            .put("map", JSONArray(preview.toList())),
                    )
            write(savedLayoutsFile, next)
            savedLayouts = next
        }

    fun restoreLayoutSlot(slot: Int, workspace: WorkspaceFile): WorkspaceFile? =
        attempt("restoring layout ${slot + 1}", null) {
            ensureSlots()
            val saved =
                savedLayouts.optJSONObject(slot.toString())?.optJSONObject("layout") ?: return null
            val restored = decodeLayoutSnapshot(saved, workspace) ?: return null
            recordLayout(workspace, "before restoring saved layout ${slot+1}")
            recordLayout(restored, "restore saved layout ${slot+1}")
            restored
        }

    /** Write [workspace]. A failure is logged and leaves the previous file in place. */
    fun save(workspace: WorkspaceFile) =
        attempt("saving ${file.name}", Unit) { write(file, encodeWorkspace(workspace)) }

    /** Save [workspace] and add it to the undo history, unless it matches the current entry. */
    fun recordLayout(workspace: WorkspaceFile, reason: String): Unit =
        attempt("recording layout", Unit) {
            ensureHistory()
            val state = workspace.withoutDesktopFocus()
            appendHistory(state, reason)
        }

    /** Returns false when [state] already is the current entry. Drops any redo entries. */
    private fun appendHistory(state: WorkspaceFile, reason: String): Boolean {
        val snapshot = encodeLayoutSnapshot(state)
        val current = historyLayout(0)
        if (current != null && sameLayoutSnapshot(current, snapshot)) return false
        val entries = history.getJSONArray("entries")
        val index = history.getInt("index")
        val next = JSONArray()
        for (i in maxOf(0, index - (MaxHistoryEntries - 2))..index) next.put(
            entries.getJSONObject(i)
        )
        next.put(
            JSONObject()
                .put("time_ms", System.currentTimeMillis())
                .put("action", reason)
                .put("layout", snapshot)
        )
        // Commit the workspace first: a failed history write must not discard the authored edit.
        // If the workspace write fails, the history cursor remains available for retry.
        write(file, encodeWorkspace(state))
        updateHistory(next, next.length() - 1, reason)
        return true
    }

    fun hasLayoutHistory(): Boolean =
        synchronized(lock) {
            ensureHistory()
            history.getJSONArray("entries").length() > 0
        }

    fun hasPlacementChange(workspace: WorkspaceFile): Boolean =
        attempt("comparing layouts", true) {
            ensureHistory()
            val current = historyLayout(0) ?: return true
            !sameLayoutSnapshot(current, encodeLayoutSnapshot(workspace))
        }

    fun stepLayout(workspace: WorkspaceFile, delta: Int): WorkspaceFile? =
        attempt("stepping through layout history", null) {
            ensureHistory()
            val entries = history.getJSONArray("entries")
            val currentIndex = history.getInt("index")
            val current = historyLayout(0)
            if (
                delta < 0 &&
                    current != null &&
                    !sameLayoutSnapshot(current, encodeLayoutSnapshot(workspace))
            ) {
                if (!appendHistory(workspace.withoutDesktopFocus(), "before undo")) return null
                return stepLayout(workspace, delta)
            }
            if (delta == 0) return null
            var index = currentIndex + delta
            var entry = entries.optJSONObject(index) ?: return null
            while (
                decodeLayoutSnapshot(entry.getJSONObject("layout"), workspace) == null ||
                    (current != null && sameLayoutSnapshot(current, entry.getJSONObject("layout")))
            ) {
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
            attempt("saving history cursor", Unit) {
                updateHistory(entries, index, if (delta < 0) "undo" else "redo")
            }
            restored
        }

    private fun updateHistory(entries: JSONArray, index: Int, reason: String) {
        val next = JSONObject(history.toString(2)).put("entries", entries).put("index", index)
        write(historyFile, next)
        history = next
        val snapshot = entries.getJSONObject(index).getJSONObject("layout")
        Log.i(
            LogTag,
            "layout action=$reason step=${index + 1}/${entries.length()} state=$snapshot",
        )
    }

    /**
     * Run one operation under the store's lock. Callers include the gesture loop, so a full disk or
     * a value JSON cannot hold is logged and gives [fallback] instead of an exception.
     */
    private inline fun <T> attempt(operation: String, fallback: T, block: () -> T): T =
        synchronized(lock) {
            try {
                block()
            } catch (error: IOException) {
                Log.w(LogTag, "Workspace store failed: $operation", error)
                fallback
            } catch (error: JSONException) {
                Log.w(LogTag, "Workspace store failed: $operation", error)
                fallback
            }
        }

    /** Replace [destination] atomically, so a failure at any point leaves the previous file. */
    private fun write(destination: File, json: JSONObject) {
        val text = json.toString(2)
        if (destination == file && !workspaceChecked) readWorkspace()
        destination.parentFile?.mkdirs()
        if (destination in archiveBeforeWrite) {
            if (destination.exists()) {
                if (!destination.isFile)
                    throw IOException("Cannot archive ${destination.name}: not a file")
                Files.copy(destination.toPath(), freeArchive(destination))
            }
            archiveBeforeWrite -= destination
        }
        val temporary = File(destination.parentFile, destination.name + ".tmp")
        temporary.writeText(text)
        Files.move(
            temporary.toPath(),
            destination.toPath(),
            StandardCopyOption.REPLACE_EXISTING,
            StandardCopyOption.ATOMIC_MOVE,
        )
    }

    /** The first unused name of `workspace.v1.json`, `workspace.v1.1.json` and so on. */
    private fun freeArchive(source: File): Path {
        val stem = source.nameWithoutExtension
        return generateSequence(0) { it + 1 }
            .map { if (it == 0) "$stem.v1.json" else "$stem.v1.$it.json" }
            .map { File(source.parentFile, it) }
            .first { !it.exists() }
            .toPath()
    }
}
