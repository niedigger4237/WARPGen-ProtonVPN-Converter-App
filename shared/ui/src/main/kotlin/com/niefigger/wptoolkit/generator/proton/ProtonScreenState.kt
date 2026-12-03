package com.niefigger.wptoolkit.generator.proton

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue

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

    fun reset() {
        sourceRevision++
        sources = emptyList()
        invalidate()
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
