package dev.lattice.edge.avatar

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.intOrNull

/**
 * Where each pose's frames sit in a sprite sheet (docs/atlas/avatar-atlas.v1.schema.json).
 *
 * A sheet is a grid of [cellW] x [cellH] cells starting at ([originX], [originY]) with [gutterX] /
 * [gutterY] px between cells, so a sheet with divider lines or a margin still maps exactly. Each pose
 * lists its frames as grid cells in play order; a pose may reuse another's cells. [portrait] is the
 * square crop, in cell coordinates, that the round bubble shows.
 *
 * [CANDY] is the built-in layout (the Candy Cockpit workbench sheet, 1152 x 2304, one row per pose)
 * and needs no layout file.
 */
data class AtlasLayout(
    val name: String,
    val width: Int,
    val height: Int,
    val cellW: Int,
    val cellH: Int,
    val originX: Int = 0,
    val originY: Int = 0,
    val gutterX: Int = 0,
    val gutterY: Int = 0,
    val portrait: Portrait,
    val poses: Map<AvatarPose, PoseFrames>,
    /** 1 for avatar-atlas@1 files (and [CANDY]), 2 for avatar-atlas@2 files. */
    val version: Int = 1,
    /** Default crossfade in ms for poses that do not set their own (version 2 only). */
    val crossfadeMs: Int = 0,
    val source: Source? = null,
) {
    data class Portrait(val x: Int, val y: Int, val size: Int)

    /**
     * Cells as (column, row) in play order. [fps] null keeps the pose's own speed. The rest is
     * avatar-atlas@2 only: [durationsMs] (one per frame, overrides [fps]), [loopMode], [easing],
     * [substeps] and [crossfadeMs]; null or default means the version 1 behaviour.
     */
    data class PoseFrames(
        val cells: List<Pair<Int, Int>>,
        val fps: Int? = null,
        val durationsMs: List<Int>? = null,
        val loopMode: LoopMode = LoopMode.LOOP,
        val easing: Easing = Easing.LINEAR,
        val substeps: Int = 0,
        val crossfadeMs: Int? = null,
    )

    /** Optional provenance of an imported layout (version 2): who made it and a SHA-256 of the sheet. Never a prompt or a link. */
    data class Source(val generator: String?, val sha256: String?)

    sealed interface Parsed {
        data class Ok(val layout: AtlasLayout) : Parsed
        data class Invalid(val reason: String) : Parsed
    }

    /** True when an image of [w] x [h] px is the sheet this layout describes. */
    fun accepts(w: Int, h: Int): Boolean = w == width && h == height

    /** Frames for [pose]; a pose the layout leaves out plays the idle frames. */
    fun framesOf(pose: AvatarPose): PoseFrames = poses[pose] ?: poses.getValue(AvatarPose.IDLE)

    fun frameCount(pose: AvatarPose): Int = framesOf(pose).cells.size

    fun fps(pose: AvatarPose): Int = framesOf(pose).fps ?: pose.fps

    /**
     * Timing of [pose]. A version 1 pose is [AvatarMotion.legacy] (same frames as before, hard cut);
     * a version 2 pose reads its own durations, loop mode, easing, substeps and crossfade.
     */
    fun motion(pose: AvatarPose): PoseMotion = motions.getValue(pose)

    /** Built once per layout, so the frame clock does not allocate on every tick. */
    private val motions: Map<AvatarPose, PoseMotion> by lazy {
        AvatarPose.entries.associateWith { buildMotion(it) }
    }

    private fun buildMotion(pose: AvatarPose): PoseMotion {
        val pf = framesOf(pose)
        if (version == 1) return AvatarMotion.legacy(pf.cells.size, fps(pose))
        return PoseMotion(
            frames = pf.cells.size,
            fps = if (pf.durationsMs == null) fps(pose) else null,
            durationsMs = pf.durationsMs,
            loop = pf.loopMode,
            easing = pf.easing,
            substeps = pf.substeps,
            crossfadeMs = pf.crossfadeMs ?: crossfadeMs,
            continuous = false,
        )
    }

    /** Frame index [elapsedMs] after the pose started. Reduced motion pins the first frame. */
    fun frameAt(pose: AvatarPose, elapsedMs: Long, reducedMotion: Boolean = false): Int {
        if (reducedMotion || elapsedMs <= 0) return 0
        if (version == 1) return (elapsedMs * fps(pose) / 1_000L % frameCount(pose)).toInt()
        return motion(pose).sample(elapsedMs).frame
    }

    /** Source square (left, top, size) of the portrait for [pose] at [frame], in sheet pixels. */
    fun portrait(pose: AvatarPose, frame: Int): IntArray {
        val cells = framesOf(pose).cells
        val (col, row) = cells[frame.coerceIn(0, cells.size - 1)]
        return intArrayOf(cellLeft(col) + portrait.x, cellTop(row) + portrait.y, portrait.size)
    }

    fun cellLeft(col: Int): Int = originX + col * (cellW + gutterX)

    fun cellTop(row: Int): Int = originY + row * (cellH + gutterY)

    companion object {
        const val SCHEMA = "lattice-edge/avatar-atlas@1"
        const val SCHEMA_V2 = "lattice-edge/avatar-atlas@2"

        /** Largest layout file the importer reads (bytes). */
        const val MAX_LAYOUT_BYTES = 64 * 1024

        /** Largest sheet, in pixels, the overlay decodes (about 33 MB as ARGB). */
        const val MAX_PIXELS = 4096L * 2048L

        /** Most frames one pose may list in a version 1 file. */
        const val MAX_FRAMES = 32

        /** Most frames one pose may list in a version 2 file. */
        const val MAX_FRAMES_V2 = 64

        private val V1_TOP = arrayOf("\$schema", "schema", "name", "image", "cell", "origin", "gutter", "portrait", "poses")
        private val V2_TOP = V1_TOP + arrayOf("crossfadeMs", "source")
        private val V1_POSE = arrayOf("frames", "fps")
        private val V2_POSE = V1_POSE + arrayOf("durationsMs", "loopMode", "easing", "substeps", "crossfadeMs")
        private val HEX64 = Regex("[0-9a-fA-F]{64}")

        /** The workbench sheet: one row per pose in [AvatarPose] order, [AvatarPose.frames] cells each. */
        val CANDY: AtlasLayout = AtlasLayout(
            name = "Candy Cockpit",
            width = AtlasGrid.WIDTH,
            height = AtlasGrid.HEIGHT,
            cellW = AtlasGrid.CELL_W,
            cellH = AtlasGrid.CELL_H,
            portrait = Portrait(AtlasGrid.PORTRAIT_X, AtlasGrid.PORTRAIT_Y, AtlasGrid.PORTRAIT_SIZE),
            poses = AvatarPose.entries.associateWith { p -> PoseFrames((0 until p.frames).map { it to p.row }) },
        )

        /** Version 2 limits. */
        const val MIN_DURATION_MS = 16
        const val MAX_DURATION_MS = 2_000
        const val MAX_SUBSTEPS = 4
        const val MAX_CROSSFADE_MS = 400

        private val json = Json { ignoreUnknownKeys = false }

        /** Reads and checks a layout file. Every failure names the field, so it can be shown as is. */
        fun parse(text: String): Parsed {
            if (text.length > MAX_LAYOUT_BYTES) return Parsed.Invalid("Layout file is over 64 KB.")
            val root = runCatching { json.parseToJsonElement(text) }.getOrNull() as? JsonObject
                ?: return Parsed.Invalid("Layout file is not a JSON object.")
            return runCatching { Parsed.Ok(read(root)) }.getOrElse { Parsed.Invalid(it.message ?: "Layout file is not valid.") }
        }

        private class Bad(msg: String) : IllegalArgumentException(msg)

        private fun fail(msg: String): Nothing = throw Bad(msg)

        private fun JsonObject.obj(key: String, required: Boolean = true): JsonObject? =
            when (val v = this[key]) {
                null -> if (required) fail("Missing \"$key\".") else null
                is JsonObject -> v
                else -> fail("\"$key\" must be an object.")
            }

        private fun JsonElement?.int(path: String, min: Int, max: Int): Int {
            val n = (this as? JsonPrimitive)?.takeIf { !it.isString }?.intOrNull ?: fail("\"$path\" must be a whole number.")
            if (n < min || n > max) fail("\"$path\" must be between $min and $max.")
            return n
        }

        private fun JsonObject.onlyKeys(path: String, vararg allowed: String, hint: String = "") {
            keys.firstOrNull { it !in allowed }?.let { fail("Unknown field \"$path$it\"$hint.") }
        }

        private fun readSource(o: JsonObject): Source {
            o.onlyKeys("source.", "generator", "sha256")
            val gen = o["generator"]?.let { (it as? JsonPrimitive)?.takeIf { p -> p.isString }?.content ?: fail("\"source.generator\" must be text.") }
            if (gen != null && (gen.isBlank() || gen.length > 60 || "://" in gen || gen.any { it.isISOControl() })) {
                fail("\"source.generator\" must be 1 to 60 characters of plain text, not a link.")
            }
            val sha = o["sha256"]?.let { (it as? JsonPrimitive)?.takeIf { p -> p.isString }?.content ?: fail("\"source.sha256\" must be text.") }
            if (sha != null && !HEX64.matches(sha)) fail("\"source.sha256\" must be 64 hexadecimal characters.")
            return Source(gen, sha)
        }

        private fun JsonElement?.name(path: String, vararg allowed: String): String {
            val v = (this as? JsonPrimitive)?.takeIf { it.isString }?.content
            if (v == null || v !in allowed) fail("\"$path\" must be one of ${allowed.joinToString { "\"$it\"" }}.")
            return v
        }

        private fun read(root: JsonObject): AtlasLayout {
            val schema = (root["schema"] as? JsonPrimitive)?.takeIf { it.isString }?.content
            if (schema != SCHEMA && schema != SCHEMA_V2) fail("\"schema\" must be \"$SCHEMA\" or \"$SCHEMA_V2\".")
            val version = if (schema == SCHEMA_V2) 2 else 1
            root.onlyKeys("", *(if (version == 2) V2_TOP else V1_TOP), hint = if (version == 1) " (it needs \"$SCHEMA_V2\")" else "")
            val maxFrames = if (version == 2) MAX_FRAMES_V2 else MAX_FRAMES
            val crossfadeAll = root["crossfadeMs"]?.int("crossfadeMs", 0, MAX_CROSSFADE_MS) ?: 0
            val source = root.obj("source", required = false)?.let { readSource(it) }
            val name = (root["name"] as? JsonPrimitive)?.takeIf { it.isString }?.content?.trim().orEmpty()
            if (name.isEmpty() || name.length > 60) fail("\"name\" must be 1 to 60 characters.")

            val image = root.obj("image")!!.also { it.onlyKeys("image.", "width", "height") }
            val width = image["width"].int("image.width", 1, 8192)
            val height = image["height"].int("image.height", 1, 8192)
            if (width.toLong() * height > MAX_PIXELS) fail("The sheet is too large: at most $MAX_PIXELS pixels (for example 4096 x 2048).")

            val cell = root.obj("cell")!!.also { it.onlyKeys("cell.", "width", "height") }
            val cellW = cell["width"].int("cell.width", 8, width)
            val cellH = cell["height"].int("cell.height", 8, height)

            val origin = root.obj("origin", required = false)?.also { it.onlyKeys("origin.", "x", "y") }
            val ox = origin?.get("x")?.int("origin.x", 0, width - 1) ?: 0
            val oy = origin?.get("y")?.int("origin.y", 0, height - 1) ?: 0
            val gutter = root.obj("gutter", required = false)?.also { it.onlyKeys("gutter.", "x", "y") }
            val gx = gutter?.get("x")?.int("gutter.x", 0, width) ?: 0
            val gy = gutter?.get("y")?.int("gutter.y", 0, height) ?: 0

            val p = root.obj("portrait")!!.also { it.onlyKeys("portrait.", "x", "y", "size") }
            val px = p["x"].int("portrait.x", 0, cellW - 1)
            val py = p["y"].int("portrait.y", 0, cellH - 1)
            val ps = p["size"].int("portrait.size", 8, minOf(cellW, cellH))
            if (px + ps > cellW || py + ps > cellH) fail("\"portrait\" must fit inside one cell.")

            val posesObj = root.obj("poses")!!
            val byKey = AvatarPose.entries.associateBy { it.name.lowercase() }
            posesObj.keys.firstOrNull { it !in byKey }?.let { fail("Unknown pose \"$it\". Poses: ${byKey.keys.joinToString()}.") }
            val poses = posesObj.mapNotNull { (key, v) ->
                val pose = byKey.getValue(key)
                val o = v as? JsonObject ?: fail("\"poses.$key\" must be an object.")
                o.onlyKeys("poses.$key.", *(if (version == 2) V2_POSE else V1_POSE), hint = if (version == 1) " (it needs \"$SCHEMA_V2\")" else "")
                val arr = o["frames"] as? JsonArray ?: fail("\"poses.$key.frames\" must be a list of [column, row] pairs.")
                if (arr.isEmpty() || arr.size > maxFrames) fail("\"poses.$key.frames\" must list 1 to $maxFrames frames.")
                val cells = arr.mapIndexed { i, f ->
                    val pair = f as? JsonArray
                    if (pair == null || pair.size != 2) fail("\"poses.$key.frames[$i]\" must be [column, row].")
                    pair[0].int("poses.$key.frames[$i][0]", 0, 255) to pair[1].int("poses.$key.frames[$i][1]", 0, 255)
                }
                val fps = o["fps"]?.int("poses.$key.fps", 1, 30)
                val durations = o["durationsMs"]?.let { d ->
                    val list = d as? JsonArray ?: fail("\"poses.$key.durationsMs\" must be a list of whole numbers.")
                    if (list.size != cells.size) fail("\"poses.$key.durationsMs\" must have ${cells.size} values, one per frame.")
                    list.mapIndexed { i, v -> v.int("poses.$key.durationsMs[$i]", MIN_DURATION_MS, MAX_DURATION_MS) }
                }
                val loopMode = when (o["loopMode"]?.name("poses.$key.loopMode", "loop", "pingPong", "once")) {
                    "pingPong" -> LoopMode.PING_PONG
                    "once" -> LoopMode.ONCE
                    else -> LoopMode.LOOP
                }
                val easing = when (o["easing"]?.name("poses.$key.easing", "linear", "standard", "decelerate")) {
                    "standard" -> Easing.STANDARD
                    "decelerate" -> Easing.DECELERATE
                    else -> Easing.LINEAR
                }
                val substeps = o["substeps"]?.int("poses.$key.substeps", 0, MAX_SUBSTEPS) ?: 0
                val poseFade = o["crossfadeMs"]?.int("poses.$key.crossfadeMs", 0, MAX_CROSSFADE_MS)
                pose to PoseFrames(cells, fps, durations, loopMode, easing, substeps, poseFade)
            }.toMap()
            if (AvatarPose.IDLE !in poses) fail("\"poses.idle\" is required: other poses fall back to it.")

            val layout = AtlasLayout(name, width, height, cellW, cellH, ox, oy, gx, gy, Portrait(px, py, ps), poses, version, crossfadeAll, source)
            // Every listed cell must lie wholly inside the sheet.
            poses.forEach { (pose, pf) ->
                pf.cells.forEachIndexed { i, (c, r) ->
                    if (layout.cellLeft(c) + cellW > width || layout.cellTop(r) + cellH > height) {
                        fail("\"poses.${pose.name.lowercase()}.frames[$i]\" [$c, $r] is outside the ${width} x ${height} sheet.")
                    }
                }
            }
            return layout
        }
    }
}
