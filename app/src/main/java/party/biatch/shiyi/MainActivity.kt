package party.biatch.shiyi

import android.graphics.Color
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import party.biatch.shiyi.domain.AppSettings
import party.biatch.shiyi.domain.ThemeMode
import party.biatch.shiyi.ui.ShiyiNavHost
import party.biatch.shiyi.ui.theme.ShiyiTheme

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        val deps = (application as ShiyiApp).container
        setContent {
            val settings by deps.settings.settings.collectAsStateWithLifecycle(AppSettings())
            val dark = when (settings.theme) {
                ThemeMode.SYSTEM -> isSystemInDarkTheme()
                ThemeMode.LIGHT -> false
                ThemeMode.DARK -> true
            }
            // 手动选了与系统相反的外观时，状态栏图标颜色也要跟着换
            LaunchedEffect(dark) {
                val style = if (dark) SystemBarStyle.dark(Color.TRANSPARENT)
                else SystemBarStyle.light(Color.TRANSPARENT, Color.TRANSPARENT)
                enableEdgeToEdge(statusBarStyle = style, navigationBarStyle = style)
            }
            ShiyiTheme(darkTheme = dark) { ShiyiNavHost(deps) }
        }
    }

    override fun onStart() {
        super.onStart()
        (application as ShiyiApp).container.onForeground()
    }
}
