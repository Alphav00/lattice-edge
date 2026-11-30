package dev.lattice.edge.ime

import android.view.inputmethod.InputConnection
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.lang.reflect.Proxy

/** KeyWriter never reads field text: zero get* calls (spec 4.1, review item 2). */
class KeyWriterTest {
    @Test fun key_paths_make_no_get_calls() {
        val calls = mutableListOf<String>()
        val ic = Proxy.newProxyInstance(javaClass.classLoader, arrayOf(InputConnection::class.java)) { _, m, _ ->
            calls += m.name
            when (m.returnType) { java.lang.Boolean.TYPE -> true; Integer.TYPE -> 0; else -> null }
        } as InputConnection
        val keys = mutableListOf<Pair<Int, Int>>()
        val k = KeyWriter({ ic }, { _, a, c -> keys += a to c })
        k.char("a"); k.backspace(); k.enter(null)
        assertTrue(calls.toString(), calls.none { it.startsWith("get") })
        assertEquals(listOf(0 to 67, 1 to 67), keys) // DEL down, up
    }
}
