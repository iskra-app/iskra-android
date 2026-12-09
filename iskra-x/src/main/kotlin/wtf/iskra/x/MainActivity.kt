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
import wtf.iskra.x.account.NativeGroups

private enum class LocalScreen { Archive, Pairing, Groups }

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.addFlags(WindowManager.LayoutParams.FLAG_SECURE)
        enableEdgeToEdge()
        val recovery = ArchiveRecovery(applicationContext)
        val pairing = DevicePairing(applicationContext)
        val groups = NativeGroups(applicationContext)
        setContent {
            IskraTheme {
                var screen by remember { mutableStateOf(LocalScreen.Archive) }
                when (screen) {
                    LocalScreen.Archive -> ArchiveScreen(recovery, { screen = LocalScreen.Pairing }, { screen = LocalScreen.Groups })
                    LocalScreen.Pairing -> PairingScreen(pairing) { screen = LocalScreen.Archive }
                    LocalScreen.Groups -> GroupScreen(groups) { screen = LocalScreen.Archive }
                }
            }
        }
    }
}
