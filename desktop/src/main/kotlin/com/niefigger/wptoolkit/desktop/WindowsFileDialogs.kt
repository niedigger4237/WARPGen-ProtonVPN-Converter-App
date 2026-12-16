package com.niefigger.wptoolkit.desktop

import com.sun.jna.Function
import com.sun.jna.Memory
import com.sun.jna.Native
import com.sun.jna.Pointer
import com.sun.jna.WString
import com.sun.jna.platform.win32.Guid.GUID
import com.sun.jna.platform.win32.Ole32
import com.sun.jna.ptr.IntByReference
import com.sun.jna.ptr.PointerByReference
import java.io.File
import java.io.IOException

/** Windows Shell Common Item Dialog. Call on a background thread; the owner
 * is an HWND captured from the visible Compose window on the UI thread.
 * Each invocation owns its STA apartment and releases all COM references. */
internal object WindowsFileDialogs {
    private val openClass = "{DC1C5A9C-E88A-4DDE-A5A1-60F82A20AEF7}"
    private val openInterface = "{D57C7288-D4AD-4768-BE02-9D969532D960}"
    private val saveClass = "{C0B4E2F3-BA21-4773-8DBA-335EC946EB8B}"
    private val saveInterface = "{84BCCD23-5FDE-4CDB-AEA4-AF64B83D78AB}"

    private const val OVERWRITE_PROMPT = 0x2
    private const val NO_CHANGE_DIR = 0x8
    private const val PICK_FOLDERS = 0x20
    private const val FORCE_FILESYSTEM = 0x40
    private const val ALLOW_MULTISELECT = 0x200
    private const val PATH_MUST_EXIST = 0x800
    private const val FILE_MUST_EXIST = 0x1000
    private const val DONT_ADD_TO_RECENT = 0x02000000
    private val cancelled = 0x800704C7.toInt()
    private val fileSystemPath = 0x80058000.toInt()

    // Zero-based COM vtable slots from the Windows SDK interfaces.
    private object Dialog {
        const val SHOW = 3
        const val SET_FILE_TYPES = 4
        const val SET_FILE_TYPE_INDEX = 5
        const val SET_OPTIONS = 9
        const val GET_OPTIONS = 10
        const val SET_FILE_NAME = 15
        const val SET_TITLE = 17
        const val GET_RESULT = 20
        const val SET_DEFAULT_EXTENSION = 22
        const val GET_RESULTS = 27
    }

    private fun invoke(objectPtr: Pointer, slot: Int, vararg args: Any?): Int =
        Function.getFunction(objectPtr.getPointer(0).getPointer(slot.toLong() * Native.POINTER_SIZE),
            Function.ALT_CONVENTION).invokeInt(arrayOf(objectPtr, *args))

    private fun checked(result: Int, operation: String) {
        if (result < 0) throw IOException("$operation failed (HRESULT 0x" + Integer.toUnsignedString(result, 16) + ")")
    }

    private fun Pointer.call(slot: Int, operation: String, vararg args: Any?) =
        checked(invoke(this, slot, *args), operation)

    private fun Pointer.release() { invoke(this, 2) }

    private inline fun <T> withDialog(save: Boolean, block: (Pointer) -> T): T {
        val ole = Ole32.INSTANCE
        checked(ole.CoInitializeEx(null, 0x2 or 0x4).toInt(), "COM initialization")
        try {
            val ref = PointerByReference()
            checked(ole.CoCreateInstance(GUID(if (save) saveClass else openClass), null, 1,
                GUID(if (save) saveInterface else openInterface), ref).toInt(), "Create file dialog")
            val dialog = requireNotNull(ref.value)
            try { return block(dialog) } finally { dialog.release() }
        } finally { ole.CoUninitialize() }
    }

    private fun configure(dialog: Pointer, title: String, flags: Int) {
        val options = IntByReference()
        dialog.call(Dialog.GET_OPTIONS, "Get dialog options", options)
        dialog.call(Dialog.SET_OPTIONS, "Set dialog options",
            options.value or flags or FORCE_FILESYSTEM or NO_CHANGE_DIR or DONT_ADD_TO_RECENT or PATH_MUST_EXIST)
        dialog.call(Dialog.SET_TITLE, "Set dialog title", WString(title))
    }

    private fun filter(dialog: Pointer, description: String, pattern: String) {
        // COMDLG_FILTERSPEC contains exactly two pointers to UTF-16 strings.
        Memory((description.length + 1L) * Native.WCHAR_SIZE).use { label ->
            Memory((pattern.length + 1L) * Native.WCHAR_SIZE).use { spec ->
                Memory(2L * Native.POINTER_SIZE).use { pair ->
                    label.setWideString(0, description)
                    spec.setWideString(0, pattern)
                    pair.setPointer(0, label)
                    pair.setPointer(Native.POINTER_SIZE.toLong(), spec)
                    dialog.call(Dialog.SET_FILE_TYPES, "Set file filter", 1, pair)
                    dialog.call(Dialog.SET_FILE_TYPE_INDEX, "Set file filter index", 1)
                }
            }
        }
    }

    private fun show(dialog: Pointer, owner: Pointer): Boolean {
        val result = invoke(dialog, Dialog.SHOW, owner)
        if (result == cancelled) return false
        checked(result, "Show file dialog")
        return true
    }

    private fun path(item: Pointer): File {
        val result = PointerByReference()
        item.call(5, "Get shell item path", fileSystemPath, result)
        val text = requireNotNull(result.value)
        try { return File(text.getWideString(0)) }
        finally { Ole32.INSTANCE.CoTaskMemFree(text) }
    }

    private fun selected(dialog: Pointer): File {
        val ref = PointerByReference()
        dialog.call(Dialog.GET_RESULT, "Get selected item", ref)
        val item = requireNotNull(ref.value)
        try { return path(item) } finally { item.release() }
    }

    fun save(owner: Pointer, name: String): File? = withDialog(true) { dialog ->
        val ext = name.substringAfterLast('.', "")
        configure(dialog, "Save configuration", OVERWRITE_PROMPT)
        if (ext.isNotEmpty()) {
            filter(dialog, "${ext.uppercase()} configuration (*.$ext)", "*.$ext")
            dialog.call(Dialog.SET_DEFAULT_EXTENSION, "Set default extension", WString(ext))
        }
        dialog.call(Dialog.SET_FILE_NAME, "Set file name", WString(name))
        if (show(dialog, owner)) selected(dialog) else null
    }

    fun folder(owner: Pointer): File? = withDialog(false) { dialog ->
        configure(dialog, "Select destination folder", PICK_FOLDERS)
        if (show(dialog, owner)) selected(dialog) else null
    }

    fun open(owner: Pointer, catalog: Boolean = false): List<File> = withDialog(false) { dialog ->
        configure(dialog, if (catalog) "Open Proton catalog" else "Open WireGuard configurations", (if (catalog) 0 else ALLOW_MULTISELECT) or FILE_MUST_EXIST)
        if (catalog) filter(dialog, "Proton catalog (*.json)", "*.json")
        else filter(dialog, "WireGuard configurations (*.conf)", "*.conf")
        if (!show(dialog, owner)) return@withDialog emptyList()
        val ref = PointerByReference()
        dialog.call(Dialog.GET_RESULTS, "Get selected items", ref)
        val items = requireNotNull(ref.value)
        try {
            val count = IntByReference()
            items.call(7, "Get selected item count", count)
            List(count.value.coerceIn(0, 100)) { index ->
                val itemRef = PointerByReference()
                items.call(8, "Get selected item", index, itemRef)
                val item = requireNotNull(itemRef.value)
                try { path(item) } finally { item.release() }
            }
        } finally { items.release() }
    }
}
