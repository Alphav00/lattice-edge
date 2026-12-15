package dev.lattice.edge.graph

/**
 * Marks the Phi graph contract as provisional.
 *
 * The contract is new and has one consumer, `:tui`. Kotlin's opt-in rules make every use visible,
 * so a later change to the contract cannot break a caller by surprise: the caller already carries
 * an `@OptIn` and a review step.
 */
@RequiresOptIn(
    message = "The Phi graph contract is provisional and may change.",
    level = RequiresOptIn.Level.WARNING,
)
@Retention(AnnotationRetention.BINARY)
@Target(
    AnnotationTarget.CLASS,
    AnnotationTarget.FUNCTION,
    AnnotationTarget.PROPERTY,
    AnnotationTarget.TYPEALIAS,
)
annotation class ExperimentalPhiApi
