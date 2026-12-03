package com.niefigger.wptoolkit.desktop

import com.niefigger.wptoolkit.generator.proton.ProtonImport
import com.niefigger.wptoolkit.generator.proton.ProtonParser
import com.sun.jna.Native
import com.sun.jna.Pointer
import java.awt.Component
import java.awt.Toolkit
import java.awt.datatransfer.StringSelection
import java.io.File
import javax.swing.JOptionPane
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

internal class DesktopFiles(
    private val window: Component,
    private val scope: CoroutineScope,
    private val sourceRevision: () -> Long,
    private val onSources: (Long, List<ProtonParser.Source>) -> Boolean,
    private val notify: (String) -> Unit
) {
    private var dialogOpen = false

    fun copy(text: String) {
        notify(runCatching {
            Toolkit.getDefaultToolkit().systemClipboard.setContents(StringSelection(text), null)
            "Configuration copied"
        }.getOrElse { "Unable to access clipboard" })
    }

    // Called on the Compose UI thread. Keep that thread free while the
    // owned Windows dialog runs its own modal message loop.
    private fun choose(block: suspend (Pointer) -> Unit) {
        if (dialogOpen) return
        dialogOpen = true
        scope.launch {
            try {
                val owner = Native.getComponentPointer(window)
                block(owner)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                notify("Unable to complete file operation (" + e.javaClass.simpleName + ")")
            } catch (e: LinkageError) {
                notify("Windows file dialog is unavailable")
            } finally {
                dialogOpen = false
            }
        }
    }

    fun pick() = choose { owner ->
        val revision = sourceRevision()
        val files = withContext(Dispatchers.IO) { WindowsFileDialogs.open(owner) }
        if (files.isEmpty()) return@choose
        val loaded = withContext(Dispatchers.IO) {
            var remaining = ProtonImport.MAX_BATCH_BYTES
            files.take(ProtonImport.MAX_FILES).mapNotNull { file -> runCatching {
                require(file.isFile && file.length() <= minOf(ProtonImport.MAX_BYTES, remaining))
                val text = file.inputStream().use { ProtonImport.read(it, remaining) }
                remaining -= ProtonImport.size(text)
                ProtonParser.Source(file.name, text)
            }.getOrNull() }
        }
        if (loaded.isNotEmpty() && !onSources(revision, loaded)) {
            notify("Import discarded because configurations changed")
            return@choose
        }
        notify("Loaded ${loaded.size} of ${files.size} files")
    }

    fun save(outputs: List<Pair<String, String>>) {
        if (outputs.isEmpty()) return
        choose { owner ->
            val targets: List<Pair<File, String>>
            if (outputs.size == 1) {
                val (name, content) = outputs.single()
                val chosen = withContext(Dispatchers.IO) { WindowsFileDialogs.save(owner, name) } ?: return@choose
                val suffix = "." + name.substringAfterLast('.')
                val target = if (chosen.name.endsWith(suffix, ignoreCase = true)) chosen else File(chosen.path + suffix)
                // The Shell confirms replacement of the selected path. If
                // normalization changes that path, confirm the actual target.
                if (target != chosen && target.exists() &&
                    JOptionPane.showConfirmDialog(window, "Replace ${target.name}?", "Save",
                        JOptionPane.YES_NO_OPTION) != JOptionPane.YES_OPTION) return@choose
                targets = listOf(target to content)
            } else {
                val dir = withContext(Dispatchers.IO) { WindowsFileDialogs.folder(owner) } ?: return@choose
                targets = outputs.mapNotNull { (name, content) ->
                    if (name != File(name).name || name == "." || name == ".." || name.contains(':')) null
                    else File(dir, name) to content
                }
            }
            val count = withContext(Dispatchers.IO) {
                targets.count { (file, content) -> runCatching {
                    WindowsExportWriter.write(file.toPath(), content, replace = outputs.size == 1)
                }.isSuccess }
            }
            notify("Saved $count of ${outputs.size} configurations (existing batch files skipped)")
        }
    }
}
