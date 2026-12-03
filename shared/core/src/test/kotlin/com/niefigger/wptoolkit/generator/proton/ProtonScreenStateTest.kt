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

    @Test fun resetRejectsLateImportEvenIfSourcesWereEmpty() {
        val state = ProtonScreenState(ProtonConfExporter.Options())
        val revision = state.sourceRevision
        val loaded = listOf(ProtonParser.Source("test.conf", "test"))
        state.reset()
        assertFalse(state.publishImport(revision, loaded))
        assertTrue(state.sources.isEmpty())
        assertTrue(state.publishImport(state.sourceRevision, loaded))
        assertEquals(loaded, state.sources)
    }

    @Test fun sourceEditsInvalidateImportButOptionChangesDoNot() {
        val state = ProtonScreenState(ProtonConfExporter.Options())
        val revision = state.sourceRevision
        state.change(state.options.copy(noJunk = true))
        val first = listOf(ProtonParser.Source("first.conf", "first"))
        assertTrue(state.publishImport(revision, first))
        assertFalse(state.publishImport(revision, listOf(ProtonParser.Source("old.conf", "old"))))
        assertEquals(first, state.sources)
    }

    @Test fun editConfigurationKeepsSourcesAndOptionsAndRejectsStaleResult() {
        val state = ProtonScreenState(ProtonConfExporter.Options(noJunk = true,
            paddingHeaders = mapOf("s1" to "12", "h1" to "100-199")))
        val sources = listOf(ProtonParser.Source("test.conf", "test"))
        state.updateSources(sources)
        val options = state.options
        val sourceRevision = state.sourceRevision
        val revision = state.beginConversion()
        val batch = ProtonStructuredExporter.Batch(listOf(ProtonConfExporter.Output("test.conf", "output")), emptyList())
        state.publish(revision, batch)
        state.editConfiguration()
        assertNull(state.result)
        assertNull(state.error)
        assertTrue(state.advanced)
        assertEquals(sources, state.sources)
        assertEquals(options, state.options)
        assertEquals(sourceRevision, state.sourceRevision)
        state.publish(revision, batch)
        assertNull(state.result)
        state.publish(state.beginConversion(), batch)
        assertSame(batch, state.result)
    }

    @Test fun editorActionsRespectSourcesResultAndResetConfirmation() {
        val state = ProtonScreenState(ProtonConfExporter.Options())
        assertTrue(state.isEditing)
        assertFalse(state.canConvert)
        state.requestReset()
        assertFalse(state.resetRequested)
        val sources = listOf(ProtonParser.Source("test.conf", "test"))
        state.updateSources(sources)
        assertTrue(state.canConvert)
        val options = state.options
        state.requestReset()
        assertTrue(state.resetRequested)
        assertFalse(state.canConvert)
        state.dismissReset()
        assertTrue(state.canConvert)
        assertEquals(sources, state.sources)
        val batch = ProtonStructuredExporter.Batch(listOf(ProtonConfExporter.Output("test.conf", "output")), emptyList())
        state.publish(state.beginConversion(), batch)
        assertFalse(state.isEditing)
        assertFalse(state.canConvert)
        state.editConfiguration()
        assertTrue(state.canConvert)
        state.requestReset()
        state.confirmReset()
        assertTrue(state.sources.isEmpty())
        assertEquals(options, state.options)
        assertFalse(state.resetRequested)
        assertFalse(state.canConvert)
    }
}
