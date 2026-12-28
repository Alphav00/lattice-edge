package dev.lattice.edge.tools

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class SUnitToolContractsTest {
    @Test
    fun accepts_valid_parameterized_query_and_ignores_literal_question_marks() {
        val rawBytes = byteArrayOf(1, 2, 3)
        val bytesParam = SUnitSqlParam.Bytes(rawBytes)
        rawBytes[0] = 99

        val result = SUnitSqlQuery.validate(
            sql = "SELECT id FROM notes WHERE title = 'why?' AND body = ? AND flag = ? AND raw = ?;",
            params = listOf(SUnitSqlParam.Text("hello"), SUnitSqlParam.Bool(true), bytesParam),
            maxRows = 50,
        )
        assertTrue(result is SUnitSqlValidationResult.Ok)
        val query = (result as SUnitSqlValidationResult.Ok).query
        assertEquals("SELECT id FROM notes WHERE title = 'why?' AND body = ? AND flag = ? AND raw = ?", query.sql)
        assertEquals(3, query.params.size)
        assertEquals(50, query.maxRows)
        assertArrayEquals(byteArrayOf(1, 2, 3), (query.params[2] as SUnitSqlParam.Bytes).value)
    }

    @Test
    fun rejects_blank_unbounded_comments_stacked_statements_and_param_mismatch() {
        assertEquals(
            "blank_sql",
            (SUnitSqlQuery.validate("   ") as SUnitSqlValidationResult.Rejected).reasonCode,
        )
        assertEquals(
            "multi_statement",
            (SUnitSqlQuery.validate("SELECT 1; DROP TABLE notes") as SUnitSqlValidationResult.Rejected).reasonCode,
        )
        assertEquals(
            "sql_comment",
            (SUnitSqlQuery.validate("SELECT 1 -- comment") as SUnitSqlValidationResult.Rejected).reasonCode,
        )
        assertEquals(
            "sql_comment",
            (SUnitSqlQuery.validate("SELECT /* comment */ 1") as SUnitSqlValidationResult.Rejected).reasonCode,
        )
        assertEquals(
            "unclosed_literal",
            (SUnitSqlQuery.validate("SELECT * FROM notes WHERE body = 'oops") as SUnitSqlValidationResult.Rejected).reasonCode,
        )
        assertEquals(
            "param_count_mismatch",
            (SUnitSqlQuery.validate("SELECT * FROM notes WHERE id = ?", emptyList()) as SUnitSqlValidationResult.Rejected).reasonCode,
        )
        assertEquals(
            "invalid_max_rows",
            (SUnitSqlQuery.validate("SELECT 1", maxRows = 0) as SUnitSqlValidationResult.Rejected).reasonCode,
        )
        assertEquals(
            "invalid_max_rows",
            (SUnitSqlQuery.validate("SELECT 1", maxRows = SUnitSqlQuery.MAX_ROWS_CAP + 1) as SUnitSqlValidationResult.Rejected).reasonCode,
        )
        assertEquals(
            "sql_too_long",
            (SUnitSqlQuery.validate("SELECT '" + "a".repeat(SUnitSqlQuery.MAX_SQL_LENGTH) + "'") as SUnitSqlValidationResult.Rejected).reasonCode,
        )
        val tooMany = List(SUnitSqlQuery.MAX_PARAMS + 1) { SUnitSqlParam.Null }
        assertEquals(
            "too_many_params",
            (SUnitSqlQuery.validate("SELECT 1", params = tooMany) as SUnitSqlValidationResult.Rejected).reasonCode,
        )
    }

    @Test(expected = IllegalArgumentException::class)
    fun float64_rejects_nan() {
        SUnitSqlParam.Float64(Double.NaN)
    }

    @Test
    fun timeout_policy_clamps_requests_within_bounds() {
        val policy = SUnitTimeoutPolicy(timeoutMs = 2_000L, minTimeoutMs = 100L, maxTimeoutMs = 5_000L)
        assertEquals(2_000L, policy.bounded(null))
        assertEquals(100L, policy.bounded(10L))
        assertEquals(5_000L, policy.bounded(60_000L))
        assertEquals(1_250L, policy.bounded(1_250L))
    }

    @Test(expected = IllegalArgumentException::class)
    fun execution_request_rejects_blank_tool_name() {
        SUnitToolExecutionRequest(toolName = "  ", sessionId = "s1")
    }

    @Test(expected = IllegalArgumentException::class)
    fun execution_request_rejects_timeout_above_hard_cap() {
        SUnitToolExecutionRequest(
            toolName = "notes_query",
            sessionId = "s1",
            timeoutMs = SUnitTimeoutPolicy.HARD_MAX_TIMEOUT_MS + 1L,
        )
    }

    @Test
    fun bounded_executor_returns_ok_timed_out_and_failed() = runTest {
        val request = SUnitToolExecutionRequest(toolName = "sql_read", sessionId = "sess-1", timeoutMs = 100L)
        val policy = SUnitTimeoutPolicy(timeoutMs = 100L, minTimeoutMs = 50L, maxTimeoutMs = 1_000L)

        val ok = SUnitBoundedExecutor.execute(request, policy) { "row_count=3" }
        assertTrue(ok is SUnitToolExecutionResult.Ok)
        assertEquals("row_count=3", (ok as SUnitToolExecutionResult.Ok).output)

        val timedOut = SUnitBoundedExecutor.execute(request, policy) {
            delay(500L)
            "too_late"
        }
        assertTrue(timedOut is SUnitToolExecutionResult.TimedOut)
        assertEquals(100L, (timedOut as SUnitToolExecutionResult.TimedOut).timeoutMs)

        val failed = SUnitBoundedExecutor.execute(request, policy) {
            throw IllegalStateException("boom")
        }
        assertTrue(failed is SUnitToolExecutionResult.Failed)
        assertEquals("IllegalStateException", (failed as SUnitToolExecutionResult.Failed).errorType)
    }

    @Test(expected = CancellationException::class)
    fun bounded_executor_rethrows_external_cancellation() = runTest {
        val request = SUnitToolExecutionRequest(toolName = "sql_read", sessionId = "sess-1", timeoutMs = 500L)
        SUnitBoundedExecutor.execute(request) {
            throw CancellationException("caller cancelled")
        }
    }
}
