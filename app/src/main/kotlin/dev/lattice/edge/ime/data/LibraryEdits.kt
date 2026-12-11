package dev.lattice.edge.ime.data

import dev.lattice.edge.hash.sha256

/**
 * In-place edits for Prompt Library rows (issues #53, #54): the id, pin state, order, counters and
 * creation time stay; the edited fields, updatedAt and the content hash change. Upserting the result
 * replaces the row, so the prompt keeps its place in the app list and the keyboard drawer.
 */
fun SavedPromptEntity.edited(title: String, body: String, tags: String, now: Long, allowCloud: Boolean = this.allowCloud): SavedPromptEntity =
    copy(title = title, body = body, tags = tags, allowCloud = allowCloud, updatedAt = now, sourceHash = sha256(body))

fun CustomMacroEntity.edited(name: String, fragment: String, now: Long): CustomMacroEntity =
    copy(name = name, fragment = fragment, updatedAt = now, sourceHash = sha256(fragment))
