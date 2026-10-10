package party.biatch.shiyi.update

import android.app.Application
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import java.io.File

data class UpdateUiState(
    val currentVersion: String = "",
    val checking: Boolean = false,
    /** 有新版本时非空；showDialog 控制是否弹出更新对话框。 */
    val available: UpdateInfo? = null,
    val showDialog: Boolean = false,
    /** 下载进度 0..1；-1 表示大小未知；null 表示未在下载。 */
    val progress: Float? = null,
    /** 已下载并校验通过、等待安装的安装包。 */
    val downloaded: File? = null,
    val message: String? = null,
)

class UpdateViewModel(app: Application) : AndroidViewModel(app) {
    private val manager = UpdateManager(app)
    private val mutable = MutableStateFlow(UpdateUiState(currentVersion = runCatching { manager.currentVersionName }.getOrDefault("")))
    val state: StateFlow<UpdateUiState> = mutable

    init {
        // 启动时静默检查一次：有新版本才弹窗，网络失败不打扰用户
        check(manual = false)
    }

    fun check(manual: Boolean) {
        if (mutable.value.checking || mutable.value.progress != null) return
        mutable.update { it.copy(checking = true, message = null) }
        viewModelScope.launch {
            try {
                val info = manager.check()
                mutable.update {
                    it.copy(available = info, showDialog = info != null,
                        message = if (info == null && manual) "已是最新版本" else null)
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: Exception) {
                if (manual) mutable.update { it.copy(message = "检查更新失败：${error.message ?: "网络错误"}") }
            } finally {
                mutable.update { it.copy(checking = false) }
            }
        }
    }

    fun openDialog() = mutable.update { it.copy(showDialog = it.available != null) }

    fun dismiss() = mutable.update { if (it.progress != null) it else it.copy(showDialog = false) }

    /** 下载（如尚未下载）并安装；缺少安装授权时先打开系统设置，返回后再点一次即可。 */
    fun update() {
        val info = mutable.value.available ?: return
        if (mutable.value.progress != null) return
        mutable.value.downloaded?.takeIf { it.exists() }?.let { install(it); return }
        mutable.update { it.copy(progress = 0f, message = null) }
        viewModelScope.launch {
            try {
                val apk = manager.download(info) { value -> mutable.update { it.copy(progress = value) } }
                mutable.update { it.copy(downloaded = apk) }
                install(apk)
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: Exception) {
                mutable.update { it.copy(message = error.message ?: "下载失败，请重试") }
            } finally {
                mutable.update { it.copy(progress = null) }
            }
        }
    }

    private fun install(apk: File) {
        if (manager.needsInstallPermission()) {
            mutable.update { it.copy(message = "请允许「拾忆」安装应用，返回后再点「安装」") }
            manager.openInstallPermissionSettings()
        } else {
            manager.install(apk)
        }
    }
}
