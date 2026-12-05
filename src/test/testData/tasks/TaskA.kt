package tasks

import net.egork.io.InputReader
import net.egork.io.OutputWriter
import net.egork.misc.sort
import net.egork.numbers.gcd

class TaskA {
    fun solve(testNumber: Int, inp: InputReader, out: OutputWriter) {
        val n = inp.readInt()
        val a = inp.readIntArray(n)
        var g = 0
        for (x in a) {
            g = gcd(g, x)
        }
        sort(a)
        out.printLine(g, a[0], a[n - 1])
        out.printLine(a)
    }
}
