package com.niefigger.wptoolkit.generator.proton

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** Session-only screen data. Never put credentials or exports in saveable state. */
internal class ProtonScreenState(initial: ProtonConfExporter.Options) {
    var options by mutableStateOf(initial)
        private set
    var sources by mutableStateOf<List<ProtonParser.Source>>(emptyList())
        private set
    var advanced by mutableStateOf(false)
    var result by mutableStateOf<ProtonStructuredExporter.Batch?>(null)
        private set
    var error by mutableStateOf<String?>(null)
        private set
    var busy by mutableStateOf(false)
        private set
    var resetRequested by mutableStateOf(false)
        private set
    val isEditing: Boolean get() = result?.outputs.isNullOrEmpty()
    val canConvert: Boolean get() = isEditing && !busy && !resetRequested && sources.isNotEmpty()
    private var operation: Job? = null
    private var operationId = 0L

    var revision = 0L
        private set
    var sourceRevision = 0L
        private set

    private fun invalidate() {
        revision++
        result = null
        error = null
    }

    fun change(next: ProtonConfExporter.Options) {
        options = next
        invalidate()
    }

    fun updateSources(next: List<ProtonParser.Source>) {
        if (sources == next) return
        sources = next.toList()
        sourceRevision++
        invalidate()
    }

    /** Reject imports completed after a reset or another source edit. */
    fun publishImport(expectedRevision: Long, next: List<ProtonParser.Source>): Boolean {
        if (sourceRevision != expectedRevision) return false
        updateSources(next)
        return true
    }

    /** Return to the editor without discarding imported files or options. */
    fun editConfiguration() {
        advanced = true
        invalidate()
    }

    fun requestReset() {
        if (!busy && (sources.isNotEmpty() || result != null || error != null)) resetRequested = true
    }

    fun dismissReset() { resetRequested = false }

    fun confirmReset() {
        if (!busy && resetRequested) reset()
    }

    fun reset() {
        cancelOperation()
        resetRequested = false
        sourceRevision++
        sources = emptyList()
        invalidate()
    }

    /** Owned by the visible screen; cancel when leaving its composition. */
    fun cancelOperation() {
        operationId++
        val active = operation
        operation = null
        busy = false
        active?.cancel()
    }

    private fun launchOperation(scope: CoroutineScope, block: suspend () -> Unit) {
        if (busy || resetRequested) return
        val id = ++operationId
        busy = true
        val job = scope.launch(start = CoroutineStart.UNDISPATCHED) {
            try { block() }
            finally {
                if (id == operationId) {
                    busy = false
                    operation = null
                }
            }
        }
        operation = job.takeUnless { it.isCompleted }
    }

    fun convert(scope: CoroutineScope) {
        if (!canConvert) return
        val snapshot = options
        val input = sources
        val expected = beginConversion()
        launchOperation(scope) {
            try {
                val converted = withContext(Dispatchers.Default) {
                    val context = currentCoroutineContext()
                    ProtonStructuredExporter.convert(input, snapshot) { context.ensureActive() }
                }
                currentCoroutineContext().ensureActive()
                publish(expected, converted)
            } catch (e: CancellationException) { throw e }
            catch (e: Exception) { fail(expected, e.message ?: "Conversion failed") }
        }
    }

    fun generateDomain(scope: CoroutineScope, presets: ProtonPresets, domain: String) {
        if (busy || resetRequested || !isEditing) return
        val expected = revision
        val snapshot = options
        launchOperation(scope) {
            try {
                val next = withContext(Dispatchers.Default) { presets.domainI1(snapshot, domain) }
                currentCoroutineContext().ensureActive()
                if (revision == expected) change(next)
            } catch (e: CancellationException) { throw e }
            catch (e: Exception) { fail(expected, e.message ?: "I1 generation failed") }
        }
    }

    fun beginConversion(): Long {
        invalidate()
        return revision
    }

    fun publish(expectedRevision: Long, batch: ProtonStructuredExporter.Batch) {
        if (revision == expectedRevision) result = batch
    }

    fun fail(expectedRevision: Long, message: String) {
        if (revision == expectedRevision) error = message
    }
}
