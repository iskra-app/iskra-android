package wtf.iskra.x

import android.os.Bundle
import android.view.WindowManager
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import kotlinx.coroutines.CancellationException
import wtf.iskra.design.IskraTheme
import wtf.iskra.x.account.ArchiveRecovery
import wtf.iskra.x.account.DevicePairing
import wtf.iskra.x.account.EmergencyLock
import wtf.iskra.x.account.EmergencyState
import wtf.iskra.x.account.LocalDataState
import wtf.iskra.x.account.NativeGroups

private enum class LocalScreen { Archive, Pairing, Groups, Emergency, Vault }

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.addFlags(WindowManager.LayoutParams.FLAG_SECURE)
        enableEdgeToEdge()
        val recovery = ArchiveRecovery(applicationContext)
        val pairing = DevicePairing(applicationContext)
        val groups = NativeGroups(applicationContext)
        val emergency = EmergencyLock(applicationContext)
        setContent {
            IskraTheme {
                var screen by remember { mutableStateOf(LocalScreen.Archive) }
                var security by remember { mutableStateOf<EmergencyState?>(null) }
                var failed by remember { mutableStateOf(false) }
                var attempt by remember { mutableIntStateOf(0) }
                LaunchedEffect(attempt) {
                    failed = false
                    try {
                        security = emergency.state()
                        if (security?.data == LocalDataState.Erasing) emergency.resumeInterruptedErase()
                        if (emergency.state().data == LocalDataState.Recovery) pairing.resumeCompletedRecovery()
                        security = emergency.state()
                    } catch (error: CancellationException) {
                        throw error
                    } catch (_: Exception) {
                        failed = true
                    }
                }
                val data = security
                if (failed || data == null || data.data == LocalDataState.Erasing) {
                    EmergencyStartup(failed) { attempt++ }
                } else {
                    val ready = data.data == LocalDataState.Ready
                    when (screen) {
                        LocalScreen.Archive -> ArchiveScreen(
                            recovery, onPair = { screen = LocalScreen.Pairing },
                            onVault = { screen = LocalScreen.Vault },
                            onGroups = if (ready) ({ screen = LocalScreen.Groups }) else null,
                            onEmergency = if (ready) ({ screen = LocalScreen.Emergency }) else null,
                        )
                        LocalScreen.Pairing -> PairingScreen(pairing) {
                            screen = LocalScreen.Archive
                            attempt++
                        }
                        LocalScreen.Groups -> if (ready) GroupScreen(groups) { screen = LocalScreen.Archive }
                        LocalScreen.Vault -> VaultRecoveryScreen(recovery) { screen = LocalScreen.Archive }
                        LocalScreen.Emergency -> if (ready) EmergencyPanel(emergency, data, onChange = { next ->
                            security = next
                            if (next.data != LocalDataState.Ready) {
                                screen = LocalScreen.Archive
                                attempt++
                            }
                        }, onBack = { screen = LocalScreen.Archive })
                    }
                }
            }
        }
    }
}
