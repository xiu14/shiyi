package party.biatch.shiyi.domain

import kotlinx.coroutines.flow.StateFlow

/** 本地向量 / 重排模型文件的安装状态。 */
sealed interface LocalModelState {
    /** 手机上没有模型，安装包里也没带。 */
    data object Missing : LocalModelState
    /** 正在从安装包解压并校验。 */
    data class Installing(val done: Long, val total: Long) : LocalModelState
    data object Ready : LocalModelState
    data class Failed(val message: String) : LocalModelState
}

interface LocalModels {
    val state: StateFlow<LocalModelState>
    /** 重试安装（解压失败后）。已就绪时无操作。 */
    fun install()
}
