package party.biatch.shiyi

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import party.biatch.shiyi.ui.ShiyiNavHost
import party.biatch.shiyi.ui.theme.ShiyiTheme

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        val deps = (application as ShiyiApp).container
        setContent {
            ShiyiTheme { ShiyiNavHost(deps) }
        }
    }
}
