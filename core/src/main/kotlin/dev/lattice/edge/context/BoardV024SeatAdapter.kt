package dev.lattice.edge.context

/**
 * Explicit, fail-closed adapter between **Board v0.2.4** seat IDs/labels
 * (`s1..s6`: `S1 ARCHITECT`, `S2 BUILDER`, `S3 RESEARCHER`, `S4 AUDITOR`,
 * `S5 SHIPPER`, `S6 OPERATOR`) and **`agent-dispatch-contracts.v2.2`**
 * canonical dispatch seats (`S1_ARCHITECT`, `S2_BUILDER`, `S3_OPERATOR`,
 * `S4_AUDITOR`, `S5_WEAVER`, `S6_SCRIBE`, `HUMAN_AUTHORITY`).
 *
 * CRITICAL NAMESPACE RULE: Do NOT silently merge these namespaces.
 * - Board `s3` (`S3 RESEARCHER`) != dispatch `S3_OPERATOR` -> dedicated non-v2.2 route `board.v024/researcher`
 * - Board `s5` (`S5 SHIPPER`) != dispatch `S5_WEAVER` -> dedicated non-v2.2 route `board.v024/shipper`
 * - Board `s6` (`S6 OPERATOR`) maps to dispatch `S3_OPERATOR` (NOT `S6_SCRIBE`)
 *
 * Any unmapped or unknown seat ID fails closed with [IllegalArgumentException].
 */
object BoardV024SeatAdapter {
    enum class BoardV024Seat(val boardId: String, val boardLabel: String) {
        S1("s1", "S1 ARCHITECT"),
        S2("s2", "S2 BUILDER"),
        S3("s3", "S3 RESEARCHER"),
        S4("s4", "S4 AUDITOR"),
        S5("s5", "S5 SHIPPER"),
        S6("s6", "S6 OPERATOR"),
        HUMAN("human", "HUMAN_AUTHORITY"),
    }

    /**
     * Explicit routing result keeping canonical `agent-dispatch-contracts.v2.2` seats
     * strictly separate from dedicated non-v2.2 Board routes.
     */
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
        BoardV024Seat.S1 to "S1_ARCHITECT",
        BoardV024Seat.S2 to "S2_BUILDER",
        BoardV024Seat.S4 to "S4_AUDITOR",
        BoardV024Seat.S6 to "S3_OPERATOR",
        BoardV024Seat.HUMAN to "HUMAN_AUTHORITY",
    )

    val DISPATCH_V22_TO_BOARD: Map<String, BoardV024Seat> = linkedMapOf(
        "S1_ARCHITECT" to BoardV024Seat.S1,
        "S2_BUILDER" to BoardV024Seat.S2,
        "S3_OPERATOR" to BoardV024Seat.S6,
        "S4_AUDITOR" to BoardV024Seat.S4,
        "HUMAN_AUTHORITY" to BoardV024Seat.HUMAN,
    )

    val NON_V22_BOARD_ROUTES: Map<BoardV024Seat, SeatRoute.NonV22BoardRoute> = linkedMapOf(
        BoardV024Seat.S3 to SeatRoute.NonV22BoardRoute(
            boardSeat = BoardV024Seat.S3,
            routeKey = "board.v024/researcher",
            reason = "RESEARCHER is a Board v0.2.4 spot with no canonical agent-dispatch-contracts.v2.2 seat",
        ),
        BoardV024Seat.S5 to SeatRoute.NonV22BoardRoute(
            boardSeat = BoardV024Seat.S5,
            routeKey = "board.v024/shipper",
            reason = "SHIPPER is a Board v0.2.4 spot with no canonical agent-dispatch-contracts.v2.2 seat",
        ),
    )

    val DIVERGENT_UNMAPPED_DISPATCH_SEATS: Set<String> = setOf(
        "S5_WEAVER",
        "S6_SCRIBE",
    )

    /**
     * Routes any known Board v0.2.4 seat ID to either a canonical v2.2 dispatch seat
     * or a dedicated non-v2.2 Board route. Unknown IDs fail closed.
     */
    fun resolveRoute(boardId: String): SeatRoute {
        val norm = boardId.trim().lowercase()
        val seat = BoardV024Seat.entries.firstOrNull { it.boardId == norm }
            ?: throw IllegalArgumentException("UNMAPPED_BOARD_SEAT: unknown Board v0.2.4 seat '$boardId'")
        BOARD_TO_DISPATCH_V22[seat]?.let { dispatchId ->
            return SeatRoute.CanonicalV22Dispatch(boardSeat = seat, dispatchSeatId = dispatchId)
        }
        return NON_V22_BOARD_ROUTES[seat]
            ?: throw IllegalArgumentException("UNMAPPED_BOARD_SEAT: no route defined for '${seat.boardId}'")
    }

    /**
     * Strict canonical v2.2 lookup: refuses non-v2.2 Board routes (`s3`, `s5`) and unknown IDs
     * so Board spots are never silently merged into dispatch v2.2 seats.
     */
    fun toDispatchSeat(boardId: String): String = when (val route = resolveRoute(boardId)) {
        is SeatRoute.CanonicalV22Dispatch -> route.dispatchSeatId
        is SeatRoute.NonV22BoardRoute -> throw IllegalArgumentException(
            "NAMESPACE_DIVERGENCE: Board v0.2.4 ${route.boardSeat.boardId} (${route.boardSeat.boardLabel}) uses non-v2.2 route '${route.routeKey}'"
        )
    }

    fun toBoardSeat(dispatchSeat: String): BoardV024Seat {
        val norm = dispatchSeat.trim()
        return DISPATCH_V22_TO_BOARD[norm]
            ?: throw IllegalArgumentException(
                "UNMAPPED_DISPATCH_SEAT: dispatch v2.2 seat '$dispatchSeat' has no Board v0.2.4 equivalent"
            )
    }
}
