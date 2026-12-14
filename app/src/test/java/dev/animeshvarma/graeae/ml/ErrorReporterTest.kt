package dev.animeshvarma.graeae.ml

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class ErrorReporterTest {

    private val queue = ArrayDeque<() -> Unit>()
    private val delivered = mutableListOf<String>()
    private val reporter = ErrorReporter { delta -> queue.addLast(delta) }

    private fun drain() {
        while (queue.isNotEmpty()) queue.removeFirst().invoke()
    }

    @Test
    fun `reports once while active`() {
        reporter.open()
        reporter.report("first") { delivered += it }
        reporter.report("second") { delivered += it }
        drain()
        assertEquals(listOf("first"), delivered)
        assertTrue(queue.isEmpty())
    }

    @Test
    fun `an error reported after stop is ignored`() {
        reporter.open()
        reporter.close()
        reporter.report("late") { delivered += it }
        drain()
        assertTrue(delivered.isEmpty())
    }

    @Test
    fun `an error delivered after stop is dropped`() {
        reporter.open()
        reporter.report("late") { delivered += it }
        // The callback was dispatched but has not run; the user stops first.
        reporter.close()
        drain()
        assertTrue(delivered.isEmpty())
    }

    @Test
    fun `reopening allows a new session to report`() {
        reporter.open()
        reporter.report("old") { delivered += it }
        drain()
        reporter.close()
        reporter.open()
        reporter.report("new") { delivered += it }
        drain()
        assertEquals(listOf("old", "new"), delivered)
    }
}
