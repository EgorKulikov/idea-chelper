package tasks

import net.egork.collections.DSU
import net.egork.collections.addSumTree
import net.egork.collections.minSparseTable
import net.egork.io.InputReader
import net.egork.io.OutputWriter
import net.egork.misc.firstTrue
import net.egork.string.AhoCorasick
import net.egork.generated.collections.function.IntFilter

class TaskD {
    fun solve(testNumber: Int, inp: InputReader, out: OutputWriter) {
        val n = inp.readInt()
        val a = inp.readLongArray(n)
        val dsu = DSU(n)
        for (i in 0 until n - 1) {
            if (a[i] == a[i + 1]) {
                dsu.union(i, i + 1)
            }
        }
        val tree = addSumTree(a)
        tree.update(0, n, 1)
        val table = minSparseTable(a)
        out.printLine(dsu.setCount(), tree.query(0, n), table.query(1, n))
        val automaton = AhoCorasick()
        automaton.add("ab")
        automaton.add("b")
        automaton.build()
        var node = 0
        var matches = 0
        for (c in inp.readString()) {
            node = automaton.advance(node, c)
            matches += automaton.matchCount(node)
        }
        out.printLine(matches, firstTrue(0, 100, IntFilter { it * it >= 50 }))
    }
}
