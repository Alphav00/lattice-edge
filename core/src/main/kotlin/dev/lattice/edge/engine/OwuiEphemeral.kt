package dev.lattice.edge.engine

import kotlin.coroutines.AbstractCoroutineContextElement
import kotlin.coroutines.CoroutineContext

/**
 * Marks a request as ephemeral (keyboard, spec "never stored"): OwuiEngine must not create or update
 * an Open WebUI chat, only the plain /api/chat/completions stream. Applied by the Router with flowOn.
 */
object OwuiEphemeral : AbstractCoroutineContextElement(OwuiEphemeralKey)

object OwuiEphemeralKey : CoroutineContext.Key<OwuiEphemeral>
