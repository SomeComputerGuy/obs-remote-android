package io.github.somecomputerguy.obsremote.ui

import com.google.zxing.*
import com.google.zxing.BarcodeFormat
import com.google.zxing.BinaryBitmap
import com.google.zxing.common.HybridBinarizer
import com.google.zxing.qrcode.QRCodeReader
import com.google.zxing.qrcode.QRCodeWriter
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class QrLuminanceTest {
    private val text = "obsws://192.168.1.5:4455/pw"
    private val size = 240
    private val upright: ByteArray = QRCodeWriter().encode(text, BarcodeFormat.QR_CODE, size, size)
        .let { bm -> ByteArray(size * size) { i -> if (bm.get(i % size, i / size)) 0 else 255.toByte() } }

    private fun rot(m: ByteArray, turns: Int): ByteArray {
        var out = m; var w = size; var h = size
        repeat(turns) {
            val n = ByteArray(out.size)
            for (y in 0 until h) for (x in 0 until w) n[x * h + (h - 1 - y)] = out[y * w + x]
            out = n; val t = w; w = h; h = t
        }
        return out
    }

    @Test fun rotate90ClockwiseLiteral() {
        assertArrayEquals(byteArrayOf(3, 0, 4, 1, 5, 2), rotate90(byteArrayOf(0, 1, 2, 3, 4, 5), 3, 2))
    }

    @Test fun paddedCroppedFrameRotatesAndDecodes() {
        for (deg in listOf(90, 180, 270)) {
            val frame = rot(upright, (360 - deg) / 90)
            val stride = size + 11; val left = 7; val top = 5
            val data = ByteArray(stride * (top + size + 4)) { 0x55.toByte() }
            for (y in 0 until size) System.arraycopy(frame, y * size, data, (top + y) * stride + left, size)
            val src = qrLuminanceSource(data, stride, left, top, size, size, deg)
            assertArrayEquals(upright, src.matrix)
            assertEquals(text, QRCodeReader().decode(BinaryBitmap(HybridBinarizer(src))).text)
        }
    }

    @Test fun oversizedGeometryRejectedInLongMath() {
        val r = runCatching { qrLuminanceSource(ByteArray(16), Int.MAX_VALUE, 0, Int.MAX_VALUE - 1, 10, 10, 0) }
        assertTrue(r.exceptionOrNull() is FrameGeometryException)
    }
    @Test fun readerFailuresReturnNullAndCorruptFrameDoesNotThrow() {
        val bmp = BinaryBitmap(HybridBinarizer(qrLuminanceSource(upright, size, 0, 0, size, size, 0))); for (e in listOf(NotFoundException.getNotFoundInstance(), ChecksumException.getChecksumInstance(), FormatException.getFormatInstance())) assertEquals(null, decodeQrBitmap(bmp, FailingReader(e), emptyMap()))
        assertEquals(text, decodeQrBitmap(bmp, QRCodeReader(), emptyMap()))
        val bad = upright.copyOf(); for (y in 100..140) for (x in 100..140) { val i = y * size + x; bad[i] = if (bad[i] == 0.toByte()) 255.toByte() else 0 }; assertEquals(null, decodeQrBitmap(BinaryBitmap(HybridBinarizer(qrLuminanceSource(bad, size, 0, 0, size, size, 0))), QRCodeReader(), emptyMap()))
    }
    @Test fun geometryFailureReportRequiresCurrentCount() {
        assertTrue(shouldReportGeometryFailure(GEOMETRY_FAILURE_LIMIT, closed = false, stopped = false, sessionCurrent = true, generationCurrent = true))
        assertTrue(!shouldReportGeometryFailure(0, closed = false, stopped = false, sessionCurrent = true, generationCurrent = true))
        assertTrue(!shouldReportGeometryFailure(GEOMETRY_FAILURE_LIMIT - 1, closed = false, stopped = false, sessionCurrent = true, generationCurrent = true))
        assertTrue(!shouldReportGeometryFailure(GEOMETRY_FAILURE_LIMIT, closed = true, stopped = false, sessionCurrent = true, generationCurrent = true))
        assertTrue(!shouldReportGeometryFailure(GEOMETRY_FAILURE_LIMIT, closed = false, stopped = true, sessionCurrent = true, generationCurrent = true))
        assertTrue(!shouldReportGeometryFailure(GEOMETRY_FAILURE_LIMIT, closed = false, stopped = false, sessionCurrent = false, generationCurrent = true))
        assertTrue(!shouldReportGeometryFailure(GEOMETRY_FAILURE_LIMIT, closed = false, stopped = false, sessionCurrent = true, generationCurrent = false))
    }
    @Test fun decodeFailureEscalationRequiresLimitAndOpenScreen() {
        assertTrue(!shouldEscalateDecodeFailure(0, closed = false))
        assertTrue(!shouldEscalateDecodeFailure(GEOMETRY_FAILURE_LIMIT - 1, closed = false))
        assertTrue(shouldEscalateDecodeFailure(GEOMETRY_FAILURE_LIMIT, closed = false))
        assertTrue(shouldEscalateDecodeFailure(GEOMETRY_FAILURE_LIMIT + 1, closed = false))
        assertTrue(!shouldEscalateDecodeFailure(GEOMETRY_FAILURE_LIMIT, closed = true))
    }
    @Test fun decodeRuntimeAndOomPropagateInsteadOfGeometryFailure() {
        val bmp = BinaryBitmap(HybridBinarizer(qrLuminanceSource(upright, size, 0, 0, size, size, 0)))
        val runtime = IllegalStateException("boom")
        assertTrue(runCatching { decodeQrBitmap(bmp, ThrowingReader(runtime), emptyMap()) }.exceptionOrNull() === runtime)
        val oom = OutOfMemoryError("boom")
        assertTrue(runCatching { decodeQrBitmap(bmp, ThrowingReader(oom), emptyMap()) }.exceptionOrNull() === oom)
    }
    private class ThrowingReader(private val e: Throwable) : Reader {
        override fun decode(image: BinaryBitmap): Result = throw e
        override fun decode(image: BinaryBitmap, hints: MutableMap<DecodeHintType, *>): Result = throw e
        override fun reset() {} }
    private class FailingReader(private val e: Exception) : Reader {
        override fun decode(image: BinaryBitmap): Result = throw e
        override fun decode(image: BinaryBitmap, hints: MutableMap<DecodeHintType, *>): Result = throw e
        override fun reset() {} }
}
