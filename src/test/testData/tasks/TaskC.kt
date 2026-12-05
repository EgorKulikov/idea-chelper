package tasks

import net.egork.collections.FenwickTree
import net.egork.collections.map.Counter
import net.egork.collections.set.TreapSet
import net.egork.generated.collections.comparator.IntComparator
import net.egork.generated.collections.list.IntArrayList
import net.egork.io.InputReader
import net.egork.io.OutputWriter
import net.egork.misc.MOD7
import net.egork.numbers.power
import net.egork.string.SimpleStringHash
import java.util.TreeMap

private const val SHIFT = 3

private fun shifted(value: Int) = value + SHIFT

class TaskC {
    fun solve(testNumber: Int, inp: InputReader, out: OutputWriter) {
        val n = inp.readInt()
        val list = IntArrayList()
        val tree = FenwickTree(n)
        val set = TreapSet<Int>()
        val counter = Counter<Int>()
        val byValue = TreeMap<Int, Int>()
        for (i in 0 until n) {
            val x = inp.readInt()
            list.add(x)
            tree.add(i, x.toLong())
            set.add(x)
            counter.add(x)
            byValue.merge(x, 1, Int::plus)
        }
        list.sort(IntComparator { a, b -> b - a })
        out.printLine(list.get(0), list[n - 1], tree.get(0, n - 1), set.size, counter.get(list.get(0)))
        out.printLine(power(2, 10, MOD7.toLong()), shifted(byValue.firstKey()))
        val s = inp.readString()
        val hash = SimpleStringHash(s)
        out.printLine(if (hash.hash(0, 3) == hash.hash(3, 6)) "same" else "different")
    }
}
