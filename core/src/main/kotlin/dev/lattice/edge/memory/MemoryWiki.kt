package dev.lattice.edge.memory

import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray
import java.util.Locale

/**
 * One wiki page: a Memory Store record in [MemoryWiki.NAMESPACE] whose key is the page slug and whose
 * value is {"title", "body", "links"}. [inChat] is the `in-chat` tag ("Use in chat"), [localOnly] the
 * `local-only` tag. Only Chi writes pages (the Memory > Wiki editor); the model never does.
 */
data class WikiPage(
    val slug: String,
    val title: String,
    val body: String,
    val links: List<String>,
    val inChat: Boolean,
    val localOnly: Boolean,
    val record: MemoryRecord,
)

/** The memory wiki: pure helpers for slugs, `[[slug]]` links, page values and chat excerpts. */
object MemoryWiki {
    const val NAMESPACE = "wiki"

    /** "Use in chat": the page's title and an excerpt enter the memory block. */
    const val TAG_IN_CHAT = "in-chat"

    const val SLUG_MAX_CHARS = 64
    const val TITLE_MAX_CHARS = 120

    /** A page enters the memory block as `- <title>: <first this many chars of the body>`. */
    const val EXCERPT_MAX_CHARS = MemoryContext.VALUE_MAX_CHARS

    private val SLUG = Regex("^[a-z0-9]+(?:-[a-z0-9]+)*$")
    private val NON_SLUG = Regex("[^a-z0-9]+")

    /** `[[target]]` or `[[target|label]]` on one line; the target is what is slugified. */
    private val LINK = Regex("\\[\\[([^\\[\\]|\\n]{1,200})(?:\\|[^\\[\\]\\n]{0,200})?]]")

    fun isValidSlug(slug: String): Boolean = slug.length <= SLUG_MAX_CHARS && SLUG.matches(slug)

    /**
     * [text] as a slug: lower case, every run of other characters one `-`, no `-` at either end, at
     * most [SLUG_MAX_CHARS]. Letters outside a to z are dropped, so it can be empty.
     */
    fun slugify(text: String): String {
        val base = NON_SLUG.replace(text.trim().lowercase(Locale.ROOT), "-").trim('-')
        return base.take(SLUG_MAX_CHARS).trimEnd('-')
    }

    /** The `[[slug]]` targets in [body] as slugs, in order of first appearance, without repeats or blanks. */
    fun links(body: String): List<String> =
        LINK.findAll(body).map { slugify(it.groupValues[1]) }.filter { it.isNotEmpty() }.distinct().toList()

    /** The record value for a page. [links] is recomputed from [body]. */
    fun value(title: String, body: String): JsonObject = buildJsonObject {
        put("title", title.trim().take(TITLE_MAX_CHARS))
        put("body", body)
        putJsonArray("links") { links(body).forEach { add(JsonPrimitive(it)) } }
    }

    /** The page [r] holds, or null when it is not a wiki record or its value has no body string. */
    fun pageOf(r: MemoryRecord): WikiPage? {
        if (r.namespace != NAMESPACE) return null
        val obj = r.value as? JsonObject ?: return null
        val body = (obj["body"] as? JsonPrimitive)?.takeIf { it.isString }?.content ?: return null
        val title = (obj["title"] as? JsonPrimitive)?.takeIf { it.isString }?.content?.trim().orEmpty()
        val links = (obj["links"] as? JsonArray)
            ?.mapNotNull { (it as? JsonPrimitive)?.takeIf { p -> p.isString }?.content }
            ?: links(body)
        return WikiPage(
            slug = r.key,
            title = title.ifBlank { r.key },
            body = body,
            links = links,
            inChat = r.tags.any { MemoryContext.normTag(it) == TAG_IN_CHAT },
            localOnly = r.tags.any { MemoryContext.normTag(it) == MemoryContext.TAG_LOCAL_ONLY },
            record = r,
        )
    }

    /** The body on one line after [mask], cut to [EXCERPT_MAX_CHARS] (ending in an ellipsis character when cut). */
    fun excerpt(body: String, mask: (String) -> String = { it }): String =
        MemoryContext.cut(mask(body.replace('\n', ' ').replace('\r', ' ').trim()), EXCERPT_MAX_CHARS)

    /** The page title on one line after [mask], at most [MemoryContext.KEY_MAX_CHARS]. */
    fun lineTitle(page: WikiPage, mask: (String) -> String = { it }): String =
        MemoryContext.cut(mask(page.title.replace('\n', ' ').replace('\r', ' ').trim()), MemoryContext.KEY_MAX_CHARS)

    /**
     * The memory block line for [page]: `- <title>: <excerpt>`. [mask] (the Open WebUI block's) applies to
     * the title and body before they are cut, and again to the joined text.
     */
    fun contextLine(page: WikiPage, mask: (String) -> String = { it }): String =
        "- " + mask("${lineTitle(page, mask)}: ${excerpt(page.body, mask)}")
}
