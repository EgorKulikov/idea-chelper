package tasks

import net.egork.io.InputReader
import net.egork.io.OutputWriter
import testlib.Color.*
import testlib.Consts.twice

class TaskH {
    fun solve(testNumber: Int, inp: InputReader, out: OutputWriter) {
        // RED and GREEN come through a star import of an enum; the import from Consts is not used,
        // so Consts is not part of the submission and neither is that import
        val n = inp.readInt()
        out.printLine(n + 26, if (n > 10) RED else GREEN)
    }

    fun run(inp: InputReader, out: OutputWriter) {
        solve(1, inp, out)
    }
}
