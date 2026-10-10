package party.biatch.shiyi.local

import android.content.Context
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import party.biatch.shiyi.domain.LocalModelState
import party.biatch.shiyi.domain.LocalModels
import java.io.File
import java.io.FileNotFoundException
import java.io.IOException
import java.security.MessageDigest

/**
 * 完整安装包把模型放在 assets/models/ 下（不压缩）。首次启动解压到 noBackupFilesDir/models/v1 并校验 sha256；
 * 之后换成不带模型的安装包，已解压的文件仍保留。
 */
class BundledModels(
    private val context: Context,
    private val scope: CoroutineScope,
    val dir: File = File(context.noBackupFilesDir, "models/v1"),
) : LocalModels {
    private val _state = MutableStateFlow<LocalModelState>(LocalModelState.Missing)
    override val state: StateFlow<LocalModelState> = _state.asStateFlow()
    private var job: Job? = null

    init { install() }

    @Synchronized
    override fun install() {
        if (job?.isActive == true || _state.value == LocalModelState.Ready) return
        job = scope.launch(Dispatchers.IO) {
            _state.value = try {
                extract()
            } catch (e: IOException) {
                LocalModelState.Failed("模型解压失败：${e.message ?: e.javaClass.simpleName}")
            }
        }
    }

    private fun installed(spec: ModelFile) = File(dir, spec.name).let { it.isFile && it.length() == spec.size } &&
        File(dir, spec.name + VERIFIED).let { it.isFile && it.readText() == spec.sha256 }

    private fun extract(): LocalModelState {
        val pending = LocalModelFiles.ALL.filterNot(::installed)
        if (pending.isEmpty()) return LocalModelState.Ready
        val bundled = context.assets.list(ASSET_DIR).orEmpty().toSet()
        if (!pending.all { it.name in bundled }) return LocalModelState.Missing
        val free = dir.apply { mkdirs() }.usableSpace
        val needed = pending.sumOf { it.size }
        if (free < needed + RESERVE) {
            return LocalModelState.Failed("存储空间不足：需要 ${needed / MB} MB，可用 ${free / MB} MB")
        }
        var done = LocalModelFiles.ALL.filter(::installed).sumOf { it.size }
        val total = LocalModelFiles.TOTAL_BYTES
        _state.value = LocalModelState.Installing(done, total)
        for (spec in pending) {
            val target = File(dir, spec.name)
            val temp = File(dir, spec.name + ".tmp")
            val digest = MessageDigest.getInstance("SHA-256")
            val input = try { context.assets.open("$ASSET_DIR/${spec.name}") } catch (e: FileNotFoundException) { return LocalModelState.Missing }
            input.use { source ->
                temp.outputStream().use { out ->
                    val buffer = ByteArray(1 shl 20)
                    var lastReport = 0L
                    while (true) {
                        val read = source.read(buffer)
                        if (read < 0) break
                        digest.update(buffer, 0, read)
                        out.write(buffer, 0, read)
                        done += read
                        if (done - lastReport >= 16 * MB) { lastReport = done; _state.value = LocalModelState.Installing(done, total) }
                    }
                }
            }
            val sha = digest.digest().joinToString("") { "%02x".format(it) }
            if (temp.length() != spec.size || sha != spec.sha256) {
                temp.delete()
                return LocalModelState.Failed("${spec.name} 校验失败，安装包可能已损坏")
            }
            if (!temp.renameTo(target)) throw IOException("无法写入 ${target.name}")
            File(dir, spec.name + VERIFIED).writeText(spec.sha256)
            _state.value = LocalModelState.Installing(done, total)
        }
        return LocalModelState.Ready
    }

    private companion object {
        const val ASSET_DIR = "models"
        const val VERIFIED = ".sha256"
        const val MB = 1024L * 1024
        const val RESERVE = 200 * MB
    }
}
