package com.example.autob1.script

/**
 * Reads one pixel of the screen through Shizuku's `screencap` (shell user), without saving a
 * screenshot anywhere. Coordinates are screen pixels in the current orientation, the same space
 * as `input tap`. Each read takes a few hundred milliseconds.
 */
object ScreenColor {

    /** What `screencap` writes before the pixels: width, height, pixel format, header size. */
    private data class Header(val width: Int, val height: Int, val format: Int, val size: Int)

    @Volatile private var header: Header? = null

    private suspend fun readHeader(): Header? {
        // The header is 12 bytes on old Android versions and 16 on newer ones (plus a color space):
        // learn it from the total size.
        val r = ShellExec.run("screencap | head -c 16 | od -An -tu4; screencap | wc -c", 8000)
        val nums = r.output.trim().split(Regex("\\s+")).mapNotNull { it.toLongOrNull() }
        if (nums.size < 4) return null
        val w = nums[0].toInt(); val h = nums[1].toInt(); val f = nums[2].toInt()
        val total = nums.last()
        val size = (total - w.toLong() * h * 4).toInt()
        if (w <= 0 || h <= 0 || size !in 8..64) return null
        return Header(w, h, f, size)
    }

    /**
     * The color at ([x], [y]) as 0xRRGGBB, or null when it can't be read (outside the screen, or an
     * unknown pixel format). [fresh] re-reads the screen size, e.g. after a rotation.
     */
    suspend fun read(x: Int, y: Int, fresh: Boolean = false): Int? {
        var h = if (fresh) null else header
        if (h == null) { h = readHeader() ?: return null; header = h }
        if (x !in 0 until h.width || y !in 0 until h.height) {
            if (!fresh) return read(x, y, fresh = true) // maybe the screen turned
            return null
        }
        val offset = h.size.toLong() + (y.toLong() * h.width + x) * 4
        val r = ShellExec.run("screencap | tail -c +${offset + 1} | head -c 4 | od -An -tu1", 8000)
        val b = r.output.trim().split(Regex("\\s+")).mapNotNull { it.toIntOrNull() }
        if (b.size < 3) return null
        return when (h.format) {
            1, 2, 3 -> (b[0] shl 16) or (b[1] shl 8) or b[2]   // RGBA_8888, RGBX_8888, RGB_888
            5 -> (b[2] shl 16) or (b[1] shl 8) or b[0]         // BGRA_8888
            else -> null
        }
    }

    /**
     * The whole screen as a bitmap (kept in memory only, never saved), or null when it can't be
     * read. Raw `screencap` output is streamed through Shizuku; takes about half a second.
     */
    suspend fun capture(): android.graphics.Bitmap? = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
        kotlinx.coroutines.withTimeoutOrNull(10_000) {
            try {
                @Suppress("DEPRECATION")
                val p = rikka.shizuku.Shizuku.newProcess(arrayOf("screencap"), null, null)
                val bytes = try { p.inputStream.readBytes() } finally { p.destroy() }
                if (bytes.size < 16) return@withTimeoutOrNull null
                val bb = java.nio.ByteBuffer.wrap(bytes).order(java.nio.ByteOrder.LITTLE_ENDIAN)
                val w = bb.getInt(0); val h = bb.getInt(4); val f = bb.getInt(8)
                val pixels = w.toLong() * h * 4
                val headerSize = bytes.size - pixels
                if (w <= 0 || h <= 0 || headerSize !in 8..64) return@withTimeoutOrNull null
                if (f == 5) { // BGRA → RGBA
                    var i = headerSize.toInt()
                    while (i + 3 < bytes.size) { val t = bytes[i]; bytes[i] = bytes[i + 2]; bytes[i + 2] = t; i += 4 }
                } else if (f !in 1..2) return@withTimeoutOrNull null
                val bmp = android.graphics.Bitmap.createBitmap(w, h, android.graphics.Bitmap.Config.ARGB_8888)
                // ARGB_8888 is stored as R, G, B, A bytes: the same order as screencap's RGBA.
                bmp.copyPixelsFromBuffer(java.nio.ByteBuffer.wrap(bytes, headerSize.toInt(), pixels.toInt()))
                bmp.setHasAlpha(false) // RGBX leaves the 4th byte undefined
                bmp
            } catch (e: Exception) {
                android.util.Log.w("ScreenColor", "capture failed", e)
                null
            }
        }
    }
}
