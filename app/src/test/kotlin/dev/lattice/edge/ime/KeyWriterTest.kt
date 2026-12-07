package dev.lattice.edge.ime

import android.view.inputmethod.InputConnection
import org.junit.Assert.assertTrue
import org.junit.Test
import java.lang.reflect.Proxy

/** KeyWriter never reads field text and exposes no QWERTY typing methods (char/backspace/enter removed). */
class KeyWriterTest {
    @Test fun key_writer_has_no_qwerty_methods_and_makes_no_get_calls() {
        val calls = mutableListOf<String>()
        val ic = Proxy.newProxyInstance(javaClass.classLoader, arrayOf(InputConnection::class.java)) { _, m, _ ->
            calls += m.name
            when (m.returnType) {
                java.lang.Boolean.TYPE -> true
                Integer.TYPE -> 0
                else -> null
            }
        } as InputConnection

        val k = KeyWriter { ic }
        assertTrue(k.hasConnection())
        assertTrue(calls.toString(), calls.none { it.startsWith("get") })

        val methodNames = KeyWriter::class.java.declaredMethods.map { it.name }.toSet()
        assertTrue("char() must be removed", "char" !in methodNames)
        assertTrue("backspace() must be removed", "backspace" !in methodNames)
        assertTrue("enter() must be removed", "enter" !in methodNames)
    }
}
