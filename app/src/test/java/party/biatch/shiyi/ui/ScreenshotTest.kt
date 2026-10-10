package party.biatch.shiyi.ui

import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.runtime.Composable
import com.github.takahirom.roborazzi.captureRoboImage
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import party.biatch.shiyi.ui.theme.ShiyiTheme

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
    @Test fun settings() { shot("05-settings", false) { SettingsScreen(PreviewState) } }
}
