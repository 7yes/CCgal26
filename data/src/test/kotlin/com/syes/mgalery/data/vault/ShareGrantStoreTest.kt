package com.syes.mgalery.data.vault

import java.time.Clock
import java.time.Duration
import java.time.Instant
import java.time.ZoneOffset
import java.util.Collections
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** A clock the test moves by hand. */
internal class MutableClock(private var now: Instant = Instant.parse("2026-12-29T10:00:00Z")) :
    Clock() {
    override fun getZone() = ZoneOffset.UTC

    override fun withZone(zone: java.time.ZoneId?): Clock = this

    override fun instant(): Instant = now

    fun advance(by: Duration) {
        now = now.plus(by)
    }
}

class ShareGrantStoreTest {
    private val clock = MutableClock()

    private fun store(cap: Int = 100) = ShareGrantStore(clock::millis, Duration.ofMinutes(10), cap)

    private fun ShareGrantStore.grant(id: Long): String =
        issue(id, "name-$id.jpg", "image/jpeg", id * 10)

    @Test
    fun `a token resolves to exactly the item it was issued for`() {
        val store = store()
        val a = store.grant(-1)
        val b = store.grant(-2)

        val grantA = checkNotNull(store.lookup(a))
        assertEquals(-1L, grantA.itemId)
        assertEquals("name--1.jpg", grantA.name)
        assertEquals("image/jpeg", grantA.mimeType)
        assertEquals(-10L, grantA.size)
        assertEquals(-2L, checkNotNull(store.lookup(b)).itemId)
    }

    @Test
    fun `tokens are unique, unguessable in shape and url safe`() {
        val store = store(cap = 5_000)
        val tokens = (1L..2_000L).map { store.grant(-it) }

        assertEquals(2_000, tokens.toSet().size)
        // 128 random bits in base64url without padding: 22 characters.
        assertTrue(
            tokens.all {
                it.length == 22 &&
                    it.all { c -> c.isLetterOrDigit() || c == '-' || c == '_' }
            },
        )
    }

    @Test
    fun `one item shared twice gets two different tokens`() {
        val store = store()
        assertNotEquals(store.grant(-7), store.grant(-7))
    }

    @Test
    fun `an unknown or malformed token resolves to nothing`() {
        val store = store()
        store.grant(-1)

        assertNull(store.lookup("AAAAAAAAAAAAAAAAAAAAAA"))
        assertNull(store.lookup(""))
        assertNull(store.lookup("../../etc/passwd"))
        assertNull(store.lookup("a".repeat(500)))
        assertNull(store.lookup("-1"))
    }

    @Test
    fun `a grant is valid for ten minutes from creation, not a millisecond more`() {
        val store = store()
        val token = store.grant(-1)

        clock.advance(Duration.ofMinutes(10).minusMillis(1))
        assertNotNull(store.lookup(token))

        clock.advance(Duration.ofMillis(1))
        assertNull(store.lookup(token))
    }

    @Test
    fun `looking a grant up does not extend it`() {
        val store = store()
        val token = store.grant(-1)
        repeat(9) {
            clock.advance(Duration.ofMinutes(1))
            assertNotNull(store.lookup(token))
        }
        clock.advance(Duration.ofMinutes(1))
        assertNull(store.lookup(token))
    }

    @Test
    fun `the store is bounded and evicts expired grants before live ones`() {
        val store = store(cap = 3)
        val old = store.grant(-1)
        clock.advance(Duration.ofMinutes(11))
        val live1 = store.grant(-2)
        val live2 = store.grant(-3)
        // Full of one expired and two live ones: the expired one goes, no live grant is lost.
        val live3 = store.grant(-4)

        assertEquals(3, store.size)
        assertNull(store.lookup(old))
        assertNotNull(store.lookup(live1))
        assertNotNull(store.lookup(live2))
        assertNotNull(store.lookup(live3))
    }

    @Test
    fun `when every grant is live the oldest goes and the size never exceeds the cap`() {
        val store = store(cap = 3)
        val first = store.grant(-1)
        val second = store.grant(-2)
        val third = store.grant(-3)
        val fourth = store.grant(-4)

        assertEquals(3, store.size)
        assertNull(store.lookup(first))
        assertNotNull(store.lookup(second))
        assertNotNull(store.lookup(third))
        assertNotNull(store.lookup(fourth))
        repeat(50) { store.grant(-100L - it) }
        assertEquals(3, store.size)
    }

    @Test
    fun `revoking items drops only their grants`() {
        val store = store()
        val a1 = store.grant(-1)
        val a2 = store.grant(-1)
        val b = store.grant(-2)
        val c = store.grant(-3)

        store.revoke(listOf(-1L, -3L))

        assertNull(store.lookup(a1))
        assertNull(store.lookup(a2))
        assertNull(store.lookup(c))
        assertNotNull(store.lookup(b))
    }

    @Test
    fun `clear wipes everything`() {
        val store = store()
        val token = store.grant(-1)
        store.clear()

        assertNull(store.lookup(token))
        assertEquals(0, store.size)
    }

    @Test
    fun `a new store knows nothing of another one (a process death wipes the grants)`() {
        val first = store()
        val token = first.grant(-1)

        assertNull(store().lookup(token))
    }

    @Test
    fun `concurrent issuing and looking up is safe and keeps the bound`() {
        val store = store(cap = 50)
        val pool = Executors.newFixedThreadPool(8)
        val start = CountDownLatch(1)
        val failures = Collections.synchronizedList(mutableListOf<Throwable>())
        val done = CountDownLatch(8)
        repeat(8) { t ->
            pool.execute {
                try {
                    start.await()
                    repeat(500) { i ->
                        val token = store.grant(-(t * 1_000L + i))
                        store.lookup(token)
                        if (i % 7 == 0) store.revoke(listOf(-(t * 1_000L + i)))
                        assertTrue(store.size <= 50)
                    }
                } catch (e: Throwable) {
                    failures += e
                } finally {
                    done.countDown()
                }
            }
        }
        start.countDown()
        assertTrue(done.await(30, TimeUnit.SECONDS))
        pool.shutdown()

        assertTrue(failures.joinToString { it.toString() }, failures.isEmpty())
        assertFalse(store.size > 50)
    }
}
