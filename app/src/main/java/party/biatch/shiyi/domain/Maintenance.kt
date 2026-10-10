package party.biatch.shiyi.domain

import java.io.InputStream
import java.io.OutputStream

/** 设置页「数据」分组与连通测试用到的操作；集成阶段由 AppContainer 实现。 */
interface DataMaintenance {
    /** 为缺少当前向量模型向量的记忆补算向量。onProgress(已完成, 总数)。 */
    suspend fun reindex(onProgress: (done: Int, total: Int) -> Unit)

    /** 导出 JSON 备份（不含 Key 与向量）。 */
    suspend fun export(out: OutputStream)

    /** 导入备份：覆盖现有数据，之后需要 reindex。返回导入的记忆条数。 */
    suspend fun import(input: InputStream): Int

    /** 测试硅基流动连通：调用一次向量接口，返回耗时毫秒。失败抛 ProviderException。 */
    suspend fun probeSilicon(): Long

    /** 测试 NEW API 连通并拉取模型列表。 */
    suspend fun pullChatModels(): List<String>
}
