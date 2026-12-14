package dev.lattice.edge.router

import dev.lattice.edge.engine.ChatEngine
import dev.lattice.edge.model.ChatEvent
import dev.lattice.edge.model.ChatMsg
import dev.lattice.edge.model.EngineId
import dev.lattice.edge.model.Role
import dev.lattice.edge.model.ToolSpec
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicReference

class RouterTokenThreadTest {
    private class Fake(private val seen: AtomicReference<String>) : ChatEngine {
        override val id = EngineId.GEMMA
        override val contextTokens = 4_096

        override suspend fun available() = true

        override fun countTokens(text: String): Int? {
            seen.set(Thread.currentThread().name)
            return text.length
        }

        override fun stream(history: List<ChatMsg>, tools: List<ToolSpec>): Flow<ChatEvent> = flow {
            emit(ChatEvent.Token("ok"))
            emit(ChatEvent.Done)
        }
    }

    @Test fun token_counting_and_the_fit_run_on_the_token_dispatcher() = runBlocking {
        val executor = Executors.newSingleThreadExecutor { r -> Thread(r, "token-counter-test") }
        val dispatcher = executor.asCoroutineDispatcher()
        try {
            val seen = AtomicReference<String>()
            val router = Router(
                engines = mapOf(EngineId.GEMMA to Fake(seen)),
                network = { false },
                tools = emptyList(),
                tokenDispatcher = dispatcher,
            )
            val collector = Thread.currentThread().name
            router.run(RouteRequest(listOf(ChatMsg(Role.USER, "hello")), private = true)).toList()

            val counter = seen.get()
            assertTrue("countTokens ran on $counter", counter != null && counter.startsWith("token-counter-test"))
            assertNotEquals(collector, counter)
        } finally {
            dispatcher.close()
            executor.shutdown()
        }
    }
}
