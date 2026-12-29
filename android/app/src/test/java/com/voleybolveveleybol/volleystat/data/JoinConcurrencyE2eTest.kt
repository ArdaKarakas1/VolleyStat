package com.voleybolveveleybol.volleystat.data

import com.voleybolveveleybol.volleystat.TestAccounts
import com.voleybolveveleybol.volleystat.model.AttemptState
import com.voleybolveveleybol.volleystat.model.Decision
import com.voleybolveveleybol.volleystat.model.InviteInfo
import com.voleybolveveleybol.volleystat.model.InviteState
import com.voleybolveveleybol.volleystat.model.JoinAttempt
import com.voleybolveveleybol.volleystat.model.LinkRef
import com.voleybolveveleybol.volleystat.model.Seat
import com.voleybolveveleybol.volleystat.model.SeatCount
import com.voleybolveveleybol.volleystat.model.SeatCounts
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.util.UUID
import java.util.concurrent.Callable
import java.util.concurrent.CompletableFuture
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.TimeoutException

/**
 * A hundred people tap the invite of one team in the same moment, against a running VolleyStat backend (server 0.11).
 * Each of them has a thread and a client of their own, so the app's HTTP calls and its reading of the answers go
 * through the burst that a message in a crowded chat group brings. The server's own tests check the order of arrival;
 * a phone can not see it.
 *
 * Skipped unless VOLLEYSTAT_E2E_URL is set; the server runs with VOLLEYSTAT_SIGNUP=open, as CI starts it. The test
 * opens 101 e2e_ accounts and deletes them at the end with the team.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class JoinConcurrencyE2eTest {
    private companion object {
        const val PEOPLE = 100
        /** The free seats of each type: the captain has one of the six starter seats. */
        const val FREE = 5
        /** Registrations and deletions at a time. The server checks two passwords at once and lets sixteen more wait. */
        const val AT_A_TIME = 8
    }

    private val url = System.getenv("VOLLEYSTAT_E2E_URL")
    private val opened = CopyOnWriteArrayList<Pair<SignedIn, String>>()
    private val phones = Executors.newFixedThreadPool(PEOPLE)
    private var team: Pair<ApiClient, String>? = null

    @Before fun needsABackend() = assumeTrue("needs VOLLEYSTAT_E2E_URL", url != null)

    @After fun deleteTheTeamAndTheAccounts() {
        // Without its team every attempt is gone, so a poll that still waits after a failure ends.
        team?.let { (captain, id) -> runCatching { captain.deleteTeam(id) } }
        phones.shutdown()
        inParallel(opened) { (account, password) -> TestAccounts.deleteOnBackend(url!!, account, password) }
        assertTrue("a phone still waits for the server", phones.awaitTermination(30, TimeUnit.SECONDS))
    }

    private fun <T, R> inParallel(items: List<T>, call: (T) -> R): List<R> {
        val workers = Executors.newFixedThreadPool(AT_A_TIME)
        return try {
            workers.invokeAll(items.map { Callable { call(it) } }).map { it.get() }
        } finally {
            workers.shutdown()
        }
    }

    private fun account(link: LinkRef? = null): ApiClient {
        val (account, password) = TestAccounts.registerOnBackend(url!!, link)
        opened += account to password
        return ApiClient(url, token = account.token)
    }

    /** One person's phone: it claims a seat, shows an offer as soon as it reads one, and polls until the attempt is over. */
    private class Phone(val api: ApiClient) {
        val claimed = CompletableFuture<JoinAttempt>()
        val offered = CompletableFuture<JoinAttempt>()
        /** The offered seat, once the server took the acknowledgement and keeps the seat for this person. */
        val kept = CompletableFuture<JoinAttempt>()
        val over = CompletableFuture<JoinAttempt>()

        fun join(link: LinkRef) = try {
            var seen = api.claim(link)
            claimed.complete(seen)
            while (seen.state.open) {
                if (seen.pollLimited) Thread.sleep(1_000)
                seen = if (seen.state == AttemptState.OFFERED) {
                    offered.complete(seen)
                    api.acknowledge(seen.id).also(kept::complete)
                } else {
                    api.attempt(seen.id, seen.view, waitSeconds = 15)
                }
            }
            over.complete(seen)
        } catch (error: Throwable) {
            // Whoever waits for this phone learns why it stopped.
            listOf(claimed, offered, kept, over).forEach { it.completeExceptionally(error) }
        }
    }

    /** What a phone reads within half a minute. A failure names what never came. */
    private fun <T> CompletableFuture<T>.soon(what: String): T = try {
        get(30, TimeUnit.SECONDS)
    } catch (_: TimeoutException) {
        throw AssertionError("30 seconds passed without $what")
    }

    @Test fun aHundredPhonesClaimTenSeatsAtOnceAndNobodyGetsASeatTwice() {
        val captain = account()
        val id = UUID.randomUUID().toString()
        val made = captain.putTeam(id, "E2E Kalabalık Spor", FREE, Seat.STARTER, null, null).first
        team = captain to id
        assertEquals(listOf(FREE, FREE), listOf(made.seats.starter.left, made.seats.substitute.left))
        // The first half opens the accounts with the token of the invite, the second half with its code.
        val links = listOf(LinkRef.Token(made.invite!!.token!!), LinkRef.Code(made.invite!!.code!!))
        val people = inParallel(List(PEOPLE) { it }) { number -> Phone(account(links[number * 2 / PEOPLE])) }

        // Everybody taps at once.
        val ready = CountDownLatch(PEOPLE)
        val go = CountDownLatch(1)
        people.forEachIndexed { number, phone ->
            phones.execute {
                ready.countDown()
                go.await()
                phone.join(links[number % 2])
            }
        }
        assertTrue(ready.await(30, TimeUnit.SECONDS))
        val started = System.nanoTime()
        go.countDown()
        val first = people.associateWith { it.claimed.soon("the answer to a claim") }
        println("JoinConcurrencyE2eTest: $PEOPLE claims answered in ${TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - started)} ms")

        // Ten people decide on a seat, five of each type, and the others stand in one queue without a gap or a double place.
        assertEquals("every person has an attempt of their own", PEOPLE, first.values.map { it.id }.toSet().size)
        assertEquals(mapOf(AttemptState.HOLDING to 2 * FREE, AttemptState.WAITING to PEOPLE - 2 * FREE), first.values.groupingBy { it.state }.eachCount())
        val deciding = first.filterValues { it.state == AttemptState.HOLDING }
        assertEquals(mapOf(Seat.STARTER to FREE, Seat.SUBSTITUTE to FREE), deciding.values.groupingBy { it.seat }.eachCount())
        assertTrue(deciding.values.all { it.decisionRemainingMs!! in 1..10_000 })
        val queue = first.filterValues { it.state == AttemptState.WAITING }.entries.sortedBy { it.value.ahead }.map { it.key }
        assertEquals(List(PEOPLE - 2 * FREE) { it }, queue.map { first.getValue(it).ahead })

        // The last person in the queue leaves it, which moves nobody else.
        val leaver = queue.last()
        leaver.api.leaveAttempt(first.getValue(leaver).id)
        assertEquals(AttemptState.LEFT, leaver.over.soon("the end of the attempt that its person left").state)

        // Nine of the ten accept and one gives a starter seat back.
        val refuser = deciding.entries.first { it.value.seat == Seat.STARTER }.key
        val answers = inParallel(deciding.entries.toList()) { (phone, held) ->
            held to phone.api.decide(held.id, if (phone === refuser) Decision.REJECT else Decision.ACCEPT)
        }
        assertEquals(mapOf(AttemptState.JOINED to 2 * FREE - 1, AttemptState.REJECTED to 1), answers.groupingBy { (_, answer) -> answer.state }.eachCount())
        answers.forEach { (held, answer) ->
            assertEquals("the seat stays the one the server kept", held.seat, answer.seat)
            assertEquals(true, answer.outcome!!.decidedHere)
        }

        // The freed starter seat goes to the head of the queue, whose phone learns it from the poll that was waiting.
        val head = queue.first()
        val offer = head.offered.soon("an offer to the head of the queue")
        assertEquals(Seat.STARTER, offer.seat)
        // An offer lasts eight seconds. Without the change that wakes the poll the phone would read it only when the server
        // answers every poll after three quiet seconds.
        assertTrue("${offer.offerRemainingMs} ms of the offer are left", offer.offerRemainingMs!! in 6_000..8_000)
        val held = head.kept.soon("the seat that the head acknowledged")
        assertEquals(listOf(AttemptState.HOLDING, Seat.STARTER), listOf(held.state, held.seat))
        assertEquals(AttemptState.JOINED, head.api.decide(held.id, Decision.ACCEPT).state)
        assertEquals(Seat.STARTER, head.over.soon("the end of the attempt that the head accepted").seat)

        // With the last seat the team is full: every other phone reads so, and none of them was ever offered a seat.
        queue.drop(1).dropLast(1).forEach { phone ->
            val end = phone.over.soon("the end of the queue of a full team")
            assertEquals(AttemptState.CLOSED, end.state)
            assertEquals("FULL", end.reason)
            assertNull(end.seat)
            assertFalse(end.linkLive)
            assertFalse(phone.offered.isDone)
        }
        val full = captain.team(id)
        assertEquals(SeatCounts(SeatCount(6, 6, 0, 0), SeatCount(FREE, FREE, 0, 0)), full.seats)
        assertEquals("the captain and the ten who joined", 2 * FREE + 1, full.members.map { it.userId }.toSet().size)
        assertEquals(2 * FREE, full.newJoins)
        assertEquals(0, full.waiting)
        assertEquals(InviteInfo(InviteState.CLOSED, "FULL", made.invite!!.expiresAt), full.invite)
    }
}
