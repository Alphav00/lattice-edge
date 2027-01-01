package dev.lattice.edge.tools

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.withTimeoutOrNull

/**
 * Pure-JVM value type for a single bound parameter in an [SUnitSqlQuery].
 * Sealed so callers outside `:core` cannot extend it as an unbound port.
 */
sealed interface SUnitSqlParam {
    data class Text(val value: String) : SUnitSqlParam
    data class Int64(val value: Long) : SUnitSqlParam
    data class Float64(val value: Double) : SUnitSqlParam {
        init {
            require(value.isFinite()) { "Float64 SQL parameter must be finite" }
        }
    }
    data class Bool(val value: Boolean) : SUnitSqlParam
    data class Bytes(private val raw: ByteArray) : SUnitSqlParam {
        private val snapshot: ByteArray = raw.copyOf()
        val value: ByteArray get() = snapshot.copyOf()

        override fun equals(other: Any?): Boolean =
            this === other || (other is Bytes && snapshot.contentEquals(other.snapshot))

        override fun hashCode(): Int = snapshot.contentHashCode()

        override fun toString(): String = "Bytes(size=${snapshot.size})"
    }
    data object Null : SUnitSqlParam
}

/**
 * Outcome of validating a parameterized S-Unit SQL query before execution.
 */
sealed interface SUnitSqlValidationResult {
    data class Ok(val query: SUnitSqlQuery) : SUnitSqlValidationResult
    data class Rejected(val reasonCode: String, val detail: String) : SUnitSqlValidationResult
}

/**
 * Immutable, validated contract for a single-statement parameterized SQL query.
 * Enforces bounded SQL length, parameter count, row cap, no comments, no stacked
 * statements, and exact `?` placeholder count parity with [params].
 */
data class SUnitSqlQuery private constructor(
    val sql: String,
    val params: List<SUnitSqlParam>,
    val maxRows: Int,
) {
    companion object {
        const val DEFAULT_MAX_ROWS = 100
        const val MAX_ROWS_CAP = 1_000
        const val MAX_SQL_LENGTH = 4_096
        const val MAX_PARAMS = 64

        /**
         * Validates and constructs an [SUnitSqlQuery], returning a structured rejection
         * instead of throwing on untrusted or malformed input.
         */
        fun validate(
            sql: String,
            params: List<SUnitSqlParam> = emptyList(),
            maxRows: Int = DEFAULT_MAX_ROWS,
        ): SUnitSqlValidationResult {
            val trimmed = sql.trim()
            if (trimmed.isEmpty()) {
                return SUnitSqlValidationResult.Rejected("blank_sql", "SQL statement must not be blank")
            }
            if (trimmed.length > MAX_SQL_LENGTH) {
                return SUnitSqlValidationResult.Rejected(
                    "sql_too_long",
                    "SQL length ${trimmed.length} exceeds cap $MAX_SQL_LENGTH",
                )
            }
            if (params.size > MAX_PARAMS) {
                return SUnitSqlValidationResult.Rejected(
                    "too_many_params",
                    "Parameter count ${params.size} exceeds cap $MAX_PARAMS",
                )
            }
            if (maxRows !in 1..MAX_ROWS_CAP) {
                return SUnitSqlValidationResult.Rejected(
                    "invalid_max_rows",
                    "maxRows $maxRows must be in 1..$MAX_ROWS_CAP",
                )
            }
            val normalized = if (trimmed.endsWith(';')) trimmed.dropLast(1).trimEnd() else trimmed
            if (normalized.isEmpty()) {
                return SUnitSqlValidationResult.Rejected("blank_sql", "SQL statement must not be empty")
            }
            val scan = scanSql(normalized)
            if (scan.rejection != null) return scan.rejection
            if (scan.placeholderCount != params.size) {
                return SUnitSqlValidationResult.Rejected(
                    "param_count_mismatch",
                    "Expected ${scan.placeholderCount} bound parameters for '?' placeholders, got ${params.size}",
                )
            }
            return SUnitSqlValidationResult.Ok(
                SUnitSqlQuery(
                    sql = normalized,
                    params = params.toList(),
                    maxRows = maxRows,
                ),
            )
        }

        private data class SqlScan(
            val placeholderCount: Int,
            val rejection: SUnitSqlValidationResult.Rejected? = null,
        )

        private fun scanSql(sql: String): SqlScan {
            var inSingleQuote = false
            var placeholders = 0
            var i = 0
            while (i < sql.length) {
                val c = sql[i]
                if (inSingleQuote) {
                    if (c == '\'') {
                        if (i + 1 < sql.length && sql[i + 1] == '\'') {
                            i += 2
                            continue
                        }
                        inSingleQuote = false
                    }
                    i++
                    continue
                }
                when {
                    c == '\'' -> inSingleQuote = true
                    c == ';' -> return SqlScan(
                        placeholderCount = placeholders,
                        rejection = SUnitSqlValidationResult.Rejected(
                            "multi_statement",
                            "Multiple SQL statements are not allowed",
                        ),
                    )
                    c == '-' && i + 1 < sql.length && sql[i + 1] == '-' -> return SqlScan(
                        placeholderCount = placeholders,
                        rejection = SUnitSqlValidationResult.Rejected(
                            "sql_comment",
                            "Line comments (--) are not allowed in parameterized S-Unit SQL",
                        ),
                    )
                    c == '/' && i + 1 < sql.length && sql[i + 1] == '*' -> return SqlScan(
                        placeholderCount = placeholders,
                        rejection = SUnitSqlValidationResult.Rejected(
                            "sql_comment",
                            "Block comments (/*) are not allowed in parameterized S-Unit SQL",
                        ),
                    )
                    c == '?' -> placeholders++
                }
                i++
            }
            if (inSingleQuote) {
                return SqlScan(
                    placeholderCount = placeholders,
                    rejection = SUnitSqlValidationResult.Rejected(
                        "unclosed_literal",
                        "Unclosed single-quoted SQL string literal",
                    ),
                )
            }
            return SqlScan(placeholderCount = placeholders)
        }
    }
}

/**
 * Pure-JVM timeout bounds policy for S-Unit tool execution.
 */
data class SUnitTimeoutPolicy(
    val timeoutMs: Long = DEFAULT_TIMEOUT_MS,
    val minTimeoutMs: Long = MIN_TIMEOUT_MS,
    val maxTimeoutMs: Long = MAX_TIMEOUT_MS,
) {
    init {
        require(minTimeoutMs >= MIN_TIMEOUT_MS) { "minTimeoutMs must be >= $MIN_TIMEOUT_MS" }
        require(maxTimeoutMs in minTimeoutMs..HARD_MAX_TIMEOUT_MS) {
            "maxTimeoutMs must be in $minTimeoutMs..$HARD_MAX_TIMEOUT_MS"
        }
        require(timeoutMs in minTimeoutMs..maxTimeoutMs) {
            "timeoutMs must be in $minTimeoutMs..$maxTimeoutMs"
        }
    }

    /** Clamps an optional caller timeout override into `[minTimeoutMs, maxTimeoutMs]`. */
    fun bounded(requestedMs: Long?): Long =
        (requestedMs ?: timeoutMs).coerceIn(minTimeoutMs, maxTimeoutMs)

    companion object {
        const val MIN_TIMEOUT_MS = 50L
        const val DEFAULT_TIMEOUT_MS = 5_000L
        const val MAX_TIMEOUT_MS = 30_000L
        const val HARD_MAX_TIMEOUT_MS = 60_000L
    }
}

/**
 * Immutable execution envelope for a timeout-bounded S-Unit tool call.
 */
data class SUnitToolExecutionRequest(
    val toolName: String,
    val sessionId: String,
    val timeoutMs: Long = SUnitTimeoutPolicy.DEFAULT_TIMEOUT_MS,
    val idempotencyKey: String? = null,
    val onDevice: Boolean = false,
) {
    init {
        require(toolName.isNotBlank()) { "toolName must not be blank" }
        require(sessionId.isNotBlank()) { "sessionId must not be blank" }
        require(timeoutMs in SUnitTimeoutPolicy.MIN_TIMEOUT_MS..SUnitTimeoutPolicy.HARD_MAX_TIMEOUT_MS) {
            "timeoutMs must be in ${SUnitTimeoutPolicy.MIN_TIMEOUT_MS}..${SUnitTimeoutPolicy.HARD_MAX_TIMEOUT_MS}"
        }
    }
}

/**
 * Structured outcome of a timeout-bounded S-Unit tool execution.
 */
sealed interface SUnitToolExecutionResult {
    data class Ok(val output: String, val durationMs: Long) : SUnitToolExecutionResult
    data class Rejected(val reasonCode: String, val detail: String, val durationMs: Long = 0L) : SUnitToolExecutionResult
    data class TimedOut(val timeoutMs: Long, val durationMs: Long) : SUnitToolExecutionResult
    data class Failed(val errorType: String, val detail: String, val durationMs: Long) : SUnitToolExecutionResult
}

/**
 * Pure-JVM timeout-bounded execution helper for S-Unit tool operations.
 * Always rethrows external [CancellationException] while converting its own
 * timeout expiration into [SUnitToolExecutionResult.TimedOut].
 */
object SUnitBoundedExecutor {
    suspend fun execute(
        request: SUnitToolExecutionRequest,
        policy: SUnitTimeoutPolicy = SUnitTimeoutPolicy(),
        clock: () -> Long = System::currentTimeMillis,
        block: suspend () -> String,
    ): SUnitToolExecutionResult {
        val effectiveTimeoutMs = policy.bounded(request.timeoutMs)
        val startedAt = clock()
        return try {
            val output = withTimeoutOrNull(effectiveTimeoutMs) { block() }
            val elapsedMs = (clock() - startedAt).coerceAtLeast(0L)
            if (output == null) {
                SUnitToolExecutionResult.TimedOut(timeoutMs = effectiveTimeoutMs, durationMs = elapsedMs)
            } else {
                SUnitToolExecutionResult.Ok(output = output, durationMs = elapsedMs)
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            val elapsedMs = (clock() - startedAt).coerceAtLeast(0L)
            SUnitToolExecutionResult.Failed(
                errorType = e.javaClass.simpleName.ifBlank { "Exception" },
                detail = e.message.orEmpty(),
                durationMs = elapsedMs,
            )
        }
    }
}
