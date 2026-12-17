package com.example.features.studio

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Color
import android.graphics.Matrix
import android.media.ExifInterface
import android.net.Uri
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.exp
import kotlin.math.hypot
import kotlin.math.ln
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.math.sqrt

enum class StickerCutoutMode {
  AUTO_SUBJECT,
  LASSO_SMART_SNAP,
  ORIGINAL_RECT,
}

enum class StickerBrushAction {
  KEEP_OBJECT,
  ERASE_BACKGROUND,
}

enum class StickerTemplateId(val id: String) {
  DIE_CUT_CLEAN("die_cut_clean"),
  CAMERA_VIEWFINDER("camera_viewfinder"),
  POLAROID_TAPE("polaroid_tape"),
  VINTAGE_STAMP("vintage_stamp"),
  FILM_STRIP_FRAME("film_strip_frame"),
  TORN_SCRAPBOOK("torn_scrapbook"),
  ARCH_WINDOW("arch_window"),
  CIRCLE_SEAL("circle_seal"),
  BOTANICAL_OVAL("botanical_oval"),
  TICKET_STUB("ticket_stub"),
  SOFT_CLOUD_BADGE("soft_cloud_badge"),
  HEART_KEEPSAKE("heart_keepsake");

  companion object {
    fun fromId(id: String?): StickerTemplateId =
      entries.firstOrNull { it.id == id } ?: DIE_CUT_CLEAN
  }
}

data class StickerBrushStroke(
  val action: StickerBrushAction,
  val points: List<Pair<Float, Float>>,
  val radiusNorm: Float = 0.045f,
)

data class StickerCropRect(
  val left: Float = 0f,
  val top: Float = 0f,
  val right: Float = 1f,
  val bottom: Float = 1f,
) {
  fun normalized(): StickerCropRect {
    val l = left.coerceIn(0f, 0.9f)
    val t = top.coerceIn(0f, 0.9f)
    val r = right.coerceIn(l + 0.08f, 1f)
    val b = bottom.coerceIn(t + 0.08f, 1f)
    return StickerCropRect(l, t, r, b)
  }
}

data class StickerBorderOptions(
  val enabled: Boolean = true,
  val thicknessPx: Int = 14,
  val colorHex: String = "#FFFDF8",
  val doubleGoldTrim: Boolean = false,
  val shadowEnabled: Boolean = true,
)

data class DetectedObjectResult(
  val alpha: IntArray,
  val objectBounds: StickerCropRect,
  val coverageRatio: Float,
  val width: Int,
  val height: Int,
)

/**
 * Pure on-device smart object cutout, geodesic Minimum-Barrier saliency detection,
 * Euclidean distance-field die-cut border, and selection-overlay engine.
 * Works completely offline with no external Play Services download failures.
 */
object StickerCutoutEngine {

  private const val HIST_BINS = 8
  private const val HIST_SIZE = HIST_BINS * HIST_BINS * HIST_BINS
  private const val INF_DIST = 1e12f

  /**
   * Decodes an image [Uri] safely using ContentResolver with ExifInterface orientation fix.
   */
  fun decodeUriWithExifCorrection(context: Context, uri: Uri, maxDim: Int = 960): Bitmap? =
    runCatching {
      val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
      context.contentResolver.openInputStream(uri)?.use {
        BitmapFactory.decodeStream(it, null, bounds)
      }
      if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return null

      var sample = 1
      while (bounds.outWidth / sample > maxDim || bounds.outHeight / sample > maxDim) {
        sample *= 2
      }
      val decodeOpts =
        BitmapFactory.Options().apply {
          inSampleSize = sample
          inPreferredConfig = Bitmap.Config.ARGB_8888
        }
      val decoded =
        context.contentResolver.openInputStream(uri)?.use {
          BitmapFactory.decodeStream(it, null, decodeOpts)
        } ?: return null

      val orientation =
        runCatching {
          context.contentResolver.openInputStream(uri)?.use { input ->
            ExifInterface(input).getAttributeInt(
              ExifInterface.TAG_ORIENTATION,
              ExifInterface.ORIENTATION_NORMAL,
            )
          }
        }.getOrNull() ?: ExifInterface.ORIENTATION_NORMAL

      val matrix = Matrix()
      when (orientation) {
        ExifInterface.ORIENTATION_ROTATE_90 -> matrix.postRotate(90f)
        ExifInterface.ORIENTATION_ROTATE_180 -> matrix.postRotate(180f)
        ExifInterface.ORIENTATION_ROTATE_270 -> matrix.postRotate(270f)
        ExifInterface.ORIENTATION_FLIP_HORIZONTAL -> matrix.preScale(-1f, 1f)
        ExifInterface.ORIENTATION_FLIP_VERTICAL -> matrix.preScale(1f, -1f)
      }

      val rotated =
        if (!matrix.isIdentity) {
          val out = Bitmap.createBitmap(decoded, 0, 0, decoded.width, decoded.height, matrix, true)
          if (out !== decoded) decoded.recycle()
          out
        } else {
          decoded
        }

      ensureMaxDim(rotated, maxDim)
    }.getOrNull()

  fun ensureMaxDim(source: Bitmap, maxDim: Int): Bitmap {
    if (source.isRecycled) return source
    val w = source.width
    val h = source.height
    val longest = max(w, h)
    if (longest <= maxDim || longest <= 0) return source
    val scale = maxDim.toFloat() / longest.toFloat()
    val nw = (w * scale).roundToInt().coerceAtLeast(1)
    val nh = (h * scale).roundToInt().coerceAtLeast(1)
    val scaled = Bitmap.createScaledBitmap(source, nw, nh, true)
    if (scaled !== source && !source.isRecycled) source.recycle()
    return scaled
  }

  fun cropAndRotateBitmap(
    source: Bitmap,
    cropRect: StickerCropRect,
    rotationDegrees: Int,
    maxDim: Int = 560,
  ): Bitmap {
    if (source.isRecycled || source.width <= 0 || source.height <= 0) {
      return Bitmap.createBitmap(1, 1, Bitmap.Config.ARGB_8888)
    }
    val normRot = ((rotationDegrees % 360) + 360) % 360
    val rotated =
      if (normRot != 0) {
        val m = Matrix().apply { postRotate(normRot.toFloat()) }
        Bitmap.createBitmap(source, 0, 0, source.width, source.height, m, true)
      } else {
        source
      }

    val safe = cropRect.normalized()
    val x = (safe.left * rotated.width).roundToInt().coerceIn(0, (rotated.width - 1).coerceAtLeast(0))
    val y = (safe.top * rotated.height).roundToInt().coerceIn(0, (rotated.height - 1).coerceAtLeast(0))
    val w = ((safe.right - safe.left) * rotated.width).roundToInt().coerceIn(1, rotated.width - x)
    val h = ((safe.bottom - safe.top) * rotated.height).roundToInt().coerceIn(1, rotated.height - y)

    val cropped = Bitmap.createBitmap(rotated, x, y, w, h)
    if (rotated !== source && rotated !== cropped && !rotated.isRecycled) rotated.recycle()

    val longest = max(cropped.width, cropped.height)
    return if (longest > maxDim && longest > 0) {
      val scale = maxDim.toFloat() / longest.toFloat()
      val nw = (cropped.width * scale).roundToInt().coerceAtLeast(1)
      val nh = (cropped.height * scale).roundToInt().coerceAtLeast(1)
      val resized = Bitmap.createScaledBitmap(cropped, nw, nh, true)
      if (resized !== cropped && cropped !== source && !cropped.isRecycled) cropped.recycle()
      resized
    } else {
      cropped
    }
  }

  fun renderStickerBitmap(
    cropped: Bitmap,
    mode: StickerCutoutMode = StickerCutoutMode.AUTO_SUBJECT,
    lassoPolygon: List<Pair<Float, Float>> = emptyList(),
    brushStrokes: List<StickerBrushStroke> = emptyList(),
    sensitivity: Float = 0.55f,
    border: StickerBorderOptions = StickerBorderOptions(),
    trimOutput: Boolean = true,
    tapSeeds: List<Pair<Float, Float>> = emptyList(),
    template: StickerTemplateId = StickerTemplateId.DIE_CUT_CLEAN,
  ): Bitmap {
    if (cropped.isRecycled || cropped.width <= 0 || cropped.height <= 0) {
      return Bitmap.createBitmap(1, 1, Bitmap.Config.ARGB_8888)
    }
    val w = cropped.width.coerceAtLeast(1)
    val h = cropped.height.coerceAtLeast(1)
    val pixels = IntArray(w * h)
    cropped.getPixels(pixels, 0, w, 0, 0, w, h)

    val detection =
      analyzeAndDetectObject(
        pixels = pixels,
        width = w,
        height = h,
        mode = mode,
        lassoPolygon = lassoPolygon,
        brushStrokes = brushStrokes,
        sensitivity = sensitivity,
        tapSeeds = tapSeeds,
      )

    if (template != StickerTemplateId.DIE_CUT_CLEAN) {
      return StickerTemplateRenderer.renderFramedSticker(
        sourcePixels = pixels,
        alpha = detection.alpha,
        objectBounds = detection.objectBounds,
        width = w,
        height = h,
        mode = mode,
        template = template,
        border = border,
      )
    }

    val (outPixels, outW, outH) =
      applyDieCutStickerBorder(
        pixels = pixels,
        alpha = detection.alpha,
        width = w,
        height = h,
        border = border,
        trimToBounds = trimOutput,
      )

    return Bitmap.createBitmap(outPixels, outW, outH, Bitmap.Config.ARGB_8888)
  }

  /**
   * Renders an unmistakable high-clarity selection highlight on the source photo:
   * the detected object stays vivid 100%, unselected background is dimmed smoothly,
   * and a luminous gold contour line outlines the exact detected silhouette.
   */
  fun renderSelectionOverlayBitmap(
    cropped: Bitmap,
    alpha: IntArray,
  ): Bitmap {
    if (cropped.isRecycled || cropped.width <= 0 || cropped.height <= 0) {
      return Bitmap.createBitmap(1, 1, Bitmap.Config.ARGB_8888)
    }
    val w = cropped.width
    val h = cropped.height
    val n = w * h
    if (alpha.size != n) return cropped.copy(Bitmap.Config.ARGB_8888, false)

    val srcPixels = IntArray(n)
    cropped.getPixels(srcPixels, 0, w, 0, 0, w, h)
    val out = IntArray(n)

    for (y in 0 until h) {
      val row = y * w
      for (x in 0 until w) {
        val i = row + x
        val px = srcPixels[i]
        val sa = (px ushr 24) and 0xFF
        val r = (px ushr 16) and 0xFF
        val g = (px ushr 8) and 0xFF
        val b = px and 0xFF
        val a = alpha[i]

        if (a >= 128) {
          // Check 8-neighborhood (2px ring) for outer luminous selection outline
          var nearOutside = false
          for (dy in -1..1) {
            val ny = y + dy
            if (ny !in 0 until h) {
              nearOutside = true
              break
            }
            for (dx in -1..1) {
              val nx = x + dx
              if (nx !in 0 until w || alpha[ny * w + nx] < 128) {
                nearOutside = true
                break
              }
            }
            if (nearOutside) break
          }
          if (nearOutside) {
            // Crisp antique gold + bright ivory selection contour
            out[i] = (0xFF shl 24) or (246 shl 16) or (205 shl 8) or 106
          } else {
            out[i] = (sa shl 24) or (r shl 16) or (g shl 8) or b
          }
        } else {
          // Dimmed unselected backdrop so exact selection bounds stand out immediately
          val dr = (r * 0.42f + 16f).toInt().coerceIn(0, 255)
          val dg = (g * 0.40f + 12f).toInt().coerceIn(0, 255)
          val db = (b * 0.38f + 10f).toInt().coerceIn(0, 255)
          val da = if (sa < 32) sa else 255
          out[i] = (da shl 24) or (dr shl 16) or (dg shl 8) or db
        }
      }
    }
    return Bitmap.createBitmap(out, w, h, Bitmap.Config.ARGB_8888)
  }

  /**
   * Computes high-accuracy foreground segmentation alpha and tight object bounding rectangle.
   */
  fun analyzeAndDetectObject(
    pixels: IntArray,
    width: Int,
    height: Int,
    mode: StickerCutoutMode,
    lassoPolygon: List<Pair<Float, Float>> = emptyList(),
    brushStrokes: List<StickerBrushStroke> = emptyList(),
    sensitivity: Float = 0.55f,
    tapSeeds: List<Pair<Float, Float>> = emptyList(),
  ): DetectedObjectResult {
    val alpha =
      computeSmartCutoutAlpha(
        pixels = pixels,
        width = width,
        height = height,
        mode = mode,
        lassoPolygon = lassoPolygon,
        brushStrokes = brushStrokes,
        sensitivity = sensitivity,
        tapSeeds = tapSeeds,
      )
    val bounds = computeAlphaBoundsRect(alpha, width, height)
    val fgCount = alpha.count { it >= 128 }
    val coverage = if (alpha.isEmpty()) 0f else fgCount.toFloat() / alpha.size.toFloat()
    return DetectedObjectResult(
      alpha = alpha,
      objectBounds = bounds,
      coverageRatio = coverage,
      width = width,
      height = height,
    )
  }

  fun computeAlphaBoundsRect(alpha: IntArray, width: Int, height: Int): StickerCropRect {
    if (width <= 0 || height <= 0 || alpha.size != width * height) {
      return StickerCropRect(0f, 0f, 1f, 1f)
    }
    var minX = width
    var minY = height
    var maxX = -1
    var maxY = -1
    for (y in 0 until height) {
      val row = y * width
      for (x in 0 until width) {
        if (alpha[row + x] >= 128) {
          if (x < minX) minX = x
          if (x > maxX) maxX = x
          if (y < minY) minY = y
          if (y > maxY) maxY = y
        }
      }
    }
    if (maxX < minX || maxY < minY) {
      return StickerCropRect(0f, 0f, 1f, 1f)
    }
    return StickerCropRect(
      left = (minX.toFloat() / width).coerceIn(0f, 0.92f),
      top = (minY.toFloat() / height).coerceIn(0f, 0.92f),
      right = ((maxX + 1).toFloat() / width).coerceIn(0.08f, 1f),
      bottom = ((maxY + 1).toFloat() / height).coerceIn(0.08f, 1f),
    ).normalized()
  }

  /**
   * High-accuracy multi-stage on-device foreground object detector:
   * 1) Perceptual color features + multi-scale Sobel gradient edge magnitude
   * 2) Quantized outer-frame Background Prototype Clustering (top-16 background colors)
   * 3) 4-sweep Edge-Weighted Geodesic Minimum-Barrier Distance (isolates enclosed cores cleanly)
   * 4) Adaptive Salient Subject Core Discovery (handles off-center, large, or tall objects)
   * 5) Color-sensitive pairwise Ising MRF GrabCut refinement (6 iterations)
   * 6) Connected-component + enclosed-hole pruning + edge-preserving alpha feathering
   */
  fun computeSmartCutoutAlpha(
    pixels: IntArray,
    width: Int,
    height: Int,
    mode: StickerCutoutMode,
    lassoPolygon: List<Pair<Float, Float>> = emptyList(),
    brushStrokes: List<StickerBrushStroke> = emptyList(),
    sensitivity: Float = 0.55f,
    tapSeeds: List<Pair<Float, Float>> = emptyList(),
  ): IntArray {
    val n = width * height
    if (n == 0) return IntArray(0)

    val srcAlpha = IntArray(n) { i -> (pixels[i] ushr 24) and 0xFF }

    if (mode == StickerCutoutMode.ORIGINAL_RECT && brushStrokes.isEmpty()) {
      return srcAlpha
    }

    val lArr = FloatArray(n)
    val aArr = FloatArray(n)
    val bArr = FloatArray(n)
    val colorBin = IntArray(n)

    for (i in 0 until n) {
      val c = pixels[i]
      val r = ((c ushr 16) and 0xFF).toFloat()
      val g = ((c ushr 8) and 0xFF).toFloat()
      val b = (c and 0xFF).toFloat()
      val lum = 0.299f * r + 0.587f * g + 0.114f * b
      val chA = ((r - g) * 0.5f + 128f).coerceIn(0f, 255f)
      val chB = ((0.5f * (r + g) - b) * 0.5f + 128f).coerceIn(0f, 255f)
      lArr[i] = lum
      aArr[i] = chA
      bArr[i] = chB

      val qL = (lum / 32f).toInt().coerceIn(0, HIST_BINS - 1)
      val qA = (chA / 32f).toInt().coerceIn(0, HIST_BINS - 1)
      val qB = (chB / 32f).toInt().coerceIn(0, HIST_BINS - 1)
      colorBin[i] = (qL shl 6) or (qA shl 3) or qB
    }

    // Sobel perceptual gradient edge magnitude normalized to 0..1
    val edgeMag = FloatArray(n)
    var maxEdge = 1f
    for (y in 1 until height - 1) {
      val row = y * width
      for (x in 1 until width - 1) {
        val idx = row + x
        val gxL =
          -lArr[idx - width - 1] + lArr[idx - width + 1] -
            2f * lArr[idx - 1] + 2f * lArr[idx + 1] -
            lArr[idx + width - 1] + lArr[idx + width + 1]
        val gyL =
          -lArr[idx - width - 1] - 2f * lArr[idx - width] - lArr[idx - width + 1] +
            lArr[idx + width - 1] + 2f * lArr[idx + width] + lArr[idx + width + 1]
        val gxA = -aArr[idx - 1] + aArr[idx + 1] - bArr[idx - 1] + bArr[idx + 1]
        val gyA = -aArr[idx - width] + aArr[idx + width] - bArr[idx - width] + bArr[idx + width]
        val m = hypot(gxL, gyL) + hypot(gxA, gyA) * 1.55f
        edgeMag[idx] = m
        if (m > maxEdge) maxEdge = m
      }
    }
    val invMaxEdge = 1f / maxEdge
    for (i in 0 until n) edgeMag[i] = (edgeMag[i] * invMaxEdge).coerceIn(0f, 1f)

    // Rasterize user brush constraints (+ Keep / - Erase) and tap-object seeds
    val forcedFg = BooleanArray(n)
    val forcedBg = BooleanArray(n)
    for (stroke in brushStrokes) {
      if (stroke.points.isEmpty()) continue
      val rPx = max(2f, stroke.radiusNorm * max(width, height))
      val rSq = rPx * rPx
      for (pIdx in stroke.points.indices) {
        val (nx, ny) = stroke.points[pIdx]
        val cx = nx * (width - 1)
        val cy = ny * (height - 1)
        val x0 = max(0, (cx - rPx).toInt())
        val x1 = min(width - 1, (cx + rPx).toInt())
        val y0 = max(0, (cy - rPx).toInt())
        val y1 = min(height - 1, (cy + rPx).toInt())
        for (yy in y0..y1) {
          val dy = yy - cy
          val rowOff = yy * width
          for (xx in x0..x1) {
            val dx = xx - cx
            if (dx * dx + dy * dy <= rSq) {
              val id = rowOff + xx
              if (stroke.action == StickerBrushAction.KEEP_OBJECT) {
                forcedFg[id] = true
                forcedBg[id] = false
              } else {
                forcedBg[id] = true
                forcedFg[id] = false
              }
            }
          }
        }
      }
    }

    val tapSeedMask = BooleanArray(n)
    if (tapSeeds.isNotEmpty()) {
      val tapRadius = max(3f, min(width, height) * 0.045f)
      val tapRSq = tapRadius * tapRadius
      for ((nx, ny) in tapSeeds) {
        val cx = nx.coerceIn(0f, 1f) * (width - 1)
        val cy = ny.coerceIn(0f, 1f) * (height - 1)
        val x0 = max(0, (cx - tapRadius).toInt())
        val x1 = min(width - 1, (cx + tapRadius).toInt())
        val y0 = max(0, (cy - tapRadius).toInt())
        val y1 = min(height - 1, (cy + tapRadius).toInt())
        for (yy in y0..y1) {
          val dy = yy - cy
          val rowOff = yy * width
          for (xx in x0..x1) {
            val dx = xx - cx
            if (dx * dx + dy * dy <= tapRSq) {
              val id = rowOff + xx
              if (!forcedBg[id] && srcAlpha[id] >= 48) {
                tapSeedMask[id] = true
                forcedFg[id] = true
              }
            }
          }
        }
      }
    }

    // Mode ORIGINAL_RECT with manual brush erasures
    if (mode == StickerCutoutMode.ORIGINAL_RECT) {
      val rawMask = BooleanArray(n) { i -> srcAlpha[i] >= 96 && !forcedBg[i] }
      for (i in 0 until n) if (forcedFg[i]) rawMask[i] = true
      return featherMaskToAlpha(rawMask, edgeMag, srcAlpha, width, height)
    }

    val useLasso = mode == StickerCutoutMode.LASSO_SMART_SNAP && lassoPolygon.size >= 3
    val insideLasso = BooleanArray(n) { !useLasso }
    if (useLasso) {
      rasterizePolygon(lassoPolygon, width, height, insideLasso)
    }

    // Stage 1: Border / Outer-Frame Background Color Prototype Clustering
    val borderRing = BooleanArray(n)
    val bgBinCounts = IntArray(HIST_SIZE)
    val bgBinSumL = FloatArray(HIST_SIZE)
    val bgBinSumA = FloatArray(HIST_SIZE)
    val bgBinSumB = FloatArray(HIST_SIZE)

    if (useLasso) {
      val distOut = computeEuclideanDistanceField(BooleanArray(n) { !insideLasso[it] }, width, height)
      var maxInDist = 1f
      for (i in 0 until n) {
        if (insideLasso[i] && distOut[i] > maxInDist) maxInDist = distOut[i]
      }
      val rimWidth = max(3f, maxInDist * 0.14f)
      for (i in 0 until n) {
        if (!forcedFg[i] && srcAlpha[i] >= 48 && (!insideLasso[i] || distOut[i] <= rimWidth)) {
          borderRing[i] = true
          val bin = colorBin[i]
          bgBinCounts[bin]++
          bgBinSumL[bin] += lArr[i]
          bgBinSumA[bin] += aArr[i]
          bgBinSumB[bin] += bArr[i]
        }
      }
    } else {
      val padX = max(2, (width * 0.06f).toInt())
      val padY = max(2, (height * 0.06f).toInt())
      for (y in 0 until height) {
        val row = y * width
        for (x in 0 until width) {
          val i = row + x
          val onBorder = x < padX || x >= width - padX || y < padY || y >= height - padY
          if (onBorder && !forcedFg[i] && srcAlpha[i] >= 48) {
            borderRing[i] = true
            val bin = colorBin[i]
            bgBinCounts[bin]++
            bgBinSumL[bin] += lArr[i]
            bgBinSumA[bin] += aArr[i]
            bgBinSumB[bin] += bArr[i]
          }
        }
      }
    }

    // Pick top-16 background color clusters from the border frame
    val topBins =
      (0 until HIST_SIZE)
        .filter { bgBinCounts[it] > 0 }
        .sortedByDescending { bgBinCounts[it] }
        .take(16)
    val protoCount = topBins.size
    val protoL = FloatArray(protoCount)
    val protoA = FloatArray(protoCount)
    val protoB = FloatArray(protoCount)
    for (p in 0 until protoCount) {
      val bIdx = topBins[p]
      val cnt = bgBinCounts[bIdx].toFloat()
      protoL[p] = bgBinSumL[bIdx] / cnt
      protoA[p] = bgBinSumA[bIdx] / cnt
      protoB[p] = bgBinSumB[bIdx] / cnt
    }

    // Perceptual color distance of every pixel to nearest background prototype (0..1)
    val bgDistNorm = FloatArray(n)
    if (protoCount > 0) {
      for (i in 0 until n) {
        if (srcAlpha[i] < 48) continue
        val l = lArr[i]
        val a = aArr[i]
        val b = bArr[i]
        var minD2 = 1e9f
        for (p in 0 until protoCount) {
          val dl = (l - protoL[p]) * 0.72f
          val da = (a - protoA[p]) * 1.28f
          val db = (b - protoB[p]) * 1.28f
          val d2 = dl * dl + da * da + db * db
          if (d2 < minD2) minD2 = d2
        }
        bgDistNorm[i] = (sqrt(minD2) / 110f).coerceIn(0f, 1.5f)
      }
    }

    // Stage 2: Edge-Weighted 4-Sweep Geodesic Minimum-Barrier Distance from Background Frame
    val geoCost =
      computeBorderGeodesicMap(
        lArr = lArr,
        aArr = aArr,
        bArr = bArr,
        edgeMag = edgeMag,
        bgSeedBoundary = if (useLasso) BooleanArray(n) { !insideLasso[it] } else BooleanArray(n) { idx ->
          val x = idx % width
          val y = idx / width
          x == 0 || y == 0 || x == width - 1 || y == height - 1
        },
        forcedFg = forcedFg,
        width = width,
        height = height,
      )

    // Normalize geodesic barrier cleanly via robust percentile
    var maxGeo = 0.05f
    for (i in 0 until n) {
      if (geoCost[i] > maxGeo && geoCost[i] < 1e5f) maxGeo = geoCost[i]
    }
    val geoScale = 1f / max(0.08f, maxGeo * 0.72f)
    val geoNorm = FloatArray(n) { i -> (geoCost[i] * geoScale).coerceIn(0f, 1.5f) }

    // Stage 3: Adaptive Salient Subject Core Discovery (supports off-center, large & tall subjects)
    val fgLabel = BooleanArray(n)
    val fgSeedMask = BooleanArray(n)
    val saliency = FloatArray(n)

    var subjCx = width * 0.5f
    var subjCy = height * 0.5f
    var subjRx = width * 0.28f
    var subjRy = height * 0.28f

    if (tapSeeds.isNotEmpty()) {
      // Lock onto tap centroid & learned color similarity
      var sx = 0.0
      var sy = 0.0
      var sc = 0
      var tapSumL = 0f
      var tapSumA = 0f
      var tapSumB = 0f
      for (i in 0 until n) {
        if (tapSeedMask[i]) {
          sx += (i % width)
          sy += (i / width)
          tapSumL += lArr[i]
          tapSumA += aArr[i]
          tapSumB += bArr[i]
          sc++
        }
      }
      if (sc > 0) {
        subjCx = (sx / sc).toFloat()
        subjCy = (sy / sc).toFloat()
        val mL = tapSumL / sc
        val mA = tapSumA / sc
        val mB = tapSumB / sc
        for (i in 0 until n) {
          val dl = (lArr[i] - mL) * 0.7f
          val da = (aArr[i] - mA) * 1.25f
          val db = (bArr[i] - mB) * 1.25f
          val tapSim = exp(-(dl * dl + da * da + db * db) / 2400f)
          saliency[i] = (0.45f * geoNorm[i] + 0.35f * bgDistNorm[i] + 0.45f * tapSim).coerceIn(0f, 1.5f)
        }
      }
    } else {
      for (y in 0 until height) {
        val row = y * width
        val dyC = (y - height * 0.5f) / max(1f, height * 0.5f)
        for (x in 0 until width) {
          val i = row + x
          if (srcAlpha[i] < 48 || (useLasso && !insideLasso[i])) {
            saliency[i] = 0f
          } else {
            val dxC = (x - width * 0.5f) / max(1f, width * 0.5f)
            val centerTieBreak = (1f - 0.22f * hypot(dxC, dyC)).coerceIn(0.65f, 1f)
            saliency[i] =
              ((0.52f * geoNorm[i] + 0.40f * bgDistNorm[i] + 0.14f * edgeMag[i]) * centerTieBreak)
                .coerceIn(0f, 1.5f)
          }
        }
      }
    }

    // Discover adaptive foreground center & bounding radius from top-salient pixels
    var wSumX = 0.0
    var wSumY = 0.0
    var wSum = 0.0
    val salThresh = if (useLasso) 0.24f else 0.32f
    for (y in 0 until height) {
      val row = y * width
      for (x in 0 until width) {
        val i = row + x
        val s = saliency[i]
        if (s > salThresh && srcAlpha[i] >= 48 && insideLasso[i] && !forcedBg[i]) {
          val wt = (s - salThresh).toDouble()
          wSumX += x * wt
          wSumY += y * wt
          wSum += wt
          fgSeedMask[i] = true
          fgLabel[i] = true
        }
      }
    }

    if (wSum > 1.0) {
      subjCx = (wSumX / wSum).toFloat()
      subjCy = (wSumY / wSum).toFloat()
      var varX = 0.0
      var varY = 0.0
      for (y in 0 until height) {
        val row = y * width
        for (x in 0 until width) {
          val i = row + x
          if (fgSeedMask[i]) {
            val wt = (saliency[i] - salThresh).toDouble()
            val dx = x - subjCx
            val dy = y - subjCy
            varX += dx * dx * wt
            varY += dy * dy * wt
          }
        }
      }
      subjRx = max(width * 0.18f, sqrt(varX / wSum).toFloat() * 1.95f)
      subjRy = max(height * 0.18f, sqrt(varY / wSum).toFloat() * 1.95f)
    } else {
      // Fallback core seed if scene contrast is minimal
      val x0 = (width * 0.28f).toInt()
      val x1 = (width * 0.72f).toInt()
      val y0 = (height * 0.28f).toInt()
      val y1 = (height * 0.72f).toInt()
      for (y in y0..y1) {
        val row = y * width
        for (x in x0..x1) {
          val i = row + x
          if (srcAlpha[i] >= 48 && insideLasso[i]) {
            fgSeedMask[i] = true
            fgLabel[i] = true
          }
        }
      }
    }

    // Apply explicit user brush constraints
    for (i in 0 until n) {
      if (forcedFg[i]) {
        fgSeedMask[i] = true
        fgLabel[i] = true
      } else if (forcedBg[i]) {
        fgSeedMask[i] = false
        fgLabel[i] = false
      }
    }

    // Stage 4: GrabCut-Style Multi-Feature Energy Minimization (6 iterations)
    val fgHist = FloatArray(HIST_SIZE)
    val bgHist = FloatArray(HIST_SIZE)
    val smoothFg = FloatArray(HIST_SIZE)
    val smoothBg = FloatArray(HIST_SIZE)
    val nextLabel = BooleanArray(n)

    // Sensitivity 0..1 shifts acceptance cleanly without clipping objects
    val sensitivityBias = (sensitivity.coerceIn(0f, 1f) - 0.5f) * 2.1f

    repeat(6) { iter ->
      fgHist.fill(0.04f)
      bgHist.fill(0.04f)
      var fgTotal = HIST_SIZE * 0.04f
      var bgTotal = HIST_SIZE * 0.04f

      for (i in 0 until n) {
        if (srcAlpha[i] < 48) continue
        val bin = colorBin[i]
        val wBoost = if (forcedFg[i] || forcedBg[i]) 8f else 1f
        if (fgLabel[i]) {
          fgHist[bin] += wBoost
          fgTotal += wBoost
        } else {
          bgHist[bin] += wBoost
          bgTotal += wBoost
        }
      }

      smoothHistogram3D(fgHist, smoothFg, fgTotal)
      smoothHistogram3D(bgHist, smoothBg, bgTotal)

      for (y in 0 until height) {
        val row = y * width
        val yNorm = abs(y - subjCy) / subjRy
        for (x in 0 until width) {
          val i = row + x
          if (forcedFg[i]) {
            nextLabel[i] = true
            continue
          }
          if (forcedBg[i] || srcAlpha[i] < 48) {
            nextLabel[i] = false
            continue
          }
          if (useLasso && !insideLasso[i]) {
            nextLabel[i] = false
            continue
          }

          val bin = colorBin[i]
          val pFg = smoothFg[bin]
          val pBg = smoothBg[bin]
          val colorLogRatio = ln((pFg + 1e-6f) / (pBg + 1e-6f)).coerceIn(-5.5f, 5.5f)

          // Combine geodesic barrier + background prototype contrast + soft adaptive shape prior
          val geoBias = (geoNorm[i] - 0.26f) * 1.65f
          val bgProtoBias = (bgDistNorm[i] - 0.24f) * 1.45f

          val xNorm = abs(x - subjCx) / subjRx
          val radialDist = hypot(xNorm, yNorm).coerceIn(0f, 2.2f)
          val adaptivePrior =
            if (useLasso) (0.20f - 0.25f * radialDist)
            else (0.24f - 0.34f * radialDist)

          // Color-sensitive pairwise Ising smoothness (snaps tightly to real pixel boundaries!)
          var neighborVote = 0f
          var neighborWeightSum = 0f
          val l0 = lArr[i]
          val a0 = aArr[i]
          val b0 = bArr[i]
          val eSelf = edgeMag[i]

          fun accumNeighbor(nbIdx: Int, distScale: Float) {
            val dl = (l0 - lArr[nbIdx]) * 0.72f
            val da = (a0 - aArr[nbIdx]) * 1.28f
            val db = (b0 - bArr[nbIdx]) * 1.28f
            val colorDeltaSq = (dl * dl + da * da + db * db) / 2200f
            val edgeStop = max(eSelf, edgeMag[nbIdx]) * 3.8f
            val wN = distScale * exp(-3.6f * colorDeltaSq - edgeStop)
            neighborVote += if (fgLabel[nbIdx]) wN else -wN
            neighborWeightSum += wN
          }

          if (x > 0) accumNeighbor(i - 1, 1f)
          if (x < width - 1) accumNeighbor(i + 1, 1f)
          if (y > 0) accumNeighbor(i - width, 1f)
          if (y < height - 1) accumNeighbor(i + width, 1f)
          if (x > 0 && y > 0) accumNeighbor(i - width - 1, 0.7f)
          if (x < width - 1 && y > 0) accumNeighbor(i - width + 1, 0.7f)
          if (x > 0 && y < height - 1) accumNeighbor(i + width - 1, 0.7f)
          if (x < width - 1 && y < height - 1) accumNeighbor(i + width + 1, 0.7f)

          val smoothnessTerm =
            if (neighborWeightSum > 1e-4f) (neighborVote / neighborWeightSum) * 1.35f else 0f

          val dataEnergy =
            colorLogRatio * 0.78f +
              geoBias * 0.72f +
              bgProtoBias * 0.65f +
              adaptivePrior +
              sensitivityBias

          val score =
            if (iter == 0 && fgSeedMask[i]) dataEnergy + smoothnessTerm * 0.5f + 0.45f
            else dataEnergy + smoothnessTerm

          nextLabel[i] = score > 0f
        }
      }
      nextLabel.copyInto(fgLabel)
    }

    // Stage 5: Connected component & enclosed-hole cleanup (respecting Tap + Keep/Erase)
    cleanupSmallIslandsAndHoles(fgLabel, forcedFg, forcedBg, width, height)

    // Stage 6: Edge-preserving smooth alpha feather
    return featherMaskToAlpha(fgLabel, edgeMag, srcAlpha, width, height)
  }

  /**
   * 4-Sweep Edge-Weighted Minimum-Barrier / Geodesic Distance from image border.
   * Pixels separated from the outer frame by a strong color contrast or gradient edge receive
   * high barrier values, preventing background leaks into enclosed subject interiors.
   */
  private fun computeBorderGeodesicMap(
    lArr: FloatArray,
    aArr: FloatArray,
    bArr: FloatArray,
    edgeMag: FloatArray,
    bgSeedBoundary: BooleanArray,
    forcedFg: BooleanArray,
    width: Int,
    height: Int,
  ): FloatArray {
    val n = width * height
    val dist = FloatArray(n) { i ->
      if (bgSeedBoundary[i] && !forcedFg[i]) 0f else 1e6f
    }

    fun stepCost(from: Int, to: Int, baseStep: Float): Float {
      val dl = (lArr[from] - lArr[to]) * 0.72f
      val da = (aArr[from] - aArr[to]) * 1.28f
      val db = (bArr[from] - bArr[to]) * 1.28f
      val colorJump = sqrt(dl * dl + da * da + db * db) / 220f
      val edgeBarrier = max(edgeMag[from], edgeMag[to]) * 0.58f
      return baseStep * (0.004f + colorJump + edgeBarrier)
    }

    repeat(2) {
      // Top-left to bottom-right sweep
      for (y in 0 until height) {
        val row = y * width
        for (x in 0 until width) {
          val i = row + x
          if (forcedFg[i]) continue
          var best = dist[i]
          if (x > 0) best = min(best, dist[i - 1] + stepCost(i - 1, i, 1f))
          if (y > 0) best = min(best, dist[i - width] + stepCost(i - width, i, 1f))
          if (x > 0 && y > 0) best = min(best, dist[i - width - 1] + stepCost(i - width - 1, i, 1.414f))
          if (x < width - 1 && y > 0) best = min(best, dist[i - width + 1] + stepCost(i - width + 1, i, 1.414f))
          dist[i] = best
        }
      }
      // Bottom-right to top-left sweep
      for (y in height - 1 downTo 0) {
        val row = y * width
        for (x in width - 1 downTo 0) {
          val i = row + x
          if (forcedFg[i]) continue
          var best = dist[i]
          if (x < width - 1) best = min(best, dist[i + 1] + stepCost(i + 1, i, 1f))
          if (y < height - 1) best = min(best, dist[i + width] + stepCost(i + width, i, 1f))
          if (x < width - 1 && y < height - 1) best = min(best, dist[i + width + 1] + stepCost(i + width + 1, i, 1.414f))
          if (x > 0 && y < height - 1) best = min(best, dist[i + width - 1] + stepCost(i + width - 1, i, 1.414f))
          dist[i] = best
        }
      }
    }
    return dist
  }

  private fun smoothHistogram3D(src: FloatArray, dst: FloatArray, total: Float) {
    val invTotal = 1f / max(total, 1f)
    for (l in 0 until HIST_BINS) {
      for (a in 0 until HIST_BINS) {
        for (b in 0 until HIST_BINS) {
          var acc = 0f
          var wAcc = 0f
          for (dl in -1..1) {
            val nl = l + dl
            if (nl !in 0 until HIST_BINS) continue
            for (da in -1..1) {
              val na = a + da
              if (na !in 0 until HIST_BINS) continue
              for (db in -1..1) {
                val nb = b + db
                if (nb !in 0 until HIST_BINS) continue
                val w = if (dl == 0 && da == 0 && db == 0) 4f else 1f
                acc += src[(nl shl 6) or (na shl 3) or nb] * w
                wAcc += w
              }
            }
          }
          dst[(l shl 6) or (a shl 3) or b] = (acc / wAcc) * invTotal
        }
      }
    }
  }

  private fun rasterizePolygon(
    polygon: List<Pair<Float, Float>>,
    width: Int,
    height: Int,
    outInside: BooleanArray,
  ) {
    val m = polygon.size
    val px = FloatArray(m) { (polygon[it].first.coerceIn(0f, 1f)) * (width - 1) }
    val py = FloatArray(m) { (polygon[it].second.coerceIn(0f, 1f)) * (height - 1) }

    val interX = FloatArray(m)
    for (y in 0 until height) {
      val yf = y.toFloat() + 0.5f
      var nodes = 0
      var j = m - 1
      for (i in 0 until m) {
        val yi = py[i]
        val yj = py[j]
        if ((yi < yf && yj >= yf) || (yj < yf && yi >= yf)) {
          val denom = (yj - yi)
          if (abs(denom) > 1e-5f) {
            interX[nodes++] = px[i] + (yf - yi) / denom * (px[j] - px[i])
          }
        }
        j = i
      }
      if (nodes >= 2) {
        // Insertion sort small intersection array
        for (k in 1 until nodes) {
          val v = interX[k]
          var t = k - 1
          while (t >= 0 && interX[t] > v) {
            interX[t + 1] = interX[t]
            t--
          }
          interX[t + 1] = v
        }
        val row = y * width
        var idx = 0
        while (idx + 1 < nodes) {
          val x0 = max(0, interX[idx].toInt())
          val x1 = min(width - 1, interX[idx + 1].toInt())
          for (x in x0..x1) outInside[row + x] = true
          idx += 2
        }
      }
    }
  }

  private fun cleanupSmallIslandsAndHoles(
    fgMask: BooleanArray,
    forcedFg: BooleanArray,
    forcedBg: BooleanArray,
    width: Int,
    height: Int,
  ) {
    val n = width * height
    val visited = BooleanArray(n)
    val queue = IntArray(n)
    val components = ArrayList<Pair<IntArray, Boolean>>()
    var maxSize = 0

    for (start in 0 until n) {
      if (!fgMask[start] || visited[start]) continue
      var head = 0
      var tail = 0
      queue[tail++] = start
      visited[start] = true
      var touchesKeep = false
      while (head < tail) {
        val cur = queue[head++]
        if (forcedFg[cur]) touchesKeep = true
        val x = cur % width
        val y = cur / width
        if (x > 0 && fgMask[cur - 1] && !visited[cur - 1]) {
          visited[cur - 1] = true; queue[tail++] = cur - 1
        }
        if (x < width - 1 && fgMask[cur + 1] && !visited[cur + 1]) {
          visited[cur + 1] = true; queue[tail++] = cur + 1
        }
        if (y > 0 && fgMask[cur - width] && !visited[cur - width]) {
          visited[cur - width] = true; queue[tail++] = cur - width
        }
        if (y < height - 1 && fgMask[cur + width] && !visited[cur + width]) {
          visited[cur + width] = true; queue[tail++] = cur + width
        }
      }
      if (tail > maxSize) maxSize = tail
      components.add(queue.copyOf(tail) to touchesKeep)
    }

    val minKeepSize = max(24, (maxSize * 0.12f).toInt())
    fgMask.fill(false)
    for ((compIndices, touchesKeep) in components) {
      if (compIndices.size >= minKeepSize || touchesKeep) {
        for (idx in compIndices) fgMask[idx] = true
      }
    }

    // Fill tiny enclosed background speckles unless explicitly erased
    val outsideBg = BooleanArray(n)
    var tail = 0
    for (x in 0 until width) {
      if (!fgMask[x]) {
        outsideBg[x] = true; queue[tail++] = x
      }
      val bot = (height - 1) * width + x
      if (!fgMask[bot] && !outsideBg[bot]) {
        outsideBg[bot] = true; queue[tail++] = bot
      }
    }
    for (y in 0 until height) {
      val leftIdx = y * width
      if (!fgMask[leftIdx] && !outsideBg[leftIdx]) {
        outsideBg[leftIdx] = true; queue[tail++] = leftIdx
      }
      val rightIdx = leftIdx + width - 1
      if (!fgMask[rightIdx] && !outsideBg[rightIdx]) {
        outsideBg[rightIdx] = true; queue[tail++] = rightIdx
      }
    }

    var head = 0
    while (head < tail) {
      val cur = queue[head++]
      val x = cur % width
      val y = cur / width
      if (x > 0 && !fgMask[cur - 1] && !outsideBg[cur - 1]) {
        outsideBg[cur - 1] = true; queue[tail++] = cur - 1
      }
      if (x < width - 1 && !fgMask[cur + 1] && !outsideBg[cur + 1]) {
        outsideBg[cur + 1] = true; queue[tail++] = cur + 1
      }
      if (y > 0 && !fgMask[cur - width] && !outsideBg[cur - width]) {
        outsideBg[cur - width] = true; queue[tail++] = cur - width
      }
      if (y < height - 1 && !fgMask[cur + width] && !outsideBg[cur + width]) {
        outsideBg[cur + width] = true; queue[tail++] = cur + width
      }
    }

    // Only fill small holes (< 0.6% of total area) and never override user Erase strokes
    val maxHoleFill = max(16, (n * 0.006f).toInt())
    visited.fill(false)
    for (start in 0 until n) {
      if (fgMask[start] || outsideBg[start] || visited[start]) continue
      var hHead = 0
      var hTail = 0
      queue[hTail++] = start
      visited[start] = true
      var touchesErase = false
      while (hHead < hTail) {
        val cur = queue[hHead++]
        if (forcedBg[cur]) touchesErase = true
        val x = cur % width
        val y = cur / width
        if (x > 0 && !fgMask[cur - 1] && !outsideBg[cur - 1] && !visited[cur - 1]) {
          visited[cur - 1] = true; queue[hTail++] = cur - 1
        }
        if (x < width - 1 && !fgMask[cur + 1] && !outsideBg[cur + 1] && !visited[cur + 1]) {
          visited[cur + 1] = true; queue[hTail++] = cur + 1
        }
        if (y > 0 && !fgMask[cur - width] && !outsideBg[cur - width] && !visited[cur - width]) {
          visited[cur - width] = true; queue[hTail++] = cur - width
        }
        if (y < height - 1 && !fgMask[cur + width] && !outsideBg[cur + width] && !visited[cur + width]) {
          visited[cur + width] = true; queue[hTail++] = cur + width
        }
      }
      if (!touchesErase && hTail <= maxHoleFill) {
        for (k in 0 until hTail) fgMask[queue[k]] = true
      }
    }
  }

  private fun featherMaskToAlpha(
    fgMask: BooleanArray,
    edgeMag: FloatArray,
    srcAlpha: IntArray,
    width: Int,
    height: Int,
  ): IntArray {
    val n = width * height
    val out = IntArray(n)
    for (y in 0 until height) {
      val row = y * width
      for (x in 0 until width) {
        val i = row + x
        var sum = 0
        var count = 0
        for (dy in -1..1) {
          val ny = y + dy
          if (ny !in 0 until height) continue
          val nRow = ny * width
          for (dx in -1..1) {
            val nx = x + dx
            if (nx !in 0 until width) continue
            val weight = if (dx == 0 && dy == 0) 3 else 1
            if (fgMask[nRow + nx]) sum += 255 * weight
            count += weight
          }
        }
        val smooth = sum / max(1, count)
        val sharpEdge = edgeMag[i] > 0.22f
        val merged =
          if (fgMask[i]) {
            if (sharpEdge) max(smooth, 232) else max(smooth, 190)
          } else {
            if (sharpEdge && smooth < 120) 0 else if (smooth < 40) 0 else smooth
          }
        out[i] = ((merged * srcAlpha[i]) / 255).coerceIn(0, 255)
      }
    }
    return out
  }

  /**
   * Exact linear-time O(W * H) 2D Euclidean Distance Transform (Felzenszwalb & Huttenlocher).
   * Returns pixel distance to the nearest true element in [seeds].
   */
  fun computeEuclideanDistanceField(seeds: BooleanArray, width: Int, height: Int): FloatArray {
    val n = width * height
    val f = FloatArray(n) { i -> if (seeds[i]) 0f else INF_DIST }
    val colPassed = FloatArray(n)
    val v = IntArray(max(width, height))
    val z = FloatArray(max(width, height) + 1)

    // Transform columns first
    val colIn = FloatArray(height)
    val colOut = FloatArray(height)
    for (x in 0 until width) {
      for (y in 0 until height) colIn[y] = f[y * width + x]
      edt1d(colIn, colOut, height, v, z)
      for (y in 0 until height) colPassed[y * width + x] = colOut[y]
    }

    // Transform rows next
    val rowIn = FloatArray(width)
    val rowOut = FloatArray(width)
    val distOut = FloatArray(n)
    for (y in 0 until height) {
      val row = y * width
      for (x in 0 until width) rowIn[x] = colPassed[row + x]
      edt1d(rowIn, rowOut, width, v, z)
      for (x in 0 until width) distOut[row + x] = sqrt(max(0f, rowOut[x]))
    }
    return distOut
  }

  private fun edt1d(f: FloatArray, d: FloatArray, len: Int, v: IntArray, z: FloatArray) {
    var k = 0
    v[0] = 0
    z[0] = -INF_DIST
    z[1] = INF_DIST
    for (q in 1 until len) {
      val fq = f[q]
      if (fq >= INF_DIST * 0.5f) continue
      var s: Float
      while (true) {
        val vk = v[k]
        s = ((fq + q * q) - (f[vk] + vk * vk)) / (2f * (q - vk))
        if (s <= z[k]) {
          k--
          if (k < 0) {
            k = 0
            v[0] = q
            z[0] = -INF_DIST
            z[1] = INF_DIST
            break
          }
        } else {
          k++
          v[k] = q
          z[k] = s
          z[k + 1] = INF_DIST
          break
        }
      }
    }
    k = 0
    for (q in 0 until len) {
      while (z[k + 1] < q) k++
      val vk = v[k]
      val dq = (q - vk).toFloat()
      d[q] = dq * dq + f[vk]
    }
  }

  /**
   * Renders an organic die-cut sticker border + optional antique gold trim + soft drop shadow
   * around the alpha cutout, optionally cropping tightly to non-transparent bounds.
   */
  fun applyDieCutStickerBorder(
    pixels: IntArray,
    alpha: IntArray,
    width: Int,
    height: Int,
    border: StickerBorderOptions,
    trimToBounds: Boolean = true,
  ): Triple<IntArray, Int, Int> {
    val borderRadius = if (border.enabled) border.thicknessPx.coerceIn(0, 40) else 0
    val shadowPad = if (border.shadowEnabled) 10 else 0
    val pad = borderRadius + shadowPad + 4

    val cw = width + pad * 2
    val ch = height + pad * 2
    val cn = cw * ch

    val fgSeeds = BooleanArray(cn)
    val srcPixels = IntArray(cn)
    val srcAlpha = IntArray(cn)

    for (y in 0 until height) {
      val sRow = y * width
      val dRow = (y + pad) * cw + pad
      for (x in 0 until width) {
        val sIdx = sRow + x
        val aVal = alpha[sIdx].coerceIn(0, 255)
        srcPixels[dRow + x] = (pixels[sIdx] and 0x00FFFFFF) or (aVal shl 24)
        srcAlpha[dRow + x] = aVal
        if (aVal >= 96) fgSeeds[dRow + x] = true
      }
    }

    val borderArgb = parseColorHex(border.colorHex, 0xFFFFFDF8.toInt())
    val borderR = (borderArgb ushr 16) and 0xFF
    val borderG = (borderArgb ushr 8) and 0xFF
    val borderB = borderArgb and 0xFF

    val goldArgb = 0xFFC79A3E.toInt()
    val goldR = (goldArgb ushr 16) and 0xFF
    val goldG = (goldArgb ushr 8) and 0xFF
    val goldB = goldArgb and 0xFF

    val distField = computeEuclideanDistanceField(fgSeeds, cw, ch)
    val outPixels = IntArray(cn)

    val shadowDx = 4
    val shadowDy = 5

    for (y in 0 until ch) {
      val row = y * cw
      for (x in 0 until cw) {
        val idx = row + x
        val sa = srcAlpha[idx]
        val d = distField[idx]

        // Soft drop shadow beneath border silhouette
        var underShadowAlpha = 0
        if (border.shadowEnabled) {
          val sx = x - shadowDx
          val sy = y - shadowDy
          if (sx in 0 until cw && sy in 0 until ch) {
            val sDist = distField[sy * cw + sx] - borderRadius.toFloat()
            if (sDist <= 8f) {
              val t = ((8f - sDist) / 8f).coerceIn(0f, 1f)
              underShadowAlpha = (t * t * 72f).roundToInt().coerceIn(0, 80)
            }
          }
        }

        // Die-cut border layer
        var borderLayerAlpha = 0
        var bR = borderR
        var bG = borderG
        var bB = borderB

        if (borderRadius > 0) {
          val edgeDist = d - borderRadius.toFloat()
          if (edgeDist <= 1.2f) {
            borderLayerAlpha =
              if (edgeDist <= -0.2f) 255
              else ((1.2f - edgeDist) / 1.4f * 255f).roundToInt().coerceIn(0, 255)

            // Optional inner antique gold hairline trim along border outer edge
            if (border.doubleGoldTrim && abs(edgeDist + 2.2f) <= 1.2f) {
              bR = goldR
              bG = goldG
              bB = goldB
            }
          }
        }

        // Composite: Shadow -> Border -> Subject Foreground
        var compA = underShadowAlpha
        var compR = 24
        var compG = 18
        var compB = 14

        if (borderLayerAlpha > 0) {
          val fa = borderLayerAlpha / 255f
          val ba = (compA / 255f) * (1f - fa)
          val outA = fa + ba
          if (outA > 1e-4f) {
            compR = ((bR * fa + compR * ba) / outA).roundToInt().coerceIn(0, 255)
            compG = ((bG * fa + compG * ba) / outA).roundToInt().coerceIn(0, 255)
            compB = ((bB * fa + compB * ba) / outA).roundToInt().coerceIn(0, 255)
            compA = (outA * 255f).roundToInt().coerceIn(0, 255)
          }
        }

        if (sa > 0) {
          val sp = srcPixels[idx]
          val sr = (sp ushr 16) and 0xFF
          val sg = (sp ushr 8) and 0xFF
          val sb = sp and 0xFF
          val fa = sa / 255f
          val ba = (compA / 255f) * (1f - fa)
          val outA = fa + ba
          if (outA > 1e-4f) {
            compR = ((sr * fa + compR * ba) / outA).roundToInt().coerceIn(0, 255)
            compG = ((sg * fa + compG * ba) / outA).roundToInt().coerceIn(0, 255)
            compB = ((sb * fa + compB * ba) / outA).roundToInt().coerceIn(0, 255)
            compA = (outA * 255f).roundToInt().coerceIn(0, 255)
          }
        }

        outPixels[idx] = (compA shl 24) or (compR shl 16) or (compG shl 8) or compB
      }
    }

    if (!trimToBounds) return Triple(outPixels, cw, ch)

    var minX = cw
    var minY = ch
    var maxX = -1
    var maxY = -1
    for (y in 0 until ch) {
      val row = y * cw
      for (x in 0 until cw) {
        if (((outPixels[row + x] ushr 24) and 0xFF) > 2) {
          if (x < minX) minX = x
          if (x > maxX) maxX = x
          if (y < minY) minY = y
          if (y > maxY) maxY = y
        }
      }
    }

    if (maxX < minX || maxY < minY) {
      return Triple(outPixels, cw, ch)
    }

    val trimPad = 4
    val tx0 = max(0, minX - trimPad)
    val ty0 = max(0, minY - trimPad)
    val tx1 = min(cw - 1, maxX + trimPad)
    val ty1 = min(ch - 1, maxY + trimPad)
    val tw = tx1 - tx0 + 1
    val th = ty1 - ty0 + 1
    val trimmed = IntArray(tw * th)
    for (y in 0 until th) {
      System.arraycopy(outPixels, (ty0 + y) * cw + tx0, trimmed, y * tw, tw)
    }
    return Triple(trimmed, tw, th)
  }

  internal fun parseColorHex(hex: String, fallback: Int): Int =
    runCatching {
      val clean = hex.trim().removePrefix("#")
      when (clean.length) {
        6 -> (0xFF000000.toInt()) or clean.toInt(16)
        8 -> clean.toLong(16).toInt()
        else -> fallback
      }
    }.getOrDefault(fallback)
}
