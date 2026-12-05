package tasks

import net.egork.graph.BidirectionalGraph
import net.egork.graph.HeavyLightDecomposition
import net.egork.graph.TwoSat
import net.egork.io.InputReader
import net.egork.io.OutputWriter
import net.egork.numbers.ModCombinations
import net.egork.numbers.ModInt
import net.egork.numbers.ModIntArray
import net.egork.numbers.convolution
import net.egork.numbers.modulus
import net.egork.numbers.toModInt

class TaskE {
    fun solve(testNumber: Int, inp: InputReader, out: OutputWriter) {
        modulus = 1_000_000_007
        val n = inp.readInt()
        val combinations = ModCombinations(n + 1)
        var sum = ModInt.ZERO
        for (k in 0..n) {
            sum += combinations.c(n, k) * k
        }
        val a = ModIntArray(n) { (it + 1).toModInt() }
        val square = convolution(a, a)
        out.printLine(sum.toString(), square[n - 1].toString(), (-1).toModInt().value)

        val graph = BidirectionalGraph(n)
        for (i in 1 until n) {
            graph.addSimpleEdge(inp.readInt() - 1, i)
        }
        val hld = HeavyLightDecomposition(graph)
        var covered = 0
        hld.forEachPathRange(n - 1, n - 2, true) { from, to -> covered += to - from }
        out.printLine(hld.lca(n - 1, n - 2) + 1, hld.distance(n - 1, n - 2), covered)

        val sat = TwoSat(2)
        sat.addOr(0, true, 1, true)
        sat.setFalse(0)
        val solution = sat.solve()
        out.printLine(if (solution != null && !solution[0] && solution[1]) "sat" else "unsat")
    }
}
