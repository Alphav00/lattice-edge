package dev.lattice.edge.memory

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** parseAndVerifyBundle returns a MemoryResult for any text; it must never throw on a malformed bundle. */
class BundleParseCrashTest {
    private fun assertSchemaFailure(json: String) {
        val res = try {
            MemoryCanonicalizer.parseAndVerifyBundle(json)
        } catch (e: Exception) {
            throw AssertionError("parseAndVerifyBundle threw ${e.javaClass.simpleName}: ${e.message}", e)
        }
        assertTrue("expected Failure, got $res", res is MemoryResult.Failure)
        assertEquals(MemoryErrorCode.ERR_SCHEMA_INVALID, (res as MemoryResult.Failure).failure.code)
    }

    @Test fun object_schema_version_is_a_failure_not_a_crash() =
        assertSchemaFailure("""{"schema_version":{"major":1},"records":[]}""")

    @Test fun array_schema_version_is_a_failure_not_a_crash() =
        assertSchemaFailure("""{"schema_version":["1.0.0"],"records":[]}""")
}
