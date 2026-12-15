package wtf.iskra.features.signin

import androidx.annotation.StringRes
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import wtf.iskra.core.session.AuthenticationError
import wtf.iskra.core.session.RegistrationError
import wtf.iskra.core.session.RegistrationProblem
import wtf.iskra.core.session.SignInFlow
import wtf.iskra.core.session.SignInOptions
import wtf.iskra.core.support.Log
import wtf.iskra.features.R
import wtf.iskra.features.support.words

/**
 * Поход в браузер и обратно. Возвращает callback URL или null, если человек закрыл браузер сам —
 * это не ошибка и не повод для сообщения.
 */
fun interface WebAuthentication {
    suspend fun run(url: String): String?
}

/** На первом шаге выбирают вход или регистрацию, на втором указывают сервер. */
class SignInModel<S>(
    private val flow: SignInFlow<S>,
    private val browser: WebAuthentication,
    private val scope: CoroutineScope,
    private val onSignedIn: (S) -> Unit,
    address: String = "",
    /** Режим соединения доступен до первого запроса. У демо-входа настройки моста нет. */
    private val requiresBridge: () -> Boolean = { false },
) {
    enum class Intent { SIGN_IN, CREATE_ACCOUNT }

    sealed interface Step {
        data object Welcome : Step
        data class EnteringAddress(val intent: Intent) : Step
        data class Methods(val options: SignInOptions) : Step
        data class Credentials(val options: SignInOptions, val intent: Intent) : Step
    }

    data class State(
        val address: String = "",
        val step: Step = Step.Welcome,
        val isBusy: Boolean = false,
        /** Всегда предложение и всегда о том, что делать дальше. */
        @StringRes val problem: Int? = null,
        /** Аргумент [problem], если в нём есть место: слово моста в «мост оборвал соединение: %s». */
        val problemArgument: String? = null,
        val username: String = "",
        val password: String = "",
        val needsCode: Boolean = false,
        val registrationCode: String = "",
    ) {
        val canContinue: Boolean get() = step is Step.EnteringAddress && address.isNotBlank() && !isBusy
        val canSubmit: Boolean get() = !isBusy && username.isNotBlank() && password.isNotEmpty() &&
            (!needsCode || registrationCode.isNotBlank())

        val typedName: String get() = address.trim().takeIf { it.startsWith("@") }?.drop(1)?.substringBefore(':', "").orEmpty()
        val server: String get() = address.trim().let { if (it.startsWith("@")) it.substringAfter(':', "") else it }
        val serverName: String
            get() = server.let { name ->
                listOf("https://", "http://").firstOrNull { name.startsWith(it, ignoreCase = true) }
                    ?.let { name.substring(it.length) } ?: name
            }.trimEnd('/')

        fun clearForm() = copy(username = "", password = "", registrationCode = "", needsCode = false,
            problem = null, problemArgument = null)

        /** Пароль не печатается даже случайно. */
        override fun toString() = "State(step=$step, busy=$isBusy, problem=$problem)"
    }

    private val mutableState = MutableStateFlow(State(address = address))
    val state: StateFlow<State> = mutableState.asStateFlow()

    fun setAddress(value: String) = mutableState.update { it.copy(address = value, problem = null) }
    fun setUsername(value: String) = mutableState.update { it.copy(username = value) }
    fun setPassword(value: String) = mutableState.update { it.copy(password = value) }
    fun setRegistrationCode(value: String) = mutableState.update { it.copy(registrationCode = value) }

    fun begin(intent: Intent) {
        if (state.value.isBusy || state.value.step != Step.Welcome) return
        mutableState.update { it.copy(step = Step.EnteringAddress(intent)) }
    }

    fun findServer() {
        val current = state.value
        val intent = (current.step as? Step.EnteringAddress)?.intent ?: return
        if (!current.canContinue) return
        if (current.address.trim().startsWith("@") &&
            (intent == Intent.CREATE_ACCOUNT || current.typedName.isEmpty() || current.server.isEmpty())) {
            mutableState.update { it.copy(problem = R.string.sign_in_problem_not_found) }
            return
        }
        mutableState.update { it.copy(isBusy = true) }
        scope.launch {
            val options = lookUp() ?: return@launch
            when (intent) {
                Intent.SIGN_IN -> mutableState.update {
                    when {
                        options.canUseSingleSignOn && !requiresBridge() -> it.copy(step = Step.Methods(options), username = current.typedName)
                        options.supportsPassword -> it.copy(step = Step.Credentials(options, intent), username = current.typedName)
                        else -> it.copy(problem = R.string.sign_in_problem_browser_needs_direct)
                    }
                }
                Intent.CREATE_ACCOUNT -> when {
                    options.supportsOAuth && options.supportsRegistration -> inBrowser(registering = true) { flow.registrationUrl() }
                    options.canTryPasswordRegistration -> mutableState.update { it.copy(step = Step.Credentials(options, intent)) }
                    else -> mutableState.update { it.copy(problem = R.string.sign_in_problem_no_registration) }
                }
            }
        }
    }

    fun usePassword() {
        val options = (state.value.step as? Step.Methods)?.options ?: return
        if (state.value.isBusy || !options.supportsPassword) return
        mutableState.update { it.copy(step = Step.Credentials(options, Intent.SIGN_IN), problem = null) }
    }

    fun back() {
        val current = state.value
        if (current.isBusy) return
        val previous = when (val step = current.step) {
            Step.Welcome -> return
            is Step.EnteringAddress -> Step.Welcome
            is Step.Methods -> Step.EnteringAddress(Intent.SIGN_IN)
            is Step.Credentials -> {
                if (step.intent == Intent.SIGN_IN && step.options.canUseSingleSignOn && !requiresBridge()) {
                    mutableState.update { it.clearForm().copy(step = Step.Methods(step.options), username = current.typedName) }
                    return
                }
                Step.EnteringAddress(step.intent)
            }
        }
        mutableState.update { it.clearForm().copy(step = previous, isBusy = true) }
        scope.launch {
            try { flow.cancelSignIn() } finally { mutableState.update { it.copy(isBusy = false) } }
        }
    }

    fun continueInBrowser() {
        if (state.value.isBusy || state.value.step !is Step.Methods) return
        scope.launch { inBrowser(registering = false) { flow.singleSignOnUrl() } }
    }

    fun submitCredentials() {
        val current = state.value
        val form = current.step as? Step.Credentials ?: return
        if (!current.canSubmit) return
        mutableState.update { it.copy(isBusy = true, problem = null) }
        scope.launch {
            try {
                var name = current.username.trim()
                val creating = form.intent == Intent.CREATE_ACCOUNT
                if (creating) {
                    name = try {
                        flow.registerWithPassword(name, current.password, current.registrationCode.trim())
                    } catch (error: RegistrationError) {
                        registrationFailed(error.problem)
                        return@launch
                    } catch (_: Exception) {
                        mutableState.update { it.copy(problem = R.string.sign_in_problem_registration_incomplete) }
                        return@launch
                    }
                }
                try {
                    finish(flow.signIn(name, current.password))
                } catch (_: AuthenticationError.AlreadySignedIn) {
                    alreadyOnTheDevice()
                } catch (_: Exception) {
                    // После успешного /register повторяем только вход.
                    mutableState.update {
                        if (creating) it.clearForm().copy(step = Step.Credentials(form.options, Intent.SIGN_IN),
                            username = name, problem = R.string.sign_in_problem_account_created)
                        else it.copy(problem = R.string.sign_in_problem_bad_credentials)
                    }
                }
            } finally {
                mutableState.update { it.copy(isBusy = false, password = "", registrationCode = "") }
            }
        }
    }

    private fun registrationFailed(reason: RegistrationProblem) {
        val message = when (reason) {
            RegistrationProblem.CLOSED -> R.string.sign_in_problem_registration_closed
            RegistrationProblem.UNSUPPORTED_CHECK -> R.string.sign_in_problem_registration_check
            RegistrationProblem.CODE_REQUIRED -> R.string.sign_in_problem_code_required
            RegistrationProblem.INVALID_CODE -> R.string.sign_in_problem_invalid_code
            RegistrationProblem.NAME_TAKEN -> R.string.sign_in_problem_name_taken
            RegistrationProblem.REJECTED -> R.string.sign_in_problem_registration_rejected
            RegistrationProblem.INCOMPLETE -> R.string.sign_in_problem_registration_incomplete
        }
        mutableState.update {
            when (reason) {
                RegistrationProblem.CLOSED, RegistrationProblem.UNSUPPORTED_CHECK ->
                    it.clearForm().copy(step = Step.EnteringAddress(Intent.CREATE_ACCOUNT), problem = message)
                RegistrationProblem.CODE_REQUIRED, RegistrationProblem.INVALID_CODE -> it.copy(needsCode = true, problem = message)
                else -> it.copy(problem = message)
            }
        }
    }

    private suspend fun lookUp(): SignInOptions? {
        mutableState.update { it.copy(isBusy = true, problem = null, problemArgument = null) }
        var argument: String? = null
        val problem = try {
            return flow.startSignIn(state.value.server)
        } catch (_: AuthenticationError.HomeserverNotFound) {
            R.string.sign_in_problem_not_found
        } catch (_: AuthenticationError.HomeserverUnreachable) {
            R.string.sign_in_problem_unreachable
        } catch (_: AuthenticationError.NoSupportedSignInMethod) {
            R.string.sign_in_problem_unsupported_method
        } catch (_: AuthenticationError.StorageUnavailable) {
            // К напечатанному отношения не имеет — не отправлять человека искать опечатку, которой нет.
            R.string.sign_in_problem_storage_unavailable
        } catch (error: AuthenticationError.BridgeRefused) {
            // По той же причине: адрес в порядке, мост туда не повезёт. SDK назвал бы это «не найден» и
            // отправил бы искать опечатку.
            val words = error.refusal.words()
            argument = words.argument as String?
            words.text
        } catch (_: AuthenticationError.BridgeUnavailable) {
            R.string.sign_in_problem_bridge_unavailable
        } catch (error: Exception) {
            Log.info(Log.Category.SESSION, "поиск сервера: ${Log.describe(error)}")
            R.string.sign_in_problem_unreachable
        } finally {
            mutableState.update { it.copy(isBusy = false) }
        }
        mutableState.update { it.copy(problem = problem, problemArgument = argument) }
        return null
    }

    private fun browserBlocked(): Boolean {
        if (!requiresBridge()) return false
        mutableState.update { it.copy(problem = R.string.sign_in_problem_browser_needs_direct) }
        return true
    }

    /** И вход, и регистрация проверяют маршрут до получения URL и перед запуском браузера. */
    private suspend fun inBrowser(registering: Boolean, address: suspend () -> String) {
        val incomplete = if (registering) R.string.sign_in_problem_registration_incomplete else R.string.sign_in_problem_sso_incomplete
        if (browserBlocked()) return
        mutableState.update { it.copy(isBusy = true, problem = null) }
        try {
            val url = try {
                address()
            } catch (error: Exception) {
                Log.error(Log.Category.SESSION, "не вышло понять, куда отправить браузер: ${Log.describe(error)}")
                mutableState.update { it.copy(problem = incomplete) }
                return
            }
            val callback = try {
                if (browserBlocked()) return
                browser.run(url) ?: return // человек закрыл браузер сам
            } catch (error: Exception) {
                // Ошибка, а не URL: в callback URL код авторизации.
                Log.error(Log.Category.SESSION, "браузер не вернулся: ${Log.describe(error)}")
                mutableState.update { it.copy(problem = incomplete) }
                return
            }
            try {
                finish(flow.completeSingleSignOn(callback))
            } catch (_: AuthenticationError.AlreadySignedIn) {
                alreadyOnTheDevice()
            } catch (error: Exception) {
                Log.error(Log.Category.SESSION, "сервер не закончил вход: ${Log.describe(error)}")
                mutableState.update { it.copy(problem = incomplete) }
            }
        } finally {
            mutableState.update { it.copy(isBusy = false) }
        }
    }

    /** Вошли в того, кто уже здесь. Попытки нет — экран возвращается к адресу и говорит почему. */
    private fun alreadyOnTheDevice() = mutableState.update {
        it.clearForm().copy(step = Step.EnteringAddress(Intent.SIGN_IN), isBusy = false, problem = R.string.sign_in_problem_already_signed_in)
    }

    private fun finish(session: S) {
        mutableState.update { it.clearForm().copy(isBusy = false) }
        onSignedIn(session)
    }
}
