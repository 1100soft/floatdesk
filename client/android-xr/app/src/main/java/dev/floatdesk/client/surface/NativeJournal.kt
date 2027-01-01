package dev.floatdesk.client.surface

/** Video surfaces of this process. Retired ones were given up without being destroyed. */
internal data class NativeVideoCounts(val live: Int, val retired: Int, val released: Int)

/**
 * Identity of the native object an operation touches. Slot keys, X11 IDs and surface generations
 * stay separate.
 */
internal data class NativeTag(
    val pane: String,
    val owner: Long = 0L,
    val child: Long = 0L,
    val generation: Int = 0,
    val curved: Boolean = false,
)

/**
 * Records every native SceneCore create, shape, size, visibility, producer, collider and release
 * operation before it runs. A SplitEngine abort kills the process on a render worker, so only lines
 * already handed to logcat survive it. Platform-free: the activity installs the logcat sink,
 * process ID and uptime clock.
 */
internal object NativeJournal {
    const val Tag = "FloatdeskNative"
    const val Capacity = 512
    const val SummaryIntervalMs = 1000L
    const val LatestShapes = 8
    @Volatile private var sink: (String) -> Unit = {}
    @Volatile private var clock: () -> Long = { System.nanoTime() / 1_000_000L }
    @Volatile private var pid = 0
    /** Uptime of the last native object that was created, which [RendererCheck] watches closely. */
    @Volatile
    var createdAt: Long? = null
        private set

    private val ring = ArrayDeque<String>(Capacity)
    // Keyed by pane slot, not generation, so the maps stay bounded by the number of slots.
    private val shapes = HashMap<String, String>()
    private val visibility = HashMap<String, String>()
    private val repeats = LinkedHashMap<String, Int>()
    private var summaryAt = Long.MIN_VALUE
    private val latestShapes = ArrayDeque<String>(LatestShapes)

    /** Connect the journal to the log. [clock] gives milliseconds since boot. */
    fun install(pid: Int, clock: () -> Long, sink: (String) -> Unit) {
        this.pid = pid
        this.clock = clock
        this.sink = sink
    }

    /**
     * Write a line before the native call it describes, because a crash in that call leaves no
     * later one.
     */
    fun record(tag: NativeTag, operation: String, detail: String = "") {
        if (operation == "create") createdAt = clock()
        append(
            "${prefix()} pane=${tag.pane} owner=${tag.owner} child=${tag.child} gen=${tag.generation} mode=${if(tag.curved)"curved" else "flat"} op=$operation" +
                if (detail.isEmpty()) "" else " $detail"
        )
    }

    /** Record [operation], then run [block], which must contain the native call. */
    inline fun <T> native(
        tag: NativeTag,
        operation: String,
        detail: String = "",
        block: () -> T,
    ): T {
        record(tag, operation, detail)
        return block()
    }

    /**
     * The call always runs. Only a change from the last recorded state of [target] is logged,
     * because callers repeat it per frame.
     */
    inline fun <T> enabled(tag: NativeTag, target: String, value: Boolean, block: () -> T): T {
        noteEnabled(tag, target, value)
        return block()
    }

    /** Record that [target] is about to be shown or hidden, if that is a change. */
    fun noteEnabled(tag: NativeTag, target: String, value: Boolean) {
        val state = "${tag.generation}:$value"
        if (synchronized(this) { visibility.put("${tag.pane}#$target", state) != state })
            record(tag, "enabled", "target=$target value=$value")
    }

    /**
     * Full lines only when a surface's generation, shape kind or vertex count changes; otherwise a
     * count summary at most once per interval.
     */
    fun shape(tag: NativeTag, kind: String, vertices: Int, detail: () -> String = { "" }) {
        val signature = "${tag.generation}:$kind:$vertices"
        val summary =
            synchronized(this) {
                if (latestShapes.size == LatestShapes) latestShapes.removeFirst()
                latestShapes.addLast("t=${clock()} ${tag.pane} $signature")
                if (shapes.put(tag.pane, signature) != signature) null
                else {
                    repeats[tag.pane] = (repeats[tag.pane] ?: 0) + 1
                    val now = clock()
                    if (summaryAt != Long.MIN_VALUE && now - summaryAt < SummaryIntervalMs) return
                    summaryAt = now
                    repeats.entries
                        .joinToString(",") { "${it.key}=${it.value}" }
                        .also { repeats.clear() }
                }
            }
        if (summary == null) {
            val extra = detail()
            record(
                tag,
                "shape",
                "kind=$kind vertices=$vertices" + if (extra.isEmpty()) "" else " $extra",
            )
        } else append("${prefix()} op=shape-summary counts=$summary")
    }

    /**
     * The last [LatestShapes] shapes with their times, oldest first, as `pane generation:kind:
     * vertices`. It includes the repeated ones, which [shape] only counts.
     */
    fun latestShapes(): List<String> = synchronized(this) { latestShapes.toList() }

    private var liveVideoSurfaces = 0
    private var retiredVideoSurfaces = 0
    private var releasedVideoSurfaces = 0

    /**
     * Count a new video surface. Call the result once when it is given up: with true if the native
     * object had to be kept alive, with false if it was destroyed.
     */
    @Synchronized
    fun videoAllocated(tag: NativeTag): (retained: Boolean) -> Unit {
        liveVideoSurfaces++
        recordVideoCounts(tag, "allocated")
        var counted = true
        return { retained ->
            synchronized(this) {
                if (counted) {
                    counted = false
                    liveVideoSurfaces--
                    if (retained) retiredVideoSurfaces++ else releasedVideoSurfaces++
                    recordVideoCounts(tag, if (retained) "retained" else "released")
                }
            }
        }
    }

    /** The counts for the diagnostics panel. */
    @Synchronized
    fun videoCounts() =
        NativeVideoCounts(liveVideoSurfaces, retiredVideoSurfaces, releasedVideoSurfaces)

    private fun recordVideoCounts(tag: NativeTag, transition: String) {
        record(
            tag,
            "video-counts",
            "transition=$transition live=$liveVideoSurfaces retired=$retiredVideoSurfaces released=$releasedVideoSurfaces",
        )
    }

    /** The last [Capacity] lines, oldest first. */
    fun recent(): List<String> = synchronized(this) { ring.toList() }

    private fun prefix() = "t=${clock()} pid=$pid thread=${Thread.currentThread().name}"

    private fun append(line: String) {
        synchronized(this) {
            if (ring.size == Capacity) ring.removeFirst()
            ring.addLast(line)
        }
        sink(line)
    }
}
