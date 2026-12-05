package tasks

import net.egork.graph.Graph
import net.egork.graph.dijkstraAlgorithm
import net.egork.io.InputReader
import net.egork.io.OutputWriter

class TaskB {
    fun solve(testNumber: Int, inp: InputReader, out: OutputWriter) {
        val n = inp.readInt()
        val m = inp.readInt()
        val graph = Graph(n)
        for (i in 0 until m) {
            val from = inp.readInt() - 1
            val to = inp.readInt() - 1
            val weight = inp.readLong()
            graph.addWeightedEdge(from, to, weight)
            graph.addWeightedEdge(to, from, weight)
        }
        val distance = dijkstraAlgorithm(graph, 0).first
        out.printLine(distance)
    }
}
