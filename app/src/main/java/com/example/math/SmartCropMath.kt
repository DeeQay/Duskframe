package com.example.math

import com.example.model.AspectMode
import com.example.model.Geometry
import com.example.model.NormalizedPoint
import com.example.model.NormalizedRect
import kotlin.math.max
import kotlin.math.min

object SmartCropMath {

    /**
     * Transforms a normalized rectangle from unrotated source coordinates to rotated-view coordinates.
     */
    fun rectSourceToRotated(rect: NormalizedRect, rotation90: Int, flipH: Boolean): NormalizedRect {
        val normRot = ((rotation90 % 360) + 360) % 360
        // Inverse of rotatedToSourceMatrix:
        // Source (sx, sy) -> view (rx, ry):
        // 0:   rx = sx,     ry = sy
        // 90:  rx = 1 - sy, ry = sx
        // 180: rx = 1 - sx, ry = 1 - sy
        // 270: rx = sy,     ry = 1 - sx
        val corners = listOf(
            rect.left to rect.top,
            rect.right to rect.top,
            rect.left to rect.bottom,
            rect.right to rect.bottom
        ).map { (sx, sy) ->
            val (rx, ry) = when (normRot) {
                90 -> (1f - sy) to sx
                180 -> (1f - sx) to (1f - sy)
                270 -> sy to (1f - sx)
                else -> sx to sy
            }
            val finalX = if (flipH) 1f - rx else rx
            finalX to ry
        }
        return NormalizedRect(
            left = corners.minOf { it.first },
            top = corners.minOf { it.second },
            right = corners.maxOf { it.first },
            bottom = corners.maxOf { it.second }
        )
    }

    fun pointSourceToRotated(pt: NormalizedPoint, rotation90: Int, flipH: Boolean): NormalizedPoint {
        val r = rectSourceToRotated(NormalizedRect(pt.x, pt.y, pt.x, pt.y), rotation90, flipH)
        return NormalizedPoint(r.centerX, r.centerY)
    }

    /**
     * Computes Smart Crop geometry (zoom = 1, straighten = 0) centered on face boxes,
     * falling back to subject centroid, falling back to image center.
     */
    fun computeSmartCrop(
        sourceW: Int,
        sourceH: Int,
        outW: Int,
        outH: Int,
        aspectMode: AspectMode = AspectMode.RATIO_9_20,
        isLandscape: Boolean = false,
        rotation90: Int = 0,
        flipH: Boolean = false,
        faceBoxes: List<NormalizedRect>,
        subjectCentroid: NormalizedPoint?
    ): Geometry {
        val rot = GeometryMath.rotatedSourceSize(sourceW, sourceH, rotation90)
        val s0 = GeometryMath.baseScale(rot.width, rot.height, outW, outH)
        val cropW = (outW * s0) / rot.width.toFloat()
        val cropH = (outH * s0) / rot.height.toFloat()

        val bounds = GeometryMath.maxPanBounds(
            sourceW = sourceW,
            sourceH = sourceH,
            outW = outW,
            outH = outH,
            zoom = 1f,
            rotation90 = rotation90,
            straightenDeg = 0f
        )

        val rotatedFaces = faceBoxes.map { rectSourceToRotated(it, rotation90, flipH) }
        val rotatedCentroid = subjectCentroid?.let { pointSourceToRotated(it, rotation90, flipH) }

        var targetCenterX = 0.5f
        var targetCenterY = 0.5f

        if (rotatedFaces.isNotEmpty()) {
            val union = NormalizedRect(
                left = rotatedFaces.minOf { it.left }.coerceIn(0f, 1f),
                top = rotatedFaces.minOf { it.top }.coerceIn(0f, 1f),
                right = rotatedFaces.maxOf { it.right }.coerceIn(0f, 1f),
                bottom = rotatedFaces.maxOf { it.bottom }.coerceIn(0f, 1f)
            )
            targetCenterX = union.centerX

            if (bounds.y > 1e-4f) {
                val headTop = (union.top - 0.5f * union.height).coerceAtLeast(0f)
                // Place face-union center at 40% of crop height:
                // cropTop = centerY - 0.5*cropH; 40% down = cropTop + 0.4*cropH = centerY - 0.1*cropH
                var desiredCenterY = union.centerY + 0.1f * cropH

                // Keep top of head inside crop if face+headroom fits inside cropH
                val cropTop = desiredCenterY - 0.5f * cropH
                if (headTop < cropTop) {
                    val shiftToIncludeHead = headTop + 0.5f * cropH
                    // Only shift if it doesn't cut off the bottom of the face itself
                    if (union.bottom <= shiftToIncludeHead + 0.5f * cropH) {
                        desiredCenterY = shiftToIncludeHead
                    } else {
                        // Face is larger than crop: center on the face union
                        desiredCenterY = union.centerY
                    }
                }
                targetCenterY = desiredCenterY
            }
        } else if (rotatedCentroid != null) {
            targetCenterX = rotatedCentroid.x.coerceIn(0f, 1f)
            if (bounds.y > 1e-4f) {
                targetCenterY = rotatedCentroid.y.coerceIn(0f, 1f)
            }
        }

        val panX = (targetCenterX - 0.5f).coerceIn(-bounds.x, bounds.x)
        val panY = (targetCenterY - 0.5f).coerceIn(-bounds.y, bounds.y)

        return GeometryMath.constrain(
            Geometry(
                aspectMode = aspectMode,
                isLandscape = isLandscape,
                zoom = 1f,
                panX = panX,
                panY = panY,
                rotation90 = rotation90,
                straighten = 0f,
                flipH = flipH
            ),
            sourceW, sourceH, outW, outH
        )
    }
}
