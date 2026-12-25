package com.example.autob1.script

import android.content.Context
import android.hardware.camera2.CameraCharacteristics
import android.hardware.camera2.CameraManager
import android.os.Build
import java.util.Locale
import kotlin.math.hypot
import kotlin.math.roundToInt

/**
 * The cameras and lenses this phone lets apps use, for the photo action. Some phones only show
 * apps a few of their cameras; the separate lenses of a multi-lens camera appear as "logical:physical".
 */
object CameraLenses {

    data class Lens(val id: String, val label: String)

    fun list(context: Context): List<Lens> {
        val cm = context.getSystemService(CameraManager::class.java) ?: return emptyList()
        val out = mutableListOf<Pair<Lens, Float>>()
        val ids = try { cm.cameraIdList.toList() } catch (_: Exception) { emptyList() }
        for (id in ids) {
            val c = try { cm.getCameraCharacteristics(id) } catch (_: Exception) { continue }
            val facing = facingName(c)
            val eq = equivalentMm(c)
            out.add(Lens(id, "$facing · ${mm(eq)}  (camera $id)") to sortKey(c, eq))
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
                val physical = try { c.physicalCameraIds } catch (_: Exception) { emptySet() }
                for (p in physical) {
                    val pc = try { cm.getCameraCharacteristics(p) } catch (_: Exception) { continue }
                    val peq = equivalentMm(pc)
                    out.add(Lens("$id:$p", "$facing · ${mm(peq)} lens  (camera $id, lens $p)") to sortKey(pc, peq) + 0.001f)
                }
            }
        }
        return out.sortedBy { it.second }.map { it.first }.distinctBy { it.id }
    }

    /** Label for a saved camera id, or null when this phone doesn't show it to apps. */
    fun label(context: Context, id: String): String? = list(context).firstOrNull { it.id == id }?.label

    private fun facingName(c: CameraCharacteristics) = when (c.get(CameraCharacteristics.LENS_FACING)) {
        CameraCharacteristics.LENS_FACING_FRONT -> "Front"
        CameraCharacteristics.LENS_FACING_BACK -> "Back"
        else -> "External"
    }

    /** The lens's 35 mm-equivalent focal length (24 mm ≈ main, 13 mm ≈ ultra-wide, 70+ mm ≈ zoom). */
    private fun equivalentMm(c: CameraCharacteristics): Float? {
        val f = c.get(CameraCharacteristics.LENS_INFO_AVAILABLE_FOCAL_LENGTHS)?.firstOrNull() ?: return null
        val size = c.get(CameraCharacteristics.SENSOR_INFO_PHYSICAL_SIZE) ?: return null
        val diag = hypot(size.width, size.height)
        return if (diag > 0) f * 43.27f / diag else null
    }

    private fun mm(eq: Float?) = if (eq == null) "?" else String.format(Locale.US, "%d mm", eq.roundToInt()) +
        when {
            eq < 18 -> " ultra-wide"
            eq > 45 -> " zoom"
            else -> ""
        }

    /** Back cameras first, then by focal length. */
    private fun sortKey(c: CameraCharacteristics, eq: Float?) =
        (if (c.get(CameraCharacteristics.LENS_FACING) == CameraCharacteristics.LENS_FACING_BACK) 0f else 1000f) + (eq ?: 500f)
}
