package wtf.iskra.x

import android.os.Bundle
import android.view.WindowManager
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import wtf.iskra.design.IskraTheme
import wtf.iskra.x.account.ArchiveRecovery
import wtf.iskra.x.account.DevicePairing

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.addFlags(WindowManager.LayoutParams.FLAG_SECURE)
        enableEdgeToEdge()
        val recovery = ArchiveRecovery(applicationContext)
        val pairing = DevicePairing(applicationContext)
        setContent {
            IskraTheme {
                var showPairing by remember { mutableStateOf(false) }
                if (showPairing) PairingScreen(pairing) { showPairing = false }
                else ArchiveScreen(recovery) { showPairing = true }
            }
        }
    }
}
