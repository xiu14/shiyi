package party.biatch.shiyi.data

import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.sqrt

object VectorCodec {
    fun encode(vector: FloatArray): ByteArray {
        require(vector.all { it.isFinite() }) { "向量包含无效数值" }
        return ByteBuffer.allocate(Math.multiplyExact(vector.size, 4))
            .order(ByteOrder.LITTLE_ENDIAN).apply { vector.forEach { putFloat(it) } }.array()
    }

    fun decode(bytes: ByteArray): FloatArray {
        require(bytes.size % 4 == 0) { "向量字节长度不是 float32 的整数倍" }
        val buffer = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN)
        return FloatArray(bytes.size / 4) { buffer.float }.also {
            require(it.all(Float::isFinite)) { "向量包含无效数值" }
        }
    }

    fun dot(left: FloatArray, right: FloatArray): Double {
        require(left.size == right.size) { "向量维度不一致" }
        var result = 0.0
        for (i in left.indices) result += left[i].toDouble() * right[i]
        return result
    }

    fun l2normalize(vector: FloatArray): FloatArray {
        require(vector.all(Float::isFinite)) { "向量包含无效数值" }
        val norm = sqrt(dot(vector, vector))
        return if (norm == 0.0) vector.copyOf() else FloatArray(vector.size) { (vector[it] / norm).toFloat() }
    }
}

/** Flat matrix used by the model cache. Equal scores have a stable ID ordering. */
internal class VectorMatrix(val ids: LongArray, val dimension: Int, val values: FloatArray) {
    init {
        require(dimension >= 0 && values.size.toLong() == ids.size.toLong() * dimension)
    }

    fun topK(query: FloatArray, limit: Int): List<Pair<Long, Double>> {
        if (limit <= 0 || ids.isEmpty()) return emptyList()
        require(query.size == dimension) { "查询向量与模型维度不一致" }
        require(query.all(Float::isFinite)) { "查询向量包含无效数值" }
        val best = java.util.PriorityQueue<Pair<Long, Double>>(
            compareBy<Pair<Long, Double>> { it.second }.thenByDescending { it.first })
        ids.forEachIndexed { row, id ->
            var score = 0.0
            for (column in query.indices) score += query[column].toDouble() * values[row * dimension + column]
            best.add(id to score)
            if (best.size > limit) best.poll()
        }
        return best.sortedWith(compareByDescending<Pair<Long, Double>> { it.second }.thenBy { it.first })
    }
}
