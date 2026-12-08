package wtf.iskra.x

import android.os.Bundle
import android.view.WindowManager
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import wtf.iskra.design.IskraTheme
import wtf.iskra.x.account.ArchiveRecovery

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.addFlags(WindowManager.LayoutParams.FLAG_SECURE)
        enableEdgeToEdge()
        val recovery = ArchiveRecovery(applicationContext)
        setContent { IskraTheme { ArchiveScreen(recovery) } }
    }
}
