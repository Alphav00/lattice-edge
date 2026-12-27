package dev.lattice.edge.context

/**
 * Explicit, fail-closed adapter between prefixed **Board v0.2.4** legacy aliases (`V024:*`)
 * and the final locked global **`agent-dispatch-contracts.v2.2`** seat enum:
 * `S1_BUILDER`, `S2_DEBUGGER`, `S3_RESEARCHER`, `S4_AUDITOR`, `S5_WEAVER`,
 * `S6_ORCHESTRATOR`, `HUMAN_AUTHORITY`.
 *
 * FINAL LOCKED RULING:
 * - Legacy v0.2.4 aliases REQUIRE the exact `V024:` prefix.
 * - Bare legacy tokens such as `OPERATOR`, `agent_a`, `s1`, or `SHIPPER` fail closed as `UNKNOWN_SEAT`.
 * - Non-equivalent v0.2.4 spots (`V024:s1`/`ARCHITECT`, `V024:s5`/`SHIPPER`, `V024:s6`/`OPERATOR`)
 *   map strictly to dedicated non-v2.2 routes and never silently merge into canonical v2.2 seats.
 */
object BoardV024SeatAdapter {
    const val LEGACY_PREFIX = "V024:"
    const val UNKNOWN_SEAT_CODE = "UNKNOWN_SEAT"

    enum class BoardV024Seat(val boardId: String, val boardLabel: String) {
        S1("s1", "S1 ARCHITECT"),
        S2("s2", "S2 BUILDER"),
        S3("s3", "S3 RESEARCHER"),
        S4("s4", "S4 AUDITOR"),
        S5("s5", "S5 SHIPPER"),
        S6("s6", "S6 OPERATOR"),
        HUMAN("human", "HUMAN_AUTHORITY"),
    }

    sealed class SeatRoute {
        data class CanonicalV22Dispatch(
            val boardSeat: BoardV024Seat,
            val dispatchSeatId: String,
        ) : SeatRoute()

        data class NonV22BoardRoute(
            val boardSeat: BoardV024Seat,
            val routeKey: String,
            val reason: String,
        ) : SeatRoute()
    }

    val BOARD_TO_DISPATCH_V22: Map<BoardV024Seat, String> = linkedMapOf(
        BoardV024Seat.S2 to "S1_BUILDER",
        BoardV024Seat.S3 to "S3_RESEARCHER",
        BoardV024Seat.S4 to "S4_AUDITOR",
        BoardV024Seat.HUMAN to "HUMAN_AUTHORITY",
    )

    val DISPATCH_V22_TO_BOARD: Map<String, BoardV024Seat> = linkedMapOf(
        "S1_BUILDER" to BoardV024Seat.S2,
        "S3_RESEARCHER" to BoardV024Seat.S3,
        "S4_AUDITOR" to BoardV024Seat.S4,
        "HUMAN_AUTHORITY" to BoardV024Seat.HUMAN,
    )

    val NON_V22_BOARD_ROUTES: Map<BoardV024Seat, SeatRoute.NonV22BoardRoute> = linkedMapOf(
        BoardV024Seat.S1 to SeatRoute.NonV22BoardRoute(
            boardSeat = BoardV024Seat.S1,
            routeKey = "board.v024/architect",
            reason = "ARCHITECT is a legacy Board v0.2.4 spot with no canonical v2.2 seat",
        ),
        BoardV024Seat.S5 to SeatRoute.NonV22BoardRoute(
            boardSeat = BoardV024Seat.S5,
            routeKey = "board.v024/shipper",
            reason = "SHIPPER is a legacy Board v0.2.4 spot with no canonical v2.2 seat",
        ),
        BoardV024Seat.S6 to SeatRoute.NonV22BoardRoute(
            boardSeat = BoardV024Seat.S6,
            routeKey = "board.v024/operator",
            reason = "OPERATOR is a legacy Board v0.2.4 spot with no canonical v2.2 seat",
        ),
    )

    val DIVERGENT_UNMAPPED_DISPATCH_SEATS: Set<String> = setOf(
        "S2_DEBUGGER",
        "S5_WEAVER",
        "S6_ORCHESTRATOR",
    )

    private val PREFIXED_TOKEN_MAP: Map<String, BoardV024Seat> = linkedMapOf(
        "s1" to BoardV024Seat.S1,
        "architect" to BoardV024Seat.S1,
        "s2" to BoardV024Seat.S2,
        "builder" to BoardV024Seat.S2,
        "s3" to BoardV024Seat.S3,
        "researcher" to BoardV024Seat.S3,
        "s4" to BoardV024Seat.S4,
        "auditor" to BoardV024Seat.S4,
        "s5" to BoardV024Seat.S5,
        "shipper" to BoardV024Seat.S5,
        "s6" to BoardV024Seat.S6,
        "operator" to BoardV024Seat.S6,
        "human" to BoardV024Seat.HUMAN,
        "human_authority" to BoardV024Seat.HUMAN,
    )

    /**
     * Resolves a strictly `V024:`-prefixed legacy Board alias.
     * Bare aliases (`OPERATOR`, `agent_a`, `s1`, etc.) fail closed with `UNKNOWN_SEAT`.
     */
    fun resolveRoute(rawAlias: String): SeatRoute {
        val trimmed = rawAlias.trim()
        if (!trimmed.startsWith(LEGACY_PREFIX)) {
            throw IllegalArgumentException(
                "$UNKNOWN_SEAT_CODE: legacy alias '$rawAlias' must carry '$LEGACY_PREFIX' prefix",
            )
        }
        val token = trimmed.removePrefix(LEGACY_PREFIX).trim().lowercase()
        val seat = PREFIXED_TOKEN_MAP[token]
            ?: throw IllegalArgumentException(
                "$UNKNOWN_SEAT_CODE: unknown Board v0.2.4 alias '$rawAlias'",
            )
        BOARD_TO_DISPATCH_V22[seat]?.let { dispatchId ->
            return SeatRoute.CanonicalV22Dispatch(boardSeat = seat, dispatchSeatId = dispatchId)
        }
        return NON_V22_BOARD_ROUTES[seat]
            ?: throw IllegalArgumentException(
                "$UNKNOWN_SEAT_CODE: no route defined for '${seat.boardId}'",
            )
    }

    /**
     * Strict canonical v2.2 lookup: requires `V024:*` prefix and refuses non-v2.2 routes
     * (`V024:s1`, `V024:s5`, `V024:s6`) and unknown/bare IDs.
     */
    fun toDispatchSeat(rawAlias: String): String = when (val route = resolveRoute(rawAlias)) {
        is SeatRoute.CanonicalV22Dispatch -> route.dispatchSeatId
        is SeatRoute.NonV22BoardRoute -> throw IllegalArgumentException(
            "NAMESPACE_DIVERGENCE: ${route.boardSeat.boardLabel} uses non-v2.2 route '${route.routeKey}'",
        )
    }

    fun toBoardSeat(dispatchSeat: String): BoardV024Seat {
        val norm = dispatchSeat.trim()
        return DISPATCH_V22_TO_BOARD[norm]
            ?: throw IllegalArgumentException(
                "$UNKNOWN_SEAT_CODE: dispatch v2.2 seat '$dispatchSeat' has no Board v0.2.4 equivalent",
            )
    }
}
