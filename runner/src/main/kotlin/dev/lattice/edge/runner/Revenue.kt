package dev.lattice.edge.runner

/**
 * One income record, ported from Runner Studio's revenue.py and tightened: an amount is a finite
 * number, 0 or more; it names its source; and only a person (never a seat) may review it.
 */
data class RevenueRecord(
    val id: String,
    val amount: Double,
    val currency: String,
    val source: String,
    val earnedOn: String,
    val status: String = "proposed",
    val reviewer: String? = null,
    val decision: String? = null,
)

object RevenueRules {
    private val DATE = Regex("""\d{4}-\d{2}-\d{2}""")
    private val CURRENCY = Regex("[A-Z]{3}")

    /** Every problem with [r], or an empty list. */
    fun problems(r: RevenueRecord, seats: Set<String> = emptySet()): List<String> = buildList {
        if (r.id.isBlank()) add("The record has no id.")
        if (!r.amount.isFinite() || r.amount < 0.0) add("The amount must be a finite number, 0 or more.")
        if (!CURRENCY.matches(r.currency)) add("The currency must be a 3-letter code such as USD.")
        if (r.source.isBlank()) add("The record must say where the money came from.")
        if (!DATE.matches(r.earnedOn) || runCatching { java.time.LocalDate.parse(r.earnedOn) }.isFailure) add("The date must be a real day, YYYY-MM-DD.")
        if (r.status != "proposed" && (r.reviewer.isNullOrBlank() || r.decision.isNullOrBlank())) add("Only a reviewed record may leave \"proposed\".")
        if (r.reviewer != null && isSeat(r.reviewer, seats)) add("A seat cannot review income; a person must.")
    }

    private fun isSeat(name: String, seats: Set<String>) = seats.any { it.equals(name.trim(), ignoreCase = true) }

    /** A person's review. It never changes the amount, only the status. */
    fun review(r: RevenueRecord, reviewer: String, accept: Boolean, seats: Set<String> = emptySet()): RevenueRecord {
        require(reviewer.isNotBlank() && !isSeat(reviewer, seats)) { "A person must review income." }
        require(problems(r, seats).isEmpty()) { "Fix the record first: ${problems(r, seats).joinToString(" ")}" }
        return r.copy(status = if (accept) "accepted" else "rejected", reviewer = reviewer, decision = if (accept) "accept" else "reject")
    }
}
