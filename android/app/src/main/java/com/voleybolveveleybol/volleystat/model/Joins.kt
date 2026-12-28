package com.voleybolveveleybol.volleystat.model

/**
 * Joining a team through its invite, as the server tells it (docs/API_V1.md section 10, Katılma). The server alone
 * decides who gets a seat and in which order; the app sends what the person does and shows what the server answers.
 */

/**
 * A share link by its token or by its code. Whoever has one of them can join, so neither prints itself and a log line
 * that holds a [LinkRef] gives nothing away.
 */
sealed interface LinkRef {
    /** The long one, made for an address that a person taps. */
    data class Token(val token: String) : LinkRef {
        override fun toString() = "Token(<hidden>)"
    }
    /** The short one, made to be read out and typed. The server ignores its case, spaces and hyphens. */
    data class Code(val code: String) : LinkRef {
        override fun toString() = "Code(<hidden>)"
    }
}

/** Whether people can still join through an invite. */
enum class InviteState { LIVE, CLOSED }

/**
 * The newest invite of a team, for its captain only. [closedReason] is the server's word for why it closed (`RENEWED`,
 * `CLOSED`, `EXPIRED` or `FULL`) and null while it is live. [token] and [code] stand only in the answer that made the
 * invite and are null in every later one: the server stores neither.
 */
data class InviteInfo(val state: InviteState, val closedReason: String?, val expiresAt: String, val token: String? = null, val code: String? = null) {
    /** Printed, an invite says whether it has its secrets and never shows them. */
    override fun toString() = "InviteInfo(state=$state, closedReason=$closedReason, expiresAt=$expiresAt, " +
        "token=${if (token == null) "none" else "<hidden>"}, code=${if (code == null) "none" else "<hidden>"})"
}

/**
 * Where an attempt to join stands. An attempt that is no longer [open] never opens again. A person reaches a state that
 * [hasSeat] only with a seat, so the server always names its type there. After the other ends an attempt can have one too:
 * its invite closed while the person decided.
 */
enum class AttemptState(val open: Boolean = false, val hasSeat: Boolean = false) {
    /** In the queue. The person keeps the place as long as the phone polls. */
    WAITING(open = true),
    /** A seat came free and the server offers it to this person. The phone acknowledges to start the time to decide. */
    OFFERED(open = true, hasSeat = true),
    /** The server keeps a seat for this person, who decides now. */
    HOLDING(open = true, hasSeat = true),
    /** The person took the seat and is a member. */
    JOINED(hasSeat = true),
    /** The person gave the seat back. */
    REJECTED(hasSeat = true),
    /** No decision reached the server in time. */
    EXPIRED(hasSeat = true),
    /** The phone never acknowledged the offer. */
    SKIPPED(hasSeat = true),
    /** The server heard nothing from the waiting phone for too long. */
    DROPPED,
    /** The person left the queue. */
    LEFT,
    /** The server ended the attempt: the team is full, the invite ended, or the person is in too many teams. */
    CLOSED,
}

/** What a person who holds a seat answers. [TIMEOUT] is the phone's own report that its countdown ended. */
enum class Decision { ACCEPT, REJECT, TIMEOUT }

/** The team an attempt leads to, with what a person who is not a member yet may see of it. */
data class JoinTarget(val poolId: String, val teamId: String, val name: String, val tag: String, val logoVersion: Int?, val schedule: Schedule?)

/**
 * How an attempt ended. [decidedHere] says whether this phone's session decided, and is null when nobody did. When the
 * attempt expired although the person accepted, [lateAccept] says that the ACCEPT reached the server after the time was
 * over, and [acceptArrivedInTime] that it reached the server before. [offerWindowS] is how many seconds an offer that
 * nobody acknowledged stood open, for [AttemptState.SKIPPED] only.
 */
data class AttemptOutcome(val decidedHere: Boolean?, val lateAccept: Boolean, val acceptArrivedInTime: Boolean, val offerWindowS: Int?)

/**
 * A person's attempt to join a team, as the server answers a claim, an acknowledgement, a decision and a poll.
 *
 * Each state brings its own number: [ahead] (the people in front) while WAITING, [offerRemainingMs] while OFFERED,
 * [decisionRemainingMs] while HOLDING, and [outcome] once the attempt is over. The others are null. Both times were
 * left when the server answered, [waitedMs] after the request reached it. A countdown therefore starts at the moment
 * the phone sent the request and lasts for the sum of the two, whatever the clock of the phone says.
 *
 * [seat] is the type of the seat the server offered or kept, and null while the person waits. [reason] is the server's
 * word for why the attempt ended, null where the state says it all. [linkLive] is false once the invite the person came
 * through has ended. [view] goes back to the server with the next poll, which then answers when something changed; the
 * app reads nothing in it. With [pollLimited] the server answered although nothing had changed, because too many polls
 * were waiting already, and the next one goes a second later.
 */
data class JoinAttempt(
    val id: String,
    val state: AttemptState,
    val reason: String?,
    val seat: Seat?,
    val target: JoinTarget,
    val seats: SeatCounts,
    val ahead: Int?,
    val offerRemainingMs: Long?,
    val decisionRemainingMs: Long?,
    val outcome: AttemptOutcome?,
    val linkLive: Boolean,
    val view: String,
    val waitedMs: Long,
    /** The server's clock in milliseconds since 1970 at the moment of the answer. */
    val serverTime: Long,
    val pollLimited: Boolean = false,
)
