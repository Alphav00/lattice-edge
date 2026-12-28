package dev.lattice.edge.net

import dev.lattice.edge.data.SecretStore

/**
 * `:app` adapter implementing [SecretHandleResolver] over [SecretStore.getNamed].
 * Blank handles and blank/undecryptable stored values normalize to `null`.
 * Raw secrets are never logged or retained.
 */
class SecretStoreHandleResolver(
    private val getNamed: suspend (String) -> String,
) : SecretHandleResolver {
    constructor(secretStore: SecretStore) : this(secretStore::getNamed)

    override suspend fun resolve(handle: String): String? {
        val normalizedHandle = handle.trim()
        if (normalizedHandle.isEmpty()) return null
        return getNamed(normalizedHandle).trim().takeIf { it.isNotEmpty() }
    }
}
