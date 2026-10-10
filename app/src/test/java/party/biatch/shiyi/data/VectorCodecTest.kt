package party.biatch.shiyi.data

import org.junit.Assert.*
import org.junit.Test

class VectorCodecTest {
    @Test fun float32RoundTripUsesLittleEndian() {
        val vector = floatArrayOf(1f, -2.5f, 0f, Float.MIN_VALUE, Float.MAX_VALUE)
        val bytes = VectorCodec.encode(vector)
        assertArrayEquals(byteArrayOf(0, 0, 0x80.toByte(), 0x3f), bytes.copyOfRange(0, 4))
        assertArrayEquals(vector, VectorCodec.decode(bytes), 0f)
        assertArrayEquals(floatArrayOf(), VectorCodec.decode(byteArrayOf()), 0f)
    }

    @Test fun dotAndNormalization() {
        assertEquals(11.0, VectorCodec.dot(floatArrayOf(1f, 2f), floatArrayOf(3f, 4f)), 0.0)
        val normalized = VectorCodec.l2normalize(floatArrayOf(3f, 4f))
        assertArrayEquals(floatArrayOf(.6f, .8f), normalized, .000001f)
        assertEquals(1.0, VectorCodec.dot(normalized, normalized), .000001)
        assertArrayEquals(floatArrayOf(0f, 0f), VectorCodec.l2normalize(floatArrayOf(0f, 0f)), 0f)
        val huge = VectorCodec.l2normalize(floatArrayOf(Float.MAX_VALUE, Float.MAX_VALUE))
        assertEquals(1.0, VectorCodec.dot(huge, huge), .000001)
    }

    @Test fun topKSortsScoresAndResolvesTies() {
        val matrix = VectorMatrix(longArrayOf(9, 4, 2, 6), 2,
            floatArrayOf(-1f, 0f, .6f, .8f, 1f, 0f, 1f, 0f))
        assertEquals(listOf(2L, 6L, 4L), matrix.topK(floatArrayOf(1f, 0f), 3).map { it.first })
        assertEquals(listOf(2L, 6L, 4L, 9L), matrix.topK(floatArrayOf(1f, 0f), 20).map { it.first })
        assertEquals(-1.0, matrix.topK(floatArrayOf(1f, 0f), 20).last().second, 0.0)
        assertTrue(matrix.topK(floatArrayOf(1f, 0f), 0).isEmpty())
        assertTrue(VectorMatrix(longArrayOf(), 0, floatArrayOf()).topK(floatArrayOf(1f), 1).isEmpty())
    }

    @Test fun rejectsInvalidData() {
        assertThrows(IllegalArgumentException::class.java) { VectorCodec.decode(byteArrayOf(1)) }
        assertThrows(IllegalArgumentException::class.java) { VectorCodec.encode(floatArrayOf(Float.NaN)) }
        assertThrows(IllegalArgumentException::class.java) { VectorCodec.l2normalize(floatArrayOf(Float.POSITIVE_INFINITY)) }
        assertThrows(IllegalArgumentException::class.java) { VectorCodec.dot(floatArrayOf(1f), floatArrayOf()) }
        assertThrows(IllegalArgumentException::class.java) {
            VectorMatrix(longArrayOf(1), 2, floatArrayOf(1f, 0f)).topK(floatArrayOf(1f), 1)
        }
    }

    @Test fun topKMatchesIndependentFullSort() {
        val random = java.util.Random(42)
        val rows = List(100) { FloatArray(8) { random.nextFloat() * 2 - 1 } }
        val query = FloatArray(8) { random.nextFloat() * 2 - 1 }
        val matrix = VectorMatrix(LongArray(rows.size) { it.toLong() + 1 }, 8,
            rows.flatMap { it.toList() }.toFloatArray())
        val expected = rows.mapIndexed { index, row ->
            (index.toLong() + 1) to row.indices.sumOf { row[it].toDouble() * query[it] }
        }.sortedWith(compareByDescending<Pair<Long, Double>> { it.second }.thenBy { it.first }).take(7)
        val actual = matrix.topK(query, 7)
        assertEquals(expected.map { it.first }, actual.map { it.first })
        expected.zip(actual).forEach { (want, found) -> assertEquals(want.second, found.second, 1e-12) }
    }
}
