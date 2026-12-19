package net.egork.chelper

import junit.framework.TestCase
import net.egork.chelper.rust.RunSequence
import net.egork.chelper.rust.RustDebugRunner.Companion.After

/**
 * The order in which the runs of a run twice task are debugged: [RunSequence], with what an IDE would say
 * of the runs said from here.
 */
class RunSequenceTest : TestCase() {
    /** A sequence of runs that are known by their names, "run 1" and so on, and what became of it. */
    private class Debug(count: Int, cannotHand: Set<Int> = emptySet(), cannotStart: Set<Int> = emptySet(),
                        val verdicts: MutableMap<Int, After> = mutableMapOf()) {
        val handed = mutableListOf<String>()
        val said = mutableListOf<String>()
        var released = 0
        /** What is to be done where the next run may be started: done when the test says so. */
        val due = ArrayDeque<() -> Unit>()

        val sequence = RunSequence<String>(count,
            // a run is told of by its name, and a copy of it by that name with something after it
            { handed, told -> told == handed || told.startsWith("$handed, copied") },
            { index -> if (index in cannotHand) null else "run ${index + 1}".also { handed.add(it) } },
            { key -> key.removePrefix("run ").toInt() - 1 !in cannotStart },
            { index, code -> verdicts[index] ?: if (code == 0) After.NEXT else After.FAILED },
            { then -> due.addLast(then) },
            { index, how, code -> said.add("run ${index + 1}: $how, $code") },
            { released++ })

        fun later() {
            while (due.isNotEmpty()) {
                due.removeFirst()()
            }
        }
    }

    fun testTheSecondRunFollowsTheFirstThatEndedWell() {
        val debug = Debug(2)
        debug.sequence.debug()
        assertEquals(listOf("run 1"), debug.handed)
        assertFalse(debug.sequence.over)
        // nothing happens until the IDE says the run is over, and then where a run may be started
        debug.sequence.finished("run 1", 0, true)
        assertEquals(listOf("run 1"), debug.handed)
        debug.later()
        assertEquals(listOf("run 1", "run 2"), debug.handed)
        // the last run was handed over: no other is started, and what the runs read is there while it goes on
        assertTrue(debug.sequence.over)
        assertEquals(0, debug.released)
        debug.sequence.finished("run 2", 7, true)
        debug.later()
        assertEquals(1, debug.released)
        assertEquals(emptyList<String>(), debug.said)
        // what is said of a run twice is heard once
        debug.sequence.finished("run 2", 0, true)
        debug.sequence.end()
        assertEquals(1, debug.released)
        assertEquals(listOf("run 1", "run 2"), debug.handed)
    }

    fun testARunThatFailedOrWasStoppedIsTheLast() {
        for ((code, verdict, what) in listOf(Triple(3, null, "run 1: FAILED, 3"), Triple(0, After.STOPPED, "run 1: STOPPED, 0"))) {
            val debug = Debug(2, verdicts = verdict?.let { mutableMapOf(0 to it) } ?: mutableMapOf())
            debug.sequence.debug()
            debug.sequence.finished("run 1", code, true)
            debug.later()
            assertEquals(listOf("run 1"), debug.handed)
            assertEquals(listOf(what), debug.said)
            assertTrue(debug.sequence.over)
            assertEquals(1, debug.released)
        }
    }

    fun testARunThatDidNotStartIsTheLastAndNothingIsSaidOfIt() {
        // the IDE says so
        var debug = Debug(2)
        debug.sequence.debug()
        debug.sequence.finished("run 1", 0, false)
        debug.later()
        assertEquals(listOf(listOf("run 1"), emptyList<String>(), 1), listOf(debug.handed, debug.said, debug.released))
        // or it could not be started, or not even handed over
        debug = Debug(2, cannotStart = setOf(0))
        debug.sequence.debug()
        assertEquals(listOf(listOf("run 1"), true, 1), listOf(debug.handed, debug.sequence.over, debug.released))
        debug = Debug(2, cannotHand = setOf(0))
        debug.sequence.debug()
        assertEquals(listOf(emptyList<String>(), true, 1), listOf(debug.handed, debug.sequence.over, debug.released))
        // a second run that could not be handed over ends it too
        debug = Debug(2, cannotHand = setOf(1))
        debug.sequence.debug()
        debug.sequence.finished("run 1", 0, true)
        debug.later()
        assertEquals(listOf(listOf("run 1"), true, 1), listOf(debug.handed, debug.sequence.over, debug.released))
    }

    fun testADebugThatAnotherTookThePlaceOfStartsNoRun() {
        // while its first run goes on: that run ends well, and no second follows; what it reads stays till then
        var debug = Debug(2)
        debug.sequence.debug()
        debug.sequence.end()
        assertEquals(0, debug.released)
        debug.sequence.finished("run 1", 0, true)
        debug.later()
        assertEquals(listOf(listOf("run 1"), emptyList<String>(), 1), listOf(debug.handed, debug.said, debug.released))
        // or between the end of its first run and the start of its second
        debug = Debug(2)
        debug.sequence.debug()
        debug.sequence.finished("run 1", 0, true)
        debug.sequence.end()
        assertEquals(1, debug.released)
        debug.later()
        assertEquals(listOf("run 1"), debug.handed)
        // or before any run of it: nothing is handed over
        debug = Debug(2)
        debug.sequence.end()
        debug.sequence.debug()
        assertEquals(listOf(emptyList<String>(), 1), listOf(debug.handed, debug.released))
    }

    fun testARunIsKnownByWhatItWasStartedAs() {
        val debug = Debug(2)
        debug.sequence.debug()
        // what is said of the run of another Debug, called the same or otherwise, is not heard
        debug.sequence.finished("run 2", 0, true)
        debug.sequence.finished("a build", 0, true)
        debug.later()
        assertEquals(listOf("run 1"), debug.handed)
        // a copy of the run that its runner made is the run
        debug.sequence.finished("run 1, copied", 0, true)
        debug.later()
        assertEquals(listOf("run 1", "run 2"), debug.handed)
    }

    fun testARunIsStartingUntilTheIdeSaysThatItStarted() {
        val debug = Debug(2)
        assertFalse(debug.sequence.starting)
        debug.sequence.debug()
        // handed over, and not there yet: another Debug of the task is not started meanwhile
        assertTrue(debug.sequence.starting)
        debug.sequence.begun("run 1, copied")
        assertFalse(debug.sequence.starting)
        // from the end of a run that is followed to the start of the one that follows it
        debug.sequence.finished("run 1", 0, true)
        assertTrue(debug.sequence.starting)
        debug.later()
        assertTrue(debug.sequence.starting)
        debug.sequence.begun("run 2")
        assertFalse(debug.sequence.starting)
        debug.sequence.finished("run 2", 0, true)
        assertFalse(debug.sequence.starting)
        // a run that did not start is not starting any more, nor is one that failed followed by one that is
        val failed = Debug(2)
        failed.sequence.debug()
        failed.sequence.finished("run 1", 0, false)
        assertFalse(failed.sequence.starting)
        val ended = Debug(2)
        ended.sequence.debug()
        ended.sequence.begun("run 1")
        ended.sequence.finished("run 1", 9, true)
        ended.later()
        assertFalse(ended.sequence.starting)
    }

    fun testARunTheIdeNeverTellsOfIsNotStartingForGood() {
        var now = 0L
        val handed = mutableListOf<String>()
        var released = 0
        val sequence = RunSequence<String>(2, { a, b -> a == b }, { index -> "run ${index + 1}".also { handed.add(it) } }, { true },
            { _, _ -> After.NEXT }, { it() }, { _, _, _ -> }, { released++ }, 100, { now })
        sequence.debug()
        now = 99
        assertTrue(sequence.starting)
        // nothing was said of it in the time it is given: the task can be debugged anew
        now = 100
        assertFalse(sequence.starting)
        // (the IDE may still be starting it, all the same: a Debug that comes now is called otherwise)
        assertTrue(sequence.launching)
        // what it reads is kept all the same: a debugger that takes long is still to read it
        sequence.end()
        assertEquals(0, released)
        sequence.finished("run 1", 0, true)
        assertEquals(1, released)
    }

    fun testATaskThatLeftOneRunIsDebuggedOnThatRun() {
        val debug = Debug(1)
        debug.sequence.debug()
        assertTrue(debug.sequence.over)
        assertEquals(0, debug.released)
        debug.sequence.finished("run 1", 1, true)
        debug.later()
        assertEquals(listOf(listOf("run 1"), emptyList<String>(), 1), listOf(debug.handed, debug.said, debug.released))
    }
}
