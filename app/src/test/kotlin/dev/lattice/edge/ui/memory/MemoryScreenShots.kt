package dev.lattice.edge.ui.memory

import androidx.compose.runtime.Composable
import app.cash.paparazzi.DeviceConfig
import app.cash.paparazzi.Paparazzi
import com.android.resources.Density
import dev.lattice.edge.data.ThemeMode
import dev.lattice.edge.data.memory.MemoryCheck
import dev.lattice.edge.data.memory.MemoryCheckResult
import dev.lattice.edge.data.memory.MemoryCheckState
import dev.lattice.edge.data.memory.MemoryExpiry
import dev.lattice.edge.data.memory.MemoryHistoryEntry
import dev.lattice.edge.memory.MemoryProvenance
import dev.lattice.edge.memory.MemoryRecord
import dev.lattice.edge.memory.MemorySourceType
import dev.lattice.edge.memory.MemoryVerificationReceipt
import dev.lattice.edge.memory.MemoryVerificationStatus
import dev.lattice.edge.ui.theme.LatticeEdgeTheme
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import org.junit.Rule
import org.junit.Test
import java.time.Instant
import java.util.TimeZone

/** Memory Store screens (issue #124 item 4): list, record, edit and add, Instrument dark and light. */
class MemoryScreenShots {
    @get:Rule
    val paparazzi = Paparazzi(
        deviceConfig = DeviceConfig.PIXEL_5.copy(screenWidth = 1236, screenHeight = 2745, density = Density.XXHIGH, xdpi = 480, ydpi = 480),
        maxPercentDifference = 0.1,
    )

    private fun both(name: String, content: @Composable () -> Unit) {
        for ((suffix, mode) in listOf("dark" to ThemeMode.INSTRUMENT_DARK, "light" to ThemeMode.INSTRUMENT_LIGHT)) {
            paparazzi.snapshot("${name}_$suffix") { LatticeEdgeTheme(mode) { content() } }
        }
    }

    private val now: Instant = Instant.parse("2026-12-09T12:00:00Z")

    private fun record(id: String, namespace: String, key: String, value: kotlinx.serialization.json.JsonElement, ttl: Int? = null, updated: String = "2026-12-08T09:30:00Z") =
        MemoryRecord(
            recordId = id,
            namespace = namespace,
            key = key,
            value = value,
            version = 2,
            tags = listOf("ui"),
            ttlSeconds = ttl,
            provenance = MemoryProvenance(MemorySourceType.EXPLICIT_USER_INPUT, "memory_editor", "user", "3f9a1c0d7b2e" + "0".repeat(52)),
            verification = MemoryVerificationReceipt(
                MemoryVerificationStatus.VERIFIED,
                "sqlite://lattice-edge.db/memory_staging_buffer/stg_0123456789abcdef",
                "3f9a1c0d7b2e" + "1".repeat(52),
                updated,
            ),
            createdAt = "2026-12-01T10:00:00Z",
            updatedAt = updated,
        )

    private val records = listOf(
        record("mem_theme0000000001", "user", "theme", JsonPrimitive("dark")),
        record("mem_font00000000002", "user", "editor.font", buildJsonObject { put("family", "JetBrains Mono"); put("size", 14) }),
        record("mem_trip00000000003", "work.notes", "standup.time", JsonPrimitive("09:15"), ttl = 86_400, updated = "2026-12-09T01:00:00Z"),
    )

    @Test fun memoryList() = both("memory_list") {
        MemoryListContent(
            records = records, totalCount = records.size, namespaces = listOf("user", "work.notes"), namespaceFilter = null,
            removedCount = 2, loaded = true, now = now,
            onBack = {}, onFilter = {}, onOpen = {}, onAdd = {}, onDeleted = {}, onBackup = {},
        )
    }

    @Test fun memoryListEmpty() = both("memory_list_empty") {
        MemoryListContent(
            records = emptyList(), totalCount = 0, namespaces = emptyList(), namespaceFilter = null,
            removedCount = 0, loaded = true, now = now,
            onBack = {}, onFilter = {}, onOpen = {}, onAdd = {}, onDeleted = {}, onBackup = {},
        )
    }

    @Test fun memoryRecord() {
        val previousTimeZone = TimeZone.getDefault()
        TimeZone.setDefault(TimeZone.getTimeZone("UTC"))
        try {
            both("memory_record") {
                MemoryRecordContent(
                    record = records[1],
                    history = listOf(
                        MemoryHistoryEntry(3, "MANUAL_EDIT", 1, 2, "3f9a1c0d7b2e", "user", "VERIFIED", null, "2026-12-08T09:30:00Z"),
                        MemoryHistoryEntry(2, "MANUAL_EDIT", 1, 2, "a01b2c3d4e5f", "user", "REJECTED", "ERR_ZERO_PLACEHOLDER_VIOLATION", "2026-12-08T09:29:00Z"),
                        MemoryHistoryEntry(1, "CREATE", 0, 1, "77aa88bb99cc", "user", "VERIFIED", null, "2026-12-01T10:00:00Z"),
                    ),
                    expiry = MemoryExpiry.Never,
                    now = now,
                    onBack = {}, onEdit = {}, onDelete = {}, onRestore = {}, onCopyKey = {},
                )
            }
        } finally {
            TimeZone.setDefault(previousTimeZone)
        }
    }

    @Test fun memoryEdit() {
        val rec = records[1]
        val ed = MemoryEditorState(rec, rec.namespace, rec.key, "{\n  \"family\": \"JetBrains Mono\",\n  \"size\": 16\n}", "ui")
        ed.checks = MemoryCheck.entries.map { MemoryCheckResult(it, MemoryCheckState.PASSED) }
        both("memory_edit") { MemoryEditorContent(ed, onBack = {}, onSave = {}) }
    }

    @Test fun memoryAdd() {
        val ed = MemoryEditorState(null, "user", "home.city", "TODO", "")
        ed.checks = listOf(
            MemoryCheckResult(MemoryCheck.G1_SHAPE, MemoryCheckState.FAILED, "Value is not valid JSON. Put text in double quotes."),
            MemoryCheckResult(MemoryCheck.G2_PLACEHOLDERS, MemoryCheckState.FAILED, "ZP-01: Forbidden marker 'TODO' in value"),
            MemoryCheckResult(MemoryCheck.G3_REPEAT, MemoryCheckState.NOT_RUN, "Runs once the value is valid JSON."),
        )
        both("memory_add") { MemoryEditorContent(ed, onBack = {}, onSave = {}) }
    }
}
