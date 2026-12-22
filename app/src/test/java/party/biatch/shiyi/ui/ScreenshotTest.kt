package party.biatch.shiyi.ui

import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.unit.dp
import com.github.takahirom.roborazzi.captureRoboImage
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import party.biatch.shiyi.R
import party.biatch.shiyi.ui.theme.ShiyiTheme
import party.biatch.shiyi.update.UpdateUiState

/**
 * 用 Robolectric 原生渲染各页面，输出到 design/screenshots/，与 design/round3 定稿对比。
 * 运行：./gradlew :app:testDebugUnitTest --tests '*ScreenshotTest*'
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], qualifiers = "w360dp-h780dp-xxhdpi")
class ScreenshotTest {
    private fun shot(name: String, dark: Boolean, content: @Composable () -> Unit) =
        captureRoboImage("../design/screenshots/$name-${if (dark) "dark" else "light"}.png") {
            ShiyiTheme(darkTheme = dark) { Surface(color = MaterialTheme.colorScheme.background) { content() } }
        }

    @Test fun chat() { shot("01-chat", false) { ChatScreen(PreviewState) }; shot("01-chat", true) { ChatScreen(PreviewState) } }
    @Test fun memory() { shot("03-memory", false) { MemoryScreen(PreviewState) } }
    @Test fun schedule() { shot("04-schedule", false) { ScheduleScreen(PreviewState) } }
    @Test fun chatLunar() { shot("01-chat-lunar", false) { ChatScreen(PreviewState.copy(messages = PreviewState.messages.takeLast(2))) } }
    @Test fun chatSearch() { shot("02-search", false) { ChatScreen(PreviewState.copy(searchQuery = "牙医", searchResults = PreviewState.messages.filter { it.content.contains("牙医") })) } }
    @Test fun settings() { shot("05-settings", false) { SettingsScreen(PreviewState) }; shot("05-settings", true) { SettingsScreen(PreviewState) } }

    @Test fun eventForm() {
        val event = PreviewState.events.first { it.lunarMonth != null }
        for (item in listOf("07-event-lunar" to event, "07-event-timed" to PreviewState.events.first())) shot(item.first, false) {
            Box(Modifier.padding(24.dp)) {
                EventFormBody(androidx.compose.runtime.remember { EventForm(item.second, "20:00") },
                    EventDraft(item.second, "用户妈妈的生日是农历九月廿一。", "记忆里的日期改了，日程要一起改吗？"), PreviewState.now, "20:00", {}, {})
            }
        }
    }
    @Test fun chatDeleted() = shot("01-chat-deleted", false) {
        ChatScreen(PreviewState.copy(messages = listOf(
            PreviewState.messages[2].copy(content = "忘掉我喜欢喝冰美式这件事"),
            PreviewState.messages[3].copy(content = "已删除「喜欢冰美式，下午三点后不喝咖啡」。", meta = party.biatch.shiyi.domain.MessageMeta(
                deleted = listOf(party.biatch.shiyi.domain.DeletedItem(7, "喜欢冰美式，下午三点后不喝咖啡", party.biatch.shiyi.domain.MemoryCategory.PREFERENCE)))),
        )))
    }

    @Test fun aboutCard() = shot("06-about", false) {
        Box(Modifier.padding(24.dp)) { AboutCard(UpdateUiState(currentVersion = "0.1.0"), {}, {}) }
    }

    @Test fun launcherIcon() = captureRoboImage("../design/screenshots/icon.png") {
        Box(Modifier.size(108.dp).background(Color(0xFFF5F0E6), RoundedCornerShape(28.dp))) {
            Image(painterResource(R.drawable.ic_launcher_foreground), contentDescription = null)
        }
    }
}
