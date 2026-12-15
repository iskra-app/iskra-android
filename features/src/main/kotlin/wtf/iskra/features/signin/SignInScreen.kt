package wtf.iskra.features.signin

import androidx.compose.animation.AnimatedContent
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Close
import androidx.compose.material.icons.outlined.Hub
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import wtf.iskra.design.EntryField
import wtf.iskra.design.LocalAccent
import wtf.iskra.design.PrimaryActionButton
import wtf.iskra.design.SecondaryActionButton
import wtf.iskra.design.Theme
import wtf.iskra.features.R
import wtf.iskra.features.settings.AppIcon
import wtf.iskra.features.settings.ConnectionHooks
import wtf.iskra.features.settings.ConnectionPage
import wtf.iskra.features.signin.SignInModel.Intent
import wtf.iskra.features.signin.SignInModel.Step

/** Сначала человек выбирает, есть ли у него аккаунт. Только потом спрашиваем, на каком сервере. */
@Composable
fun SignInScreen(model: SignInModel<*>, connection: ConnectionHooks? = null) {
    val state by model.state.collectAsStateWithLifecycle()
    androidx.activity.compose.BackHandler(enabled = state.step != Step.Welcome, onBack = model::back)
    Box(
        modifier = Modifier.fillMaxSize().safeDrawingPadding().imePadding(),
        contentAlignment = Alignment.Center,
    ) {
        Column(
            modifier = Modifier.widthIn(max = Theme.Size.signInColumn).fillMaxWidth().verticalScroll(rememberScrollState()).padding(Theme.Spacing.generous),
            verticalArrangement = Arrangement.spacedBy(Theme.Spacing.normal),
        ) {
            if (state.step != Step.Welcome) {
                TextButton(onClick = model::back, enabled = !state.isBusy) { Text(stringResource(R.string.sign_in_back)) }
            }
            AnimatedContent(targetState = state.step, label = "sign-in-step") { step ->
                when (step) {
                    Step.Welcome -> Welcome(model, state)
                    is Step.EnteringAddress -> Address(model, state, step.intent)
                    is Step.Methods -> Methods(model, state, step.options.supportsPassword)
                    is Step.Credentials -> Form(model, state, step.intent)
                }
            }
        }
        if (state.step == Step.Welcome && connection != null) {
            ConnectionOptions(connection, state.server, Modifier.align(Alignment.TopEnd))
        }
    }
}

@Composable
private fun Welcome(model: SignInModel<*>, state: SignInModel.State) {
    Column(verticalArrangement = Arrangement.spacedBy(Theme.Spacing.normal), horizontalAlignment = Alignment.CenterHorizontally) {
        Header()
        Spacer(Modifier.height(Theme.Spacing.normal))
        PrimaryActionButton(onClick = { model.begin(Intent.SIGN_IN) }, enabled = !state.isBusy, modifier = Modifier.fillMaxWidth()) {
            Text(stringResource(R.string.sign_in_sign_in))
        }
        SecondaryActionButton(onClick = { model.begin(Intent.CREATE_ACCOUNT) }, enabled = !state.isBusy, modifier = Modifier.fillMaxWidth()) {
            Text(stringResource(R.string.sign_in_create_account))
        }
        AboutMatrixButton(enabled = !state.isBusy)
    }
}

@Composable
private fun AboutMatrixButton(enabled: Boolean, modifier: Modifier = Modifier) {
    var reading by rememberSaveable { mutableStateOf(false) }
    TextButton(onClick = { reading = true }, enabled = enabled, modifier = modifier) {
        Text(stringResource(R.string.sign_in_what_is_matrix), style = MaterialTheme.typography.labelLarge, color = secondary())
    }
    if (reading) AboutMatrix(onDismiss = { reading = false })
}

@Composable
private fun Header() {
    Column(
        modifier = Modifier.fillMaxWidth(),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(Theme.Spacing.normal),
    ) {
        SignInIcon()
        Text(
            stringResource(R.string.sign_in_title),
            style = MaterialTheme.typography.displaySmall,
        )
        Text(
            stringResource(R.string.sign_in_tagline),
            style = MaterialTheme.typography.bodyLarge,
            color = secondary(),
            textAlign = TextAlign.Center,
        )
    }
}

@Composable
private fun Address(
    model: SignInModel<*>,
    state: SignInModel.State,
    intent: Intent,
) {
    val creating = intent == Intent.CREATE_ACCOUNT
    var choosing by rememberSaveable { mutableStateOf(false) }
    Column(verticalArrangement = Arrangement.spacedBy(Theme.Spacing.normal)) {
        Text(
            stringResource(if (creating) R.string.sign_in_where_to_register else R.string.sign_in_where_is_account),
            style = MaterialTheme.typography.headlineMedium,
        )
        Text(
            stringResource(if (creating) R.string.sign_in_registration_help else R.string.sign_in_address_help),
            style = MaterialTheme.typography.bodyMedium,
            color = secondary(),
        )
        EntryField(
            value = state.address,
            onValueChange = model::setAddress,
            placeholder = stringResource(if (creating) R.string.sign_in_server_address else R.string.sign_in_address_label),
            enabled = !state.isBusy,
            keyboardOptions = KeyboardOptions(keyboardType = if (creating) KeyboardType.Uri else KeyboardType.Email,
                imeAction = ImeAction.Next, autoCorrectEnabled = false),
            keyboardActions = KeyboardActions(onNext = { model.findServer() }),
        )
        state.problem?.let { Problem(it, state.problemArgument) }
        PrimaryActionButton(onClick = model::findServer, enabled = state.canContinue, modifier = Modifier.fillMaxWidth()) {
            BusyLabel(R.string.sign_in_next, spinning = state.isBusy)
        }
        if (creating) {
            SecondaryActionButton(onClick = { choosing = true }, enabled = !state.isBusy, modifier = Modifier.fillMaxWidth()) {
                Text(stringResource(R.string.sign_in_choose_server))
            }
            AboutMatrixButton(enabled = !state.isBusy, modifier = Modifier.align(Alignment.CenterHorizontally))
        }
    }
    if (choosing) ServerPicker(onPick = model::setAddress, onDismiss = { choosing = false })
}

@Composable
private fun Methods(model: SignInModel<*>, state: SignInModel.State, supportsPassword: Boolean) {
    Column(verticalArrangement = Arrangement.spacedBy(Theme.Spacing.normal)) {
        Text(stringResource(R.string.sign_in_sign_in_to, state.serverName), style = MaterialTheme.typography.headlineMedium)
        Text(stringResource(R.string.sign_in_browser_help), style = MaterialTheme.typography.bodyMedium, color = secondary())
        state.problem?.let { Problem(it) }
        PrimaryActionButton(onClick = model::continueInBrowser, enabled = !state.isBusy, modifier = Modifier.fillMaxWidth()) {
            BusyLabel(R.string.sign_in_sign_in, spinning = state.isBusy)
        }
        if (supportsPassword) {
            SecondaryActionButton(onClick = model::usePassword, enabled = !state.isBusy, modifier = Modifier.fillMaxWidth()) {
                Text(stringResource(R.string.sign_in_use_password_instead))
            }
        }
    }
}

@Composable
private fun Form(model: SignInModel<*>, state: SignInModel.State, intent: Intent) {
    val creating = intent == Intent.CREATE_ACCOUNT
    Column(verticalArrangement = Arrangement.spacedBy(Theme.Spacing.normal)) {
        Text(
            stringResource(if (creating) R.string.sign_in_register_on else R.string.sign_in_sign_in_to, state.serverName),
            style = MaterialTheme.typography.headlineMedium,
        )
        if (!creating) Text(stringResource(R.string.sign_in_password_help), style = MaterialTheme.typography.bodyMedium, color = secondary())
        EntryField(
            value = state.username, onValueChange = model::setUsername,
            placeholder = stringResource(R.string.sign_in_username), enabled = !state.isBusy,
            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Email, imeAction = ImeAction.Next, autoCorrectEnabled = false),
        )
        EntryField(
            value = state.password, onValueChange = model::setPassword,
            placeholder = stringResource(R.string.sign_in_password), enabled = !state.isBusy,
            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password, imeAction = if (state.needsCode) ImeAction.Next else ImeAction.Done),
            keyboardActions = KeyboardActions(onDone = { model.submitCredentials() }),
            visualTransformation = PasswordVisualTransformation(),
        )
        if (state.needsCode) {
            EntryField(
                value = state.registrationCode, onValueChange = model::setRegistrationCode,
                placeholder = stringResource(R.string.sign_in_registration_code), enabled = !state.isBusy,
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password, imeAction = ImeAction.Done),
                keyboardActions = KeyboardActions(onDone = { model.submitCredentials() }),
                visualTransformation = PasswordVisualTransformation(),
            )
        }
        state.problem?.let { Problem(it) }
        PrimaryActionButton(onClick = model::submitCredentials, enabled = state.canSubmit, modifier = Modifier.fillMaxWidth()) {
            BusyLabel(if (creating) R.string.sign_in_create_account else R.string.sign_in_sign_in, spinning = state.isBusy)
        }
    }
}

/** Красная панель с предложением, которое говорит, что делать дальше. Объявляется вслух (live region). */
@Composable
private fun Problem(text: Int, argument: String? = null) {
    Text(
        if (argument != null) stringResource(text, argument) else stringResource(text),
        modifier = Modifier
            .fillMaxWidth()
            .background(MaterialTheme.colorScheme.errorContainer, RoundedCornerShape(Theme.Radius.card))
            .padding(Theme.Spacing.roomy)
            .semantics { liveRegion = LiveRegionMode.Polite },
        color = MaterialTheme.colorScheme.onErrorContainer,
        style = MaterialTheme.typography.bodyMedium.copy(fontWeight = FontWeight.Medium),
    )
}

@Composable
private fun BusyLabel(text: Int, spinning: Boolean) {
    if (spinning) {
        CircularProgressIndicator(
            modifier = Modifier.size(Theme.Size.waveform),
            color = LocalContentColor.current,
            strokeWidth = Theme.Border.thick,
        )
    } else {
        Text(stringResource(text))
    }
}

@Composable
private fun secondary(): Color = MaterialTheme.colorScheme.onSurfaceVariant

/** Тот же значок, что в настройках. До первого выбора показываем искру. */
@Composable
private fun SignInIcon() {
    val context = LocalContext.current
    val icon = remember(context) { AppIcon.current(context) }
    val side = Theme.Size.signInLogo
    Image(
        painterResource(icon.preview),
        contentDescription = null,
        modifier = Modifier.size(side).clip(RoundedCornerShape(Theme.Radius.appIcon(side.value).dp)),
    )
}

@OptIn(androidx.compose.material3.ExperimentalMaterial3Api::class)
@Composable
internal fun ConnectionOptions(connection: ConnectionHooks, homeserver: String, modifier: Modifier = Modifier) {
    var open by rememberSaveable { mutableStateOf(false) }
    val enabled by connection.settings.enabled.collectAsStateWithLifecycle()
    IconButton(onClick = { open = true }, modifier = modifier.padding(Theme.Spacing.generous)) {
        Icon(
            Icons.Outlined.Hub,
            contentDescription = stringResource(R.string.settings_connection),
            tint = if (enabled) LocalAccent.current.control else secondary(),
        )
    }
    if (open) {
        ModalBottomSheet(
            onDismissRequest = { open = false },
            sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
        ) {
            val inset = Theme.Spacing.roomy
            Box(Modifier.fillMaxWidth().padding(start = inset, top = inset, end = inset)) {
                Text(
                    stringResource(R.string.settings_connection),
                    modifier = Modifier.align(Alignment.CenterStart),
                    style = MaterialTheme.typography.headlineSmall,
                )
                IconButton(onClick = { open = false }, modifier = Modifier.align(Alignment.CenterEnd)) {
                    Icon(Icons.Outlined.Close, contentDescription = stringResource(R.string.recovery_close))
                }
            }
            Column(Modifier.verticalScroll(rememberScrollState()).padding(bottom = Theme.Spacing.generous)) {
                ConnectionPage(connection, homeserver, beforeSignIn = true)
            }
        }
    }
}
