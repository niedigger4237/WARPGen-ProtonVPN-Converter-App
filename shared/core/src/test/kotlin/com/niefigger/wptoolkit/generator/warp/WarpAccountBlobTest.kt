package com.niefigger.wptoolkit.generator.warp

import java.io.ByteArrayInputStream
import org.junit.Assert.*
import org.junit.Test

class WarpAccountBlobTest {
    @Test fun readsExactBoundAndRejectsOversizedOrShortInput() {
        val max = WarpAccountCodec.MAX_ENCRYPTED_SIZE
        val valid = ByteArray(max) { 7 }
        assertArrayEquals(valid, WarpAccountBlob.read(ByteArrayInputStream(valid), 29))
        assertThrows(IllegalStateException::class.java) {
            WarpAccountBlob.read(ByteArrayInputStream(ByteArray(max + 1)), 1)
        }
        assertThrows(IllegalStateException::class.java) {
            WarpAccountBlob.read(ByteArrayInputStream(ByteArray(28)), 29)
        }
    }
}
