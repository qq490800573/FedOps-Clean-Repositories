package com.example.llamacppondevice.federated.inference

import org.junit.Assert.*
import org.junit.Test
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.io.File
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

class NpzParameterArchiveTest {
    private fun npy(dtype: String = "<f4", fortran: String = "False", shape: String = "(2,)", values: FloatArray = floatArrayOf(1f, -2f)): ByteArray {
        val header = "{'descr': '$dtype', 'fortran_order': $fortran, 'shape': $shape, }\n".toByteArray()
        return byteArrayOf(0x93.toByte(), 'N'.code.toByte(), 'U'.code.toByte(), 'M'.code.toByte(), 'P'.code.toByte(), 'Y'.code.toByte(), 1, 0) +
            ByteBuffer.allocate(2).order(ByteOrder.LITTLE_ENDIAN).putShort(header.size.toShort()).array() + header +
            ByteBuffer.allocate(values.size * 4).order(ByteOrder.LITTLE_ENDIAN).also { b -> values.forEach { b.putFloat(it) } }.array()
    }
    private fun rejects(bytes: ByteArray, shape: LongArray = longArrayOf(2)) {
        try { NpzParameterArchive.decode(bytes, shape); fail("Invalid NPY accepted") } catch (expected: IllegalArgumentException) { }
    }
    @Test fun readsFloat32WithShape() { assertArrayEquals(floatArrayOf(1f, -2f), NpzParameterArchive.decode(npy(), longArrayOf(2)), 0f) }
    @Test fun scalarSupported() { assertArrayEquals(floatArrayOf(3f), NpzParameterArchive.decode(npy(shape="()",values=floatArrayOf(3f)), longArrayOf()), 0f) }
    @Test fun rejectsDtypeAndFortran() { rejects(npy(dtype=">f4")); rejects(npy(dtype="|O")); rejects(npy(fortran="True")) }
    @Test fun rejectsShapeMismatch() { rejects(npy(), longArrayOf(1,2)) }
    @Test fun rejectsTruncatedPayload() { rejects(npy().dropLast(1).toByteArray()) }
    @Test fun rejectsTrailingPayload() { rejects(npy() + byteArrayOf(0)) }
    @Test fun rejectsNonfinite() { rejects(npy(values=floatArrayOf(Float.POSITIVE_INFINITY,0f))) }
    @Test fun rejectsHeaderOverflow() { val bytes=npy(); bytes[8]=0xff.toByte(); bytes[9]=0xff.toByte(); rejects(bytes) }
    @Test fun archiveRequiresExactParameterSet() {
        val archive=File.createTempFile("parameter-test-", ".npz")
        try {
            ZipOutputStream(archive.outputStream()).use { zip ->
                zip.putNextEntry(ZipEntry("weight.npy")); zip.write(npy()); zip.closeEntry()
            }
            assertArrayEquals(floatArrayOf(1f,-2f),NpzParameterArchive.read(archive,mapOf("weight" to longArrayOf(2))).getValue("weight").values,0f)
            try { NpzParameterArchive.read(archive,mapOf("other" to longArrayOf(2))); fail("Wrong parameter names accepted") } catch (expected: IllegalArgumentException) { }
        } finally { archive.delete() }
    }
}
