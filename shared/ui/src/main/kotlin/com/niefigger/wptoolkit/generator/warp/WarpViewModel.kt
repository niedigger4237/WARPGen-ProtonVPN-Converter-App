package com.niefigger.wptoolkit.generator.warp

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update

internal class WarpViewModel(
    readAsset: (String) -> String,
    private val scope: CoroutineScope,
    private val registerDpi: (suspend ((Int, Int, DpiStrategySelector.Strategy) -> Unit) -> WarpRegistration.Account)? = null,
    private val registerNetwork: suspend (WarpApi.Connection) -> WarpRegistration.Account = WarpApi::register,
    private val accountStore: WarpAccountStore? = null
) {
    val availableTransports get() = if (registerDpi == null)
        listOf(Transport.AUTO, Transport.DIRECT, Transport.LOCAL_PROXY) else Transport.entries.toList()
    enum class Transport { AUTO, DIRECT, LOCAL_PROXY, BYEDPI }
    data class State(
        val settings: WarpGenerator.Settings = WarpGenerator.Settings(),
        val transport: Transport = Transport.AUTO,
        val accountAddress: String? = null,
        val output: WarpConfExporter.Output? = null,
        val busy: Boolean = false,
        val strategyProgress: String? = null,
        val error: String? = null,
        val resetRequested: Boolean = false,
        val rememberAccount: Boolean = false
    ) {
        /** An existing account can be reapplied without another registration. */
        val canShowEditActions: Boolean get() = accountAddress != null && (output == null || busy)
    }
    private val generator = WarpGenerator(readAsset)
    val presets get() = generator.presets
    val canRememberAccount: Boolean get() = accountStore != null
    private val mutableState = MutableStateFlow(State(rememberAccount = accountStore?.exists() == true))
    val state = mutableState.asStateFlow()
    private var account: WarpRegistration.Account? = null
    private var seed: WarpPresets.Seed? = null
    private var job: Job? = null
    @Volatile private var revision = 0L
    private var disposed = false

    // UI entry points must be called on the main thread.
    fun settings(value: WarpGenerator.Settings) {
        if (disposed || mutableState.value.busy || mutableState.value.settings == value) return
        mutableState.value = mutableState.value.copy(settings = value, error = null, output = null)
    }

    fun transport(value: Transport) {
        if (!disposed && !mutableState.value.busy && account == null && value in availableTransports)
            mutableState.value = mutableState.value.copy(transport = value)
    }

    /** Explicit opt-in; disabling removes the persisted copy immediately. */
    fun rememberAccount(value: Boolean) {
        val store = accountStore ?: return
        if (disposed || mutableState.value.busy || mutableState.value.resetRequested ||
            mutableState.value.rememberAccount == value) return
        try {
            if (!value) store.clear()
            mutableState.value = mutableState.value.copy(rememberAccount = value, error = null)
        } catch (_: Exception) {
            mutableState.value = mutableState.value.copy(error = "Cannot clear saved WARP account")
        }
    }

    fun editConfiguration() {
        if (!disposed && !mutableState.value.busy) {
            mutableState.value = mutableState.value.copy(output = null, error = null)
        }
    }

    fun generate() {
        // First generation needs a seed; editing reuses the current one.
        if (!disposed && !mutableState.value.busy && !mutableState.value.resetRequested) render(false)
    }

    fun regenerate() {
        // Randomize configuration parameters, not account credentials.
        if (!disposed && !mutableState.value.busy && !mutableState.value.resetRequested && account != null) render(true)
    }

    fun cancel() {
        // All transports now cancel their active call. Keep the UI busy until
        // the registration has unwound; another POST must not overlap it.
        job?.cancel()
    }

    fun requestResetAccount() {
        if (disposed || mutableState.value.busy || (account == null && !mutableState.value.rememberAccount)) return
        mutableState.value = mutableState.value.copy(resetRequested = true)
    }

    fun dismissResetAccount() {
        if (!disposed && mutableState.value.resetRequested)
            mutableState.value = mutableState.value.copy(resetRequested = false)
    }

    fun confirmResetAccount() {
        if (disposed || mutableState.value.busy || !mutableState.value.resetRequested) return
        try { accountStore?.clear() } catch (_: Exception) {
            mutableState.value = mutableState.value.copy(error = "Cannot clear saved WARP account", resetRequested = false)
            return
        }
        account = null
        seed = null
        mutableState.value = mutableState.value.copy(accountAddress = null, output = null,
            error = null, resetRequested = false)
    }

    /** End this session permanently; invalidate callbacks before cancelling work. */
    fun dispose() {
        if (disposed) return
        disposed = true
        revision++
        account = null
        seed = null
        val active = job
        job = null
        mutableState.value = State()
        active?.cancel()
    }

    private suspend fun register(transport: Transport, id: Long): WarpRegistration.Account {
        fun progress(message: String) {
            mutableState.update { state ->
                if (id == revision) state.copy(strategyProgress = message) else state
            }
        }

        suspend fun nativeDpi(): WarpRegistration.Account {
            currentCoroutineContext().ensureActive()
            WarpRateLimit.shared.check()
            return requireNotNull(registerDpi) { "Native ByeDPI is not available on this platform" }
                .invoke { index, count, strategy ->
                    progress("ByeDPI strategy $index/$count · ${strategy.name}")
                }
        }

        return when (transport) {
            Transport.AUTO -> {
                progress("Checking WARP API · Direct / TLS")
                try {
                    registerNetwork(WarpApi.Connection.Direct)
                } catch (failure: WarpApiHosts.PreflightUnavailable) {
                    // Only exhausted read-only preflight can trigger this transition.
                    // HTTP errors, TLS validation and ambiguous POST failures remain terminal.
                    currentCoroutineContext().ensureActive()
                    if (registerDpi == null) throw failure
                    progress("WARP API unavailable · trying ByeDPI")
                    nativeDpi()
                }
            }
            Transport.DIRECT -> registerNetwork(WarpApi.Connection.Direct)
            Transport.LOCAL_PROXY -> registerNetwork(WarpApi.Connection.LocalProxy)
            Transport.BYEDPI -> nativeDpi()
        }
    }

    private fun render(newSeed: Boolean) {
        val id = ++revision
        val snapshot = mutableState.value.copy(output = null)
        try {
            generator.validate(snapshot.settings)
        } catch (e: IllegalArgumentException) {
            mutableState.value = snapshot.copy(error = e.message, output = null)
            return
        }
        val existing = account
        val previousSeed = seed
        mutableState.value = snapshot.copy(busy = true, error = null, output = null)
        val started = scope.launch(start = CoroutineStart.UNDISPATCHED) {
            try {
                val saved = if (existing == null && snapshot.rememberAccount)
                    withContext(Dispatchers.IO) { accountStore?.load() } else null
                val current = existing ?: saved ?: register(snapshot.transport, id)
                if (id != revision) return@launch
                account = current
                mutableState.value = mutableState.value.copy(accountAddress = current.ipv4, strategyProgress = null)
                if (snapshot.rememberAccount && saved == null) {
                    withContext(Dispatchers.IO) { accountStore?.save(current) }
                }
                val currentSeed = if (newSeed || previousSeed == null) presets.newSeed() else previousSeed
                seed = currentSeed
                val output = withContext(Dispatchers.Default) {
                    generator.render(current, currentSeed, snapshot.settings)
                }
                if (id == revision) mutableState.value = mutableState.value.copy(output = output)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                if (id == revision) mutableState.value = mutableState.value.copy(
                    error = e.message ?: "WARP generation failed", output = null)
            } finally {
                if (id == revision) {
                    job = null
                    mutableState.value = mutableState.value.copy(busy = false, strategyProgress = null)
                }
            }
        }
        // An undispatched coroutine can fail synchronously before assignment.
        // Do not retain its completed job (or captured state) while idle.
        job = started.takeUnless { it.isCompleted }
    }
}
