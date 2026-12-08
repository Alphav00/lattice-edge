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
) {
    data class Portrait(val x: Int, val y: Int, val size: Int)

    /** Cells as (column, row) in play order. [fps] null keeps the pose's own speed. */
    data class PoseFrames(val cells: List<Pair<Int, Int>>, val fps: Int? = null)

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

    /** Frame index [elapsedMs] after the pose started. Reduced motion pins the first frame. */
    fun frameAt(pose: AvatarPose, elapsedMs: Long, reducedMotion: Boolean = false): Int {
        if (reducedMotion || elapsedMs <= 0) return 0
        return ((elapsedMs * fps(pose) / 1_000L) % frameCount(pose)).toInt()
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

        /** Largest layout file the importer reads (bytes). */
        const val MAX_LAYOUT_BYTES = 64 * 1024

        /** Largest sheet, in pixels, the overlay decodes (about 33 MB as ARGB). */
        const val MAX_PIXELS = 4096L * 2048L

        /** Most frames one pose may list. */
        const val MAX_FRAMES = 32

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

        private fun JsonObject.onlyKeys(path: String, vararg allowed: String) {
            keys.firstOrNull { it !in allowed }?.let { fail("Unknown field \"$path$it\".") }
        }

        private fun read(root: JsonObject): AtlasLayout {
            root.onlyKeys("", "\$schema", "schema", "name", "image", "cell", "origin", "gutter", "portrait", "poses")
            val schema = (root["schema"] as? JsonPrimitive)?.takeIf { it.isString }?.content
            if (schema != SCHEMA) fail("\"schema\" must be \"$SCHEMA\".")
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
                o.onlyKeys("poses.$key.", "frames", "fps")
                val arr = o["frames"] as? JsonArray ?: fail("\"poses.$key.frames\" must be a list of [column, row] pairs.")
                if (arr.isEmpty() || arr.size > MAX_FRAMES) fail("\"poses.$key.frames\" must list 1 to $MAX_FRAMES frames.")
                val cells = arr.mapIndexed { i, f ->
                    val pair = f as? JsonArray
                    if (pair == null || pair.size != 2) fail("\"poses.$key.frames[$i]\" must be [column, row].")
                    pair[0].int("poses.$key.frames[$i][0]", 0, 255) to pair[1].int("poses.$key.frames[$i][1]", 0, 255)
                }
                val fps = o["fps"]?.int("poses.$key.fps", 1, 30)
                pose to PoseFrames(cells, fps)
            }.toMap()
            if (AvatarPose.IDLE !in poses) fail("\"poses.idle\" is required: other poses fall back to it.")

            val layout = AtlasLayout(name, width, height, cellW, cellH, ox, oy, gx, gy, Portrait(px, py, ps), poses)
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
