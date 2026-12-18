package com.niefigger.wptoolkit.desktop

import com.niefigger.wptoolkit.generator.proton.ProtonImport
import com.niefigger.wptoolkit.generator.proton.ProtonParser
import com.niefigger.wptoolkit.generator.proton.ProtonScreenState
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
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

internal class DesktopFiles(
    private val window: Component,
    private val scope: CoroutineScope,
    private val proton: ProtonScreenState,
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
    private fun choose(onFinished: () -> Unit = {}, shouldNotify: () -> Boolean = { true }, block: suspend (Pointer) -> Unit) {
        if (dialogOpen) return
        dialogOpen = true
        scope.launch {
            try {
                val owner = Native.getComponentPointer(window)
                block(owner)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                if (shouldNotify()) notify("Unable to complete file operation (" + e.javaClass.simpleName + ")")
            } catch (e: LinkageError) {
                if (shouldNotify()) notify("Windows file dialog is unavailable")
            } finally {
                dialogOpen = false
                onFinished()
            }
        }
    }

    fun pick(catalog: Boolean = false) {
        if (dialogOpen) {
            notify("Previous file operation is still finishing")
            return
        }
        val token = proton.beginImport(catalog) ?: return
        choose(onFinished = { proton.finishImport(token) },
            shouldNotify = { proton.isImportCurrent(token) }) { owner ->
            val files = withContext(Dispatchers.IO) { WindowsFileDialogs.open(owner, catalog) }
            if (files.isEmpty() || !proton.isImportCurrent(token)) return@choose
            if (catalog) {
                require(files.size == 1)
                val records = proton.readImport(token) {
                    withContext(Dispatchers.IO) {
                        val file = files.single()
                        require(file.isFile && file.length() <= ProtonImport.MAX_CATALOG_BYTES)
                        val text = file.inputStream().use { ProtonImport.readCatalog(it) }
                        com.niefigger.wptoolkit.generator.proton.ProtonEndpointCatalog.parse(text).also { require(it.isNotEmpty()) }
                    }
                } ?: return@choose
                if (proton.publishCatalog(token, records)) notify("Catalog records: ${records.size}")
                return@choose
            }
            val loaded = proton.readImport(token) {
                withContext(Dispatchers.IO) {
                    var remaining = ProtonImport.MAX_BATCH_BYTES
                    files.take(ProtonImport.MAX_FILES).mapNotNull { file ->
                        currentCoroutineContext().ensureActive()
                        try {
                            require(file.isFile && file.length() <= minOf(ProtonImport.MAX_BYTES, remaining))
                            val text = file.inputStream().use { ProtonImport.read(it, remaining) }
                            currentCoroutineContext().ensureActive()
                            remaining -= ProtonImport.size(text)
                            ProtonParser.Source(file.name, text)
                        } catch (e: CancellationException) { throw e } catch (_: Exception) { null }
                    }
                }
            } ?: return@choose
            if (!proton.publishImport(token, loaded)) return@choose
            notify("Loaded ${loaded.size} of ${files.size} files")
        }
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
