package net.egork.chelper.rust

import net.egork.chelper.rust.RustDebugRunner.Companion.After
import java.util.concurrent.CopyOnWriteArrayList

/**
 * The runs of the solution of a run twice task, debugged one after the other: the next one is handed to its
 * debugger when the one before it has ended well, and a run that failed, was stopped or did not start is the
 * last. It is over when no run is started any more ([end] says so from outside: another Debug has taken its
 * place), and what it holds is released once it is over and none of its runs is there.
 *
 * Nothing of the IDE is in it: a run is known by what it was handed over as, [E], and what the IDE says of
 * its runs comes in through [begun] and [finished].
 *
 * @param count how many runs there are
 * @param same whether what the IDE tells of is the run that was handed over as that: not the same object,
 *     which is the run for certain, but a copy of it that the run was started as
 * @param hand hands the run of that index to its debugger: what it is known by from then on, or nothing if
 *     it could not be handed over, which `hand` has said then
 * @param start starts what was handed over: whether it did, having said so if it did not
 * @param after what comes after the run of that index, not the last, that ended with that code
 * @param later does a thing where the next run may be started, if it still can be
 * @param last is told the run after which none was debugged though there was one, why, and how it ended
 * @param released is told, once, that the sequence is over and no run of it is there any more
 * @param patience for how long, in nanoseconds, a run that was handed over is taken to be starting while the
 *     IDE says nothing of it: one it never tells of does not keep the task from being debugged for good
 * @param clock the time, in nanoseconds
 */
class RunSequence<E : Any>(
    private val count: Int,
    private val same: (handed: E, told: E) -> Boolean,
    private val hand: (index: Int) -> E?,
    private val start: (E) -> Boolean,
    private val after: (index: Int, code: Int) -> After,
    private val later: (() -> Unit) -> Unit,
    private val last: (index: Int, how: After, code: Int) -> Unit,
    private val released: () -> Unit,
    private val patience: Long = java.util.concurrent.TimeUnit.MINUTES.toNanos(10),
    private val clock: () -> Long = System::nanoTime,
) {
    private class Run<E>(val index: Int, val key: E, val handedAt: Long) {
        /** Whether the IDE has said that the run started. */
        @Volatile
        var begun = false
    }

    /** How many times the next run is about to be decided on, where a run may be started. */
    private val deciding = java.util.concurrent.atomic.AtomicInteger()

    /**
     * Whether a run is being started: one was handed over a while ago at most and the IDE has not said
     * that it started, or the one after a run that ended is about to be. Another Debug of the task is not
     * started meanwhile.
     */
    val starting: Boolean
        get() = deciding.get() > 0 || runs.any { !it.begun && clock() - it.handedAt < patience }

    /**
     * Whether a run was handed over that the IDE has said nothing of yet, however long ago: it may still
     * be starting it, and starts nothing else that is called the same meanwhile.
     */
    val launching: Boolean
        get() = runs.any { !it.begun }

    /** The IDE says that a run has started. */
    fun begun(told: E) {
        (runs.firstOrNull { it.key === told } ?: runs.firstOrNull { same(it.key, told) })?.begun = true
    }

    /** The runs that were handed over and are not over. */
    private val runs = CopyOnWriteArrayList<Run<E>>()
    private val lock = Any()
    private var freed = false

    /** Whether no run is started any more. */
    @Volatile
    var over = false
        private set

    /** No run is started from now on: the ones that are there go on to their ends. */
    fun end() {
        over = true
        free()
    }

    /** Debugs the run of that index, and the ones after it as they come due. */
    fun debug(index: Int = 0) {
        if (over || index >= count) {
            return
        }
        val key = hand(index)
        if (key == null) {
            end()
            return
        }
        // (the last one is kept as well: what it reads is there until it is over)
        runs.add(Run(index, key, clock()))
        if (index + 1 == count) {
            // nothing comes after this one: the sequence is over but for it
            over = true
        }
        if (!start(key)) {
            runs.removeIf { it.key === key }
            end()
        }
    }

    /**
     * The IDE says that a run is over: its program ended with that code, or it did not start. What is not
     * a run of this sequence is not heard.
     */
    fun finished(told: E, code: Int, started: Boolean) {
        val run = runs.firstOrNull { it.key === told } ?: runs.firstOrNull { same(it.key, told) } ?: return
        // (deciding from before the run is gone: there is no moment at which nothing of the sequence is starting)
        deciding.incrementAndGet()
        if (!runs.remove(run)) {
            deciding.decrementAndGet()
            return
        }
        if (over) {
            // the last run, or one of a sequence that another took the place of: nothing comes after it
            deciding.decrementAndGet()
            free()
            return
        }
        if (!started) {
            // the debugger has said why
            deciding.decrementAndGet()
            end()
            return
        }
        later {
            deciding.decrementAndGet()
            if (over) {
                return@later
            }
            try {
                val how = after(run.index, code)
                if (how == After.NEXT) {
                    debug(run.index + 1)
                } else {
                    end()
                    last(run.index, how, code)
                }
            } catch (e: Throwable) {
                // (whatever went wrong, no run comes after it, and nothing is held for one)
                end()
                throw e
            }
        }
    }

    private fun free() {
        synchronized(lock) {
            if (!over || runs.isNotEmpty() || freed) {
                return
            }
            freed = true
        }
        released()
    }
}
