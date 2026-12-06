package tasks

import net.egork.io.InputReader
import net.egork.io.OutputWriter
import testlib.Color.GREEN
import testlib.Color.RED
import testlib.Consts.twice
import testlib.Shape

class TaskG {
    fun solve(testNumber: Int, inp: InputReader, out: OutputWriter) {
        val side = inp.readInt().toLong()
        val square = object : Shape {
            override fun area(): Long = side * side

            // never called: the interface still has to declare it
            override fun label(): String = "square"
        }
        out.printLine(twice(square.area()), if (side > 2) RED else GREEN)
    }

    fun run(inp: InputReader, out: OutputWriter) {
        solve(1, inp, out)
    }
}
