package ua.brainopt.app

import android.app.Application
import android.content.Context
import android.content.res.Configuration
import android.graphics.Color
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.lifecycle.viewmodel.compose.viewModel
import ua.brainopt.app.ui.AppTheme
import ua.brainopt.app.ui.Root
import java.util.Locale

class App : Application()

class MainActivity : ComponentActivity() {
    /** Додаток завжди темний і український. Без цього календарі й нижні вікна Material брали б тему й мову телефону. */
    override fun attachBaseContext(base: Context) {
        super.attachBaseContext(base)
        applyOverrideConfiguration(Configuration().apply { uiMode = Configuration.UI_MODE_NIGHT_YES; setLocale(Locale("uk", "UA")) })
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge(SystemBarStyle.dark(Color.TRANSPARENT), SystemBarStyle.dark(Color.TRANSPARENT))
        setContent { AppTheme { Root(viewModel()) } }
    }
}
