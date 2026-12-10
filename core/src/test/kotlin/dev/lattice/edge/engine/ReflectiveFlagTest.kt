package dev.lattice.edge.engine

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class ReflectiveFlagTest {
    object WithSetter {
        @JvmStatic var flag = false
    }

    class WithField {
        companion object {
            @JvmField var flag = false
        }
    }

    class WrongType {
        companion object {
            @JvmStatic fun setFlag(value: String) {}
        }
    }

    class Throwing {
        companion object {
            @JvmStatic fun setFlag(value: Boolean) { throw IllegalStateException("boom") }
        }
    }

    class Empty

    private val pkg = "dev.lattice.edge.engine.ReflectiveFlagTest"

    @Test fun missingClass() {
        val r = ReflectiveFlag.set("no.such.Clazz", "flag", "setFlag", true)
        assertEquals(ReflectiveFlag.Outcome.MissingClass("no.such.Clazz"), r)
    }

    @Test fun missingMember() {
        assertEquals(ReflectiveFlag.Outcome.MissingMember, ReflectiveFlag.set("$pkg\$Empty", "flag", "setFlag", true))
    }

    @Test fun setterIsUsed() {
        WithSetter.flag = false
        assertEquals(ReflectiveFlag.Outcome.Set, ReflectiveFlag.set("$pkg\$WithSetter", "flag", "setFlag", true))
        assertTrue(WithSetter.flag)
    }

    @Test fun staticFieldIsUsed() {
        WithField.flag = false
        assertEquals(ReflectiveFlag.Outcome.Set, ReflectiveFlag.set("$pkg\$WithField", "flag", "setNothing", true))
        assertTrue(WithField.flag)
    }

    @Test fun wrongTypeIsFailed() {
        val r = ReflectiveFlag.set("$pkg\$WrongType", "flag", "setFlag", true)
        assertTrue(r is ReflectiveFlag.Outcome.Failed)
    }

    @Test fun throwingSetterReportsCause() {
        val r = ReflectiveFlag.set("$pkg\$Throwing", "flag", "setFlag", true) as ReflectiveFlag.Outcome.Failed
        assertTrue(r.cause is IllegalStateException)
    }
}
