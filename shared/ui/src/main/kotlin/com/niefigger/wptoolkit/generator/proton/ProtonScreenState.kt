package com.niefigger.wptoolkit.generator.proton

import com.niefigger.wptoolkit.generator.common.ToolkitPreferences
import com.niefigger.wptoolkit.generator.warp.WarpApi
import com.niefigger.wptoolkit.generator.warp.awgText
import com.niefigger.wptoolkit.generator.warp.MasqueExporter
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** Session-only screen data. Never put credentials or exports in saveable state. */
internal class ProtonScreenState(
    initial: ProtonConfExporter.Options,
    private val masqueSession: ProtonMasquePreparation.Session = ProtonMasquePreparation.Session(),
    private val awgSession: ProtonAwgPreparation.Session? = null,
    private val chainProbe: (suspend (String) -> Int)? = null,
    private val network: () -> Any? = { null },
    initialPreferences: ToolkitPreferences = ToolkitPreferences(),
    private val convertBatch: suspend (List<ProtonParser.Source>, ProtonConfExporter.Options) -> ProtonStructuredExporter.Batch =
        { input, options ->
            withContext(Dispatchers.Default) {
                val context = currentCoroutineContext()
                ProtonStructuredExporter.convert(input, options) { context.ensureActive() }
            }
        }
) {
    var diagnosticLines by mutableStateOf<List<String>>(emptyList())
        private set
    private fun recordDiagnostic(entry: ProtonDiagnostics.Entry) {
        val line = "${System.currentTimeMillis()} ${entry.line()}"
        diagnosticLines = (diagnosticLines + line).takeLast(200)
    }
    fun clearDiagnostics() { if (!busy) diagnosticLines = emptyList() }
    fun diagnosticsText(): String = "WP Toolkit Proton diagnostics v1 (epoch milliseconds)\n" + diagnosticLines.joinToString("\n")
    var catalog by mutableStateOf<List<ProtonEndpointCatalog.Record>>(emptyList())
        private set
    var nativeTransport by mutableStateOf<ProtonEndpointCatalog.Transport?>(null)
        private set
    var nativePort by mutableStateOf("")
        private set
    var nativeHost by mutableStateOf("")
    var tcpStrategy by mutableStateOf("split")
        private set

    fun changeTcpStrategy(value: String) {
        if (busy || resetRequested || nativeTransport != ProtonEndpointCatalog.Transport.TCP_BYEDPI ||
            value !in listOf("baseline", "split", "split_multi", "adaptive") || tcpStrategy == value) return
        tcpStrategy = value
        previousResult = null; previousOptions = null
        invalidate()
    }
        private set
    val manualTcpMode: Boolean get() =
        nativeTransport == ProtonEndpointCatalog.Transport.TCP_BYEDPI && catalog.isEmpty()
    private val tcpLookup = ProtonTcpEndpointLookup()
    var tcpLookupResult by mutableStateOf<ProtonTcpEndpointLookup.Result?>(null)
        private set
    val manualTcpEndpointValid: Boolean get() =
        ProtonNativeExporter.validManualTcpEndpoint(nativeHost, nativePort.toIntOrNull()) &&
            (tcpLookupResult?.ports.orEmpty().let { it.isEmpty() || nativePort.toIntOrNull()?.let(it::contains) == true })
    val canLookupTcp: Boolean get() = manualTcpMode && sources.size == 1 && isEditing && !busy && !resetRequested

    fun useManualTcpEndpoint() {
        if (!manualTcpMode || busy || resetRequested) return
        tcpLookupResult = null
        previousResult = null; previousOptions = null
        invalidate()
    }

    private fun clearTcpLookup() {
        if (tcpLookupResult?.host != null) {
            nativeHost = ""
            nativePort = ""
        }
        tcpLookupResult = null
    }

    fun findTcpEndpoint(scope: CoroutineScope,
                        lookup: (String, String) -> ProtonTcpEndpointLookup.Result = tcpLookup::lookup) {
        if (!canLookupTcp) return
        val source = sources.single()
        val snapshot = sourceRevision
        clearTcpLookup()
        launchOperation(scope) { id ->
            val found = withContext(Dispatchers.IO) {
                val parsed = try { ProtonParser.parse(source) } catch (_: Exception) { null }
                if (parsed == null) ProtonTcpEndpointLookup.Result(ProtonTcpEndpointLookup.Status.INVALID,
                    trace = listOf(ProtonTcpEndpointLookup.Trace(ProtonTcpEndpointLookup.Stage.INPUT,
                        kind = ProtonTcpEndpointLookup.Kind.SCHEMA)))
                else lookup(parsed.host, parsed.publicKey)
            }
            currentCoroutineContext().ensureActive()
            if (id != operationId || snapshot != sourceRevision || !manualTcpMode) return@launchOperation
            tcpLookupResult = found
            found.trace.forEach { trace ->
                recordDiagnostic(ProtonDiagnostics.Entry(ProtonDiagnostics.Event.TCP_LOOKUP, tcpTrace = trace))
            }
            found.host?.let { host ->
                nativeHost = host
                nativePort = found.ports.singleOrNull()?.toString().orEmpty()
                previousResult = null; previousOptions = null
                invalidate()
            }
        }
    }
    private var catalogImportToken: Long? = null
    var overMasque by mutableStateOf(false)
        private set
    val canUseAwg: Boolean get() = awgSession != null
    val canVerifyChain: Boolean get() = chainProbe != null
    private val standaloneHints = StrategyCache<AwgScope, ProtonStandalone.Candidate>({ System.nanoTime() / 1_000_000 })
    var standaloneVerification by mutableStateOf<String?>(null)
        private set
    private val hints = ProtonAwgNetworkCache<AwgScope>({ System.nanoTime() / 1_000_000 })
    var awgSelectionMode by mutableStateOf(initialPreferences.awgMode)
        private set
    var reuseAwg by mutableStateOf(initialPreferences.reuseAwg)
        private set
    fun selectAwgSelectionMode(value: ProtonAwgSelection.Mode) {
        if (busy || resetRequested || !autoSelectAwg || !warpAwg || !verifyChain) return
        awgSelectionMode = value
        invalidate()
    }
    fun selectReuseAwg(value: Boolean) {
        if (busy || resetRequested || !autoSelectAwg || !warpAwg || !verifyChain) return
        reuseAwg = value
        if (!value) { hints.clear(); standaloneHints.clear() }
        invalidate()
    }
    var autoSelectAwg by mutableStateOf(initialPreferences.autoAwg)
        private set
    var awgAttempt by mutableStateOf<Pair<Int, Int>?>(null)
        private set
    var selectedAwg by mutableStateOf<ProtonAwgSelection.Candidate?>(null)
        private set
    fun selectAutoAwg(value: Boolean) {
        if (busy || resetRequested || !overMasque || !warpAwg || !verifyChain) return
        autoSelectAwg = value
        invalidate()
    }
    var verifyChain by mutableStateOf(chainProbe != null && initialPreferences.verifyChain)
        private set
    var probeResult by mutableStateOf<ProtonMasqueChain.ProbeResult?>(null)
        private set
    fun selectVerifyChain(value: Boolean) {
        if (busy || resetRequested || !overMasque || (value && !canVerifyChain)) return
        verifyChain = value
        invalidate()
    }
    var warpAwg by mutableStateOf(false)
        private set
    fun selectWarpAwg(value: Boolean) {
        if (busy || resetRequested || !overMasque || (value && !canUseAwg)) return
        warpAwg = value
        invalidate()
    }
    var masqueLocalProxy by mutableStateOf(initialPreferences.localProxy)
        private set
    var masqueHttp by mutableStateOf(MasqueExporter.Http.H2)
        private set

    /** Preferences affect future conversions, not completed outputs or in-flight operations. */
    fun applyPreferences(value: ToolkitPreferences) {
        if (busy || resetRequested) return
        verifyChain = value.verifyChain && canVerifyChain
        autoSelectAwg = value.autoAwg
        awgSelectionMode = value.awgMode
        reuseAwg = value.reuseAwg
        if (!reuseAwg) { hints.clear(); standaloneHints.clear() }
        masqueLocalProxy = value.localProxy
    }

    fun selectOverMasque(value: Boolean) {
        if (busy || resetRequested || nativeTransport != ProtonEndpointCatalog.Transport.UDP || overMasque == value) return
        overMasque = value
        previousResult = null; previousOptions = null
        invalidate()
    }

    fun changeMasqueProxy(value: Boolean) {
        if (busy || resetRequested || !overMasque) return
        masqueLocalProxy = value
        invalidate()
    }

    fun changeMasqueHttp(value: MasqueExporter.Http) {
        if (busy || resetRequested || !overMasque) return
        masqueHttp = value
        invalidate()
    }

    fun selectNativeTransport(value: ProtonEndpointCatalog.Transport?) {
        if (busy || resetRequested || nativeTransport == value) return
        clearTcpLookup()
        nativeTransport = value
        tcpStrategy = "split"
        if (value != ProtonEndpointCatalog.Transport.UDP) overMasque = false
        nativePort = ""
        nativeHost = ""
        previousResult = null; previousOptions = null
        invalidate()
    }

    fun changeNativeHost(value: String) {
        if (busy || resetRequested || !manualTcpMode || value.length > 64) return
        if (tcpLookupResult?.host != null && nativeHost != value) {
            tcpLookupResult = null
            nativePort = ""
        }
        nativeHost = value
        previousResult = null; previousOptions = null
        invalidate()
    }

    fun changeNativePort(value: String) {
        if (busy || resetRequested || value.length > 5 || value.any { it !in '0'..'9' }) return
        nativePort = value
        previousResult = null; previousOptions = null
        invalidate()
    }

    fun clearCatalog() {
        if (busy || resetRequested) return
        catalog = emptyList()
        previousResult = null; previousOptions = null
        invalidate()
    }

    fun isCatalogImport(token: Long) = isImportCurrent(token) && catalogImportToken == token

    fun publishCatalog(token: Long, records: List<ProtonEndpointCatalog.Record>): Boolean {
        if (!isCatalogImport(token)) return false
        finishImport(token)
        clearTcpLookup()
        catalog = records.toList()
        nativeHost = ""
        if (nativeTransport == ProtonEndpointCatalog.Transport.TCP_BYEDPI) nativePort = ""
        previousResult = null; previousOptions = null
        invalidate()
        return true
    }

    var options by mutableStateOf(initial)
        private set
    var sources by mutableStateOf<List<ProtonParser.Source>>(emptyList())
        private set
    var advanced by mutableStateOf(false)
    var result by mutableStateOf<ProtonStructuredExporter.Batch?>(null)
        private set
    private var previousResult by mutableStateOf<ProtonStructuredExporter.Batch?>(null)
    private var previousOptions: ProtonConfExporter.Options? = null
    val canRestoreResult: Boolean get() = previousResult != null && !busy && !resetRequested && isEditing
    var error by mutableStateOf<String?>(null)
        private set
    private var operationBusy by mutableStateOf(false)
    private var importToken by mutableStateOf<Long?>(null)
    private var importRead: Job? = null
    val importing: Boolean get() = importToken != null
    val busy: Boolean get() = operationBusy || importing
    val canReset: Boolean get() = !operationBusy && !resetRequested &&
        (importing || sources.isNotEmpty() || result != null || error != null || catalog.isNotEmpty() || nativeTransport != null)
    var resetRequested by mutableStateOf(false)
        private set
    val isEditing: Boolean get() = result?.outputs.isNullOrEmpty()
    val canConvert: Boolean get() = isEditing && !busy && !resetRequested && sources.isNotEmpty() &&
        (!overMasque || sources.size == 1) &&
        (nativeTransport != null || options.format != ProtonConfExporter.Format.NF_AWG ||
            options.nfMode == null || sources.size == 1 && canVerifyChain) &&
        (nativeTransport == null || if (manualTcpMode) sources.size == 1 && manualTcpEndpointValid
            else (overMasque || catalog.isNotEmpty()) && sources.size <= ProtonImport.MAX_FILES &&
                (nativePort.isBlank() || nativePort.toIntOrNull()?.let { it in 1..65535 } == true))
    private var operation: Job? = null
    private var operationId = 0L

    var revision = 0L
        private set
    var sourceRevision = 0L
        private set

    private fun invalidate() {
        revision++
        result = null
        probeResult = null
        selectedAwg = null
        standaloneVerification = null
        awgAttempt = null
        error = null
    }

    fun change(next: ProtonConfExporter.Options) {
        if (operationBusy || resetRequested || options == next) return
        options = next
        invalidate()
    }

    fun updateSources(next: List<ProtonParser.Source>) {
        if (sources == next) return
        cancelImport()
        clearTcpLookup()
        sources = next.toList()
        previousResult = null
        previousOptions = null
        sourceRevision++
        invalidate()
    }

    /** Allocate a unique token before opening a native picker, not after reading. */
    fun beginImport(catalogMode: Boolean = false): Long? {
        if (busy || resetRequested || !isEditing) return null
        val token = ++sourceRevision
        importToken = token
        catalogImportToken = token.takeIf { catalogMode }
        return token
    }

    fun isImportCurrent(token: Long): Boolean = importToken == token && sourceRevision == token

    /** Own only the cancellable read, not the native file picker. Called on the UI dispatcher. */
    suspend fun <T> readImport(token: Long, read: suspend () -> T): T? = coroutineScope {
        if (!isImportCurrent(token) || importRead != null) return@coroutineScope null
        val job = requireNotNull(currentCoroutineContext()[Job])
        importRead = job
        try {
            currentCoroutineContext().ensureActive()
            val value = read()
            currentCoroutineContext().ensureActive()
            value
        } finally {
            if (importRead === job) importRead = null
        }
    }

    fun finishImport(token: Long) {
        if (importToken == token) {
            importToken = null
            catalogImportToken = null
        }
    }

    /** Ignore stale native picker/read callbacks, including after cancellation. */
    fun publishImport(token: Long, next: List<ProtonParser.Source>): Boolean {
        if (!isImportCurrent(token) || isCatalogImport(token)) return false
        finishImport(token)
        if (next.isNotEmpty()) updateSources(next)
        return true
    }

    fun cancelImport() {
        if (importing) {
            importToken = null
            catalogImportToken = null
            sourceRevision++
            val activeRead = importRead
            importRead = null
            activeRead?.cancel()
        }
    }

    /** Return to the editor without discarding imported files or options. */
    fun editConfiguration() {
        if (busy || resetRequested) return
        val completed = result?.takeIf { it.outputs.isNotEmpty() } ?: return
        previousResult = completed.takeIf { nativeTransport == null && standaloneVerification == null }
        previousOptions = options.takeIf { nativeTransport == null }
        options = completed.editorOptions ?: options
        advanced = true
        invalidate()
    }

    /** Discard editor changes, not the original imported files. */
    fun restoreResult() {
        if (!canRestoreResult) return
        val completed = previousResult ?: return
        options = previousOptions ?: options
        invalidate()
        result = completed
        previousResult = null
        previousOptions = null
    }

    fun requestReset() {
        if (canReset) resetRequested = true
    }

    fun dismissReset() { resetRequested = false }

    fun confirmReset() {
        if (!operationBusy && resetRequested) reset()
    }

    fun reset() {
        cancelOperation()
        cancelImport()
        resetRequested = false
        sourceRevision++
        clearTcpLookup()
        sources = emptyList()
        catalog = emptyList()
        nativeTransport = null
        tcpStrategy = "split"
        nativePort = ""
        nativeHost = ""
        overMasque = false
        warpAwg = false
        hints.clear()
        standaloneHints.clear()
        masqueHttp = MasqueExporter.Http.H2
        previousResult = null
        previousOptions = null
        invalidate()
    }

    // Conversion belongs to the app session, not a destination composition.
    private var conversionDiagnosticActive = false

    fun cancelOperation() {
        if (operationBusy && conversionDiagnosticActive) recordDiagnostic(ProtonDiagnostics.Entry(ProtonDiagnostics.Event.CANCELLED))
        conversionDiagnosticActive = false
        operationId++
        val active = operation
        operation = null
        if (operationBusy) revision++
        operationBusy = false
        awgAttempt = null
        active?.cancel()
    }

    fun cancelWork() {
        cancelOperation()
        cancelImport()
    }

    private fun launchOperation(scope: CoroutineScope, block: suspend (Long) -> Unit) {
        if (busy || resetRequested) return
        val id = ++operationId
        operationBusy = true
        val job = scope.launch(start = CoroutineStart.UNDISPATCHED) {
            try { block(id) }
            finally {
                if (id == operationId) {
                    operationBusy = false
                    conversionDiagnosticActive = false
                    awgAttempt = null
                    operation = null
                }
            }
        }
        operation = job.takeUnless { it.isCompleted }
    }

    fun convert(scope: CoroutineScope) {
        if (!canConvert) return
        val transport = nativeTransport
        val strategy = tcpStrategy.takeIf { transport == ProtonEndpointCatalog.Transport.TCP_BYEDPI }.orEmpty()
        val standalone = transport == null && options.format == ProtonConfExporter.Format.NF_AWG
        // Legacy controls remain in the editor, but cannot change a standalone peer.
        val snapshot = if (standalone) ProtonConfExporter.Options(format = options.format,
            nfProfile = options.nfProfile, nfDomain = options.nfDomain, nfMode = options.nfMode,
            nfJunkOverride = options.nfJunkOverride, junk = options.junk, jc = options.jc,
            nfCpsOverride = options.nfCpsOverride, nfCpsSizes = options.nfCpsSizes.toList(),
            jmin = options.jmin, jmax = options.jmax, noJunk = options.noJunk,
            awg3 = options.awg3, ranges = options.ranges) else options
        val input = sources
        val records = catalog
        val port = nativePort.toIntOrNull()
        val manualHost = nativeHost.takeIf { manualTcpMode }
        val chain = overMasque
        val awg = warpAwg
        val verify = chain && verifyChain
        val autoAwg = awg && verify && autoSelectAwg
        val mode = awgSelectionMode
        val remember = reuseAwg
        val connection = if (masqueLocalProxy) WarpApi.Connection.LocalProxy else WarpApi.Connection.Direct
        val masqueSettings = MasqueExporter.Settings(http = masqueHttp)
        val expected = beginConversion()
        launchOperation(scope) { id ->
            val report: (ProtonDiagnostics.Entry) -> Unit = { entry ->
                if (id == operationId && revision == expected) recordDiagnostic(entry)
            }
            var key: AwgScope? = null
            conversionDiagnosticActive = true
            report(ProtonDiagnostics.Entry(ProtonDiagnostics.Event.BEGIN))
            try {
                var measured: ProtonMasqueChain.ProbeResult? = null
                var selected: ProtonAwgSelection.Candidate? = null
                var verified: ProtonAwgSelection.StandaloneSelected<ProtonStandalone.Attempt, ProtonConfExporter.Output>? = null
                val converted = if (standalone && snapshot.nfMode != null) {
                    require(input.size == 1 && chainProbe != null)
                    val source = withContext(Dispatchers.Default) {
                        ProtonImport.size(input.single().text)
                        ProtonParser.parse(input.single(), nativeAwg = true)
                    }
                    report(ProtonDiagnostics.Entry(ProtonDiagnostics.Event.SOURCE_READY))
                    val context = ProtonStandalone.scope(source, snapshot)
                    key = networkScope(network, context)
                    val winner = ProtonStandalone.select(source, snapshot,
                        if (remember) standaloneHints.get(key) else null,
                        onAttempt = { index, total ->
                            if (id == operationId && revision == expected) awgAttempt = index to total
                        }, report = report, domains = withContext(Dispatchers.Default) { awgSession?.standaloneDomains().orEmpty() },
                        probe = { raw ->
                            if (key != null && key != networkScope(network, context)) throw ProtonDiagnostics.NetworkChanged()
                            val latency = chainProbe(raw)
                            if (key != null && key != networkScope(network, context)) throw ProtonDiagnostics.NetworkChanged()
                            latency
                        })
                    if (key != null && key != networkScope(network, context)) throw ProtonDiagnostics.NetworkChanged()
                    verified = winner
                    ProtonStructuredExporter.Batch(listOf(winner.prepared), emptyList())
                } else if (chain) {
                    // Resolve the Proton peer before making a registration request.
                    val proton = withContext(Dispatchers.Default) {
                        val source = ProtonParser.parse(input.single())
                        ProtonNativeExporter.exportForWarpChain(source, records, selectedPort = port)
                    }
                    report(ProtonDiagnostics.Entry(ProtonDiagnostics.Event.SOURCE_READY))
                    val prepared = if (autoAwg) {
                        key = networkScope(network, connection.javaClass.name)
                        val preferred = if (remember) hints.get(key) else null
                        val choices = withContext(Dispatchers.Default) { requireNotNull(awgSession).candidates(preferred) }
                        val choice = ProtonAwgSelection.select(
                            choices = choices,
                            mode = mode,
                            preferred = preferred,
                            onAttempt = { index, total ->
                                if (id == operationId && revision == expected) awgAttempt = index to total
                            },
                            prepare = { candidate ->
                                report(ProtonDiagnostics.Entry(ProtonDiagnostics.Event.CANDIDATE, candidate = candidate.diagnosticIndex))
                                requireNotNull(awgSession).prepare(proton, connection, candidate, report)
                            },
                            verify = { item -> ProtonWarpProbe.verify(item, report) { raw ->
                                if (key != null && key != networkScope(network, connection.javaClass.name)) throw ProtonDiagnostics.NetworkChanged()
                                val latency = requireNotNull(chainProbe)(raw)
                                if (key != null && key != networkScope(network, connection.javaClass.name)) throw ProtonDiagnostics.NetworkChanged()
                                latency
                            } }
                        )
                        if (key != null && key != networkScope(network, connection.javaClass.name)) throw ProtonDiagnostics.NetworkChanged()
                        measured = choice.latency
                        selected = choice.candidate
                        report(ProtonDiagnostics.Entry(ProtonDiagnostics.Event.SELECTED, candidate = choice.candidate.diagnosticIndex))
                        choice.prepared
                    } else {
                        val item = if (awg) requireNotNull(awgSession).prepare(proton, connection, report = report)
                            else masqueSession.prepare(proton, masqueSettings, connection, report)
                        report(ProtonDiagnostics.Entry(ProtonDiagnostics.Event.PREPARED))
                        if (verify) measured = ProtonWarpProbe.verify(item, report, requireNotNull(chainProbe))
                        if (awg && measured != null) selected = ProtonAwgSelection.DEFAULT
                        item
                    }
                    val base = if (awg) "proton-over-amneziawg" else "proton-over-masque"
                    val suffix = if (measured != null) "-verified.json" else "-unverified.json"
                    ProtonStructuredExporter.Batch(listOf(ProtonConfExporter.Output(base + suffix,
                        prepared.chainJson)), emptyList())
                } else if (standalone) convertBatch(input, snapshot).copy(editorOptions = null)
                else if (transport == null) convertBatch(input, snapshot) else
                    withContext(Dispatchers.Default) {
                        val context = currentCoroutineContext()
                        ProtonNativeExporter.convert(input, records, transport, port, manualHost = manualHost, tcpStrategy = strategy) { context.ensureActive() }
                    }
                currentCoroutineContext().ensureActive()
                if (id == operationId && revision == expected) {
                    publish(expected, converted)
                    verified?.let { winner ->
                        if (remember) standaloneHints.remember(key, winner.candidate.candidate)
                        standaloneVerification = "${winner.candidate.candidate.profile.name} · ${winner.latencyMs} ms"
                        report(ProtonDiagnostics.Entry(ProtonDiagnostics.Event.SELECTED,
                            ms = winner.latencyMs, cached = winner.reused,
                            candidate = ProtonAwgSelection.diagnosticCandidates.indexOfFirst {
                                it.nativeProfile == winner.candidate.candidate.profile
                            }))
                    }
                    probeResult = measured
                    selectedAwg = selected
                    if (autoAwg && remember && selected != null) hints.remember(key, selected)
                    report(ProtonDiagnostics.Entry(when {
                        converted.outputs.isEmpty() -> ProtonDiagnostics.Event.FAILURE
                        converted.errors.isNotEmpty() -> ProtonDiagnostics.Event.PARTIAL_SUCCESS
                        else -> ProtonDiagnostics.Event.SUCCESS
                    }))
                }
            } catch (e: CancellationException) { throw e }
            catch (e: Exception) {
                if (id == operationId && revision == expected) {
                    if (standalone && e is ProtonAwgSelection.StandaloneExhausted) standaloneHints.forget(key)
                    if (autoAwg && e is ProtonAwgSelection.Exhausted) hints.forget(key)
                    report(ProtonDiagnostics.Entry(ProtonDiagnostics.Event.FAILURE, ProtonDiagnostics.classify(e)))
                    fail(expected, if (standalone) awgText("NF Core AWG conversion failed. Check the input and diagnostics.",
                        "Не удалось создать NF Core AWG. Проверьте исходный файл и диагностику.")
                        else if (chain) "Conversion failed — see diagnostics (${ProtonDiagnostics.classify(e).name})" else e.message ?: "Conversion failed")
                }
            }
        }
    }

    fun generateDomain(scope: CoroutineScope, presets: ProtonPresets, domain: String) {
        if (busy || resetRequested || !isEditing) return
        val expected = revision
        val snapshot = options
        launchOperation(scope) { id ->
            try {
                val next = withContext(Dispatchers.Default) { presets.domainI1(snapshot, domain) }
                currentCoroutineContext().ensureActive()
                if (id == operationId && revision == expected) {
                    options = next
                    invalidate()
                }
            } catch (e: CancellationException) { throw e }
            catch (e: Exception) {
                if (id == operationId) fail(expected, e.message ?: "I1 generation failed")
            }
        }
    }

    fun beginConversion(): Long {
        invalidate()
        return revision
    }

    fun publish(expectedRevision: Long, batch: ProtonStructuredExporter.Batch) {
        if (revision == expectedRevision) {
            result = batch
            if (batch.outputs.isNotEmpty()) {
                previousResult = null
                previousOptions = null
            }
        }
    }

    fun fail(expectedRevision: Long, message: String) {
        if (revision == expectedRevision) error = message
    }
}
