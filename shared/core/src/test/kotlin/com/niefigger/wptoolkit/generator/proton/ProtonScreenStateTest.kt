package com.niefigger.wptoolkit.generator.proton

import org.junit.Assert.*
import org.junit.Test

class ProtonScreenStateTest {
    @Test fun retainedStateKeepsSettingsAndCompletedResultUntilReset() {
        val state = ProtonScreenState(ProtonConfExporter.Options())
        val sources = listOf(ProtonParser.Source("test.conf", "test"))
        state.updateSources(sources)
        state.advanced = true
        state.change(state.options.copy(noJunk = true))
        val batch = ProtonStructuredExporter.Batch(listOf(ProtonConfExporter.Output("test.conf", "output")), emptyList())
        state.publish(state.beginConversion(), batch)
        state.updateSources(sources.toList())
        assertSame(batch, state.result)
        assertTrue(state.options.noJunk)
        assertTrue(state.advanced)
        state.reset()
        assertTrue(state.sources.isEmpty())
        assertNull(state.result)
        assertTrue(state.options.noJunk)
    }

    @Test fun staleConversionCannotPublishAfterSourceOrOptionChanges() {
        val state = ProtonScreenState(ProtonConfExporter.Options())
        state.updateSources(listOf(ProtonParser.Source("first.conf", "first")))
        val old = state.beginConversion()
        state.updateSources(listOf(ProtonParser.Source("second.conf", "second")))
        val batch = ProtonStructuredExporter.Batch(emptyList(), listOf("old error"))
        state.publish(old, batch)
        state.fail(old, "old error")
        assertNull(state.result)
        assertNull(state.error)
        val next = state.beginConversion()
        state.change(state.options.copy(noJunk = true))
        state.publish(next, batch)
        assertNull(state.result)
    }
}
