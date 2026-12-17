package com.example.features.studio

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.DashPathEffect
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Path
import android.graphics.PorterDuff
import android.graphics.PorterDuffXfermode
import android.graphics.Rect
import android.graphics.RectF
import android.graphics.Shader
import android.graphics.Typeface
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.math.sin

/**
 * Renders 11 bespoke framed & shaped photo sticker templates (plus clean die-cut fallback)
 * around either an automatically isolated foreground object cutout or the full cropped photo.
 */
object StickerTemplateRenderer {

  fun renderFramedSticker(
    sourcePixels: IntArray,
    alpha: IntArray,
    objectBounds: StickerCropRect,
    width: Int,
    height: Int,
    mode: StickerCutoutMode,
    template: StickerTemplateId,
    border: StickerBorderOptions,
  ): Bitmap {
    // 1. Prepare tight foreground/subject bitmap according to cutout mode
    val subjectBitmap = extractSubjectBitmap(sourcePixels, alpha, objectBounds, width, height, mode)
    val sw = max(1, subjectBitmap.width)
    val sh = max(1, subjectBitmap.height)

    // Base frame dimensions tuned around subject aspect ratio
    val longest = max(sw, sh).coerceAtLeast(220)
    val aspect = (sw.toFloat() / sh.toFloat()).coerceIn(0.62f, 1.55f)

    val outW: Int
    val outH: Int
    when (template) {
      StickerTemplateId.CIRCLE_SEAL,
      StickerTemplateId.HEART_KEEPSAKE,
      StickerTemplateId.SOFT_CLOUD_BADGE -> {
        outW = longest + 72
        outH = longest + 72
      }
      StickerTemplateId.POLAROID_TAPE -> {
        val innerW = max(220, (longest * min(1f, aspect)).roundToInt())
        val innerH = max(220, (innerW / aspect.coerceIn(0.75f, 1.30f)).roundToInt())
        outW = innerW + 56
        outH = innerH + 116 // extra top tape + bottom instant-photo chin
      }
      StickerTemplateId.TICKET_STUB -> {
        outW = max(280, (longest * 1.15f).roundToInt())
        outH = max(220, (outW * 0.78f).roundToInt())
      }
      StickerTemplateId.BOTANICAL_OVAL,
      StickerTemplateId.ARCH_WINDOW -> {
        outW = max(220, (longest * 0.88f).roundToInt())
        outH = max(270, (outW * 1.24f).roundToInt())
      }
      else -> {
        val innerW = if (aspect >= 1f) longest else (longest * aspect).roundToInt().coerceAtLeast(210)
        val innerH = if (aspect >= 1f) (longest / aspect).roundToInt().coerceAtLeast(210) else longest
        outW = innerW + 72
        outH = innerH + 72
      }
    }

    val outBitmap = Bitmap.createBitmap(outW, outH, Bitmap.Config.ARGB_8888)
    val canvas = Canvas(outBitmap)

    val borderArgb = StickerCutoutEngine.parseColorHex(border.colorHex, 0xFFFFFDF8.toInt())
    val goldArgb = 0xFFC79A3E.toInt()
    val darkInk = 0xFF2B221D.toInt()
    val hasCutoutBackdrop = mode != StickerCutoutMode.ORIGINAL_RECT

    fun drawSoftShadowPath(path: Path) {
      if (!border.shadowEnabled) return
      canvas.save()
      canvas.translate(5f, 6f)
      val sp = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.argb(62, 22, 16, 12)
        style = Paint.Style.FILL
      }
      canvas.drawPath(path, sp)
      canvas.restore()
    }

    fun drawSubjectFitted(targetRect: RectF, studioBackdropDark: Boolean = false) {
      // If background was removed by smart cutout, give a harmonious paper/studio fill inside the frame
      if (hasCutoutBackdrop) {
        val bgPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
          shader =
            if (studioBackdropDark) {
              LinearGradient(
                targetRect.left,
                targetRect.top,
                targetRect.right,
                targetRect.bottom,
                0xFF2C2623.toInt(),
                0xFF171311.toInt(),
                Shader.TileMode.CLAMP,
              )
            } else {
              LinearGradient(
                targetRect.left,
                targetRect.top,
                targetRect.right,
                targetRect.bottom,
                0xFFF5EDE0.toInt(),
                0xFFE7D9C3.toInt(),
                Shader.TileMode.CLAMP,
              )
            }
        }
        canvas.drawRect(targetRect, bgPaint)
      }

      // Compute aspect-fill for full-rect photos or aspect-fit (with clean padding) for cutouts
      val sAspect = sw.toFloat() / sh.toFloat()
      val rAspect = targetRect.width() / max(1f, targetRect.height())
      val dst = RectF()
      if (hasCutoutBackdrop) {
        val pad = min(targetRect.width(), targetRect.height()) * 0.06f
        val availW = targetRect.width() - pad * 2f
        val availH = targetRect.height() - pad * 2f
        val fitScale = min(availW / sw, availH / sh)
        val dw = sw * fitScale
        val dh = sh * fitScale
        val cx = targetRect.centerX()
        val cy = targetRect.centerY()
        dst.set(cx - dw / 2f, cy - dh / 2f, cx + dw / 2f, cy + dh / 2f)
      } else {
        // Center-crop fill so photo fills the template window cleanly with zero blank gaps
        val fillScale =
          if (sAspect > rAspect) targetRect.height() / sh
          else targetRect.width() / sw
        val dw = sw * fillScale
        val dh = sh * fillScale
        val cx = targetRect.centerX()
        val cy = targetRect.centerY()
        dst.set(cx - dw / 2f, cy - dh / 2f, cx + dw / 2f, cy + dh / 2f)
      }

      val imgPaint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
      canvas.drawBitmap(subjectBitmap, Rect(0, 0, sw, sh), dst, imgPaint)
    }

    fun drawMaskedSubjectInPath(
      clipPath: Path,
      boundsRect: RectF,
      studioBackdropDark: Boolean = false,
    ) {
      val layerId = canvas.saveLayer(0f, 0f, outW.toFloat(), outH.toFloat(), null)
      val fillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.WHITE
        style = Paint.Style.FILL
      }
      canvas.drawPath(clipPath, fillPaint)
      val srcInLayer = canvas.saveLayer(0f, 0f, outW.toFloat(), outH.toFloat(), Paint().apply {
        xfermode = PorterDuffXfermode(PorterDuff.Mode.SRC_IN)
      })
      drawSubjectFitted(boundsRect, studioBackdropDark)
      canvas.restoreToCount(srcInLayer)
      canvas.restoreToCount(layerId)
    }

    val m = 14f
    val cardRect = RectF(m, m, outW - m, outH - m)

    when (template) {
      StickerTemplateId.CAMERA_VIEWFINDER -> {
        val bodyPath = Path().apply { addRoundRect(cardRect, 18f, 18f, Path.Direction.CW) }
        drawSoftShadowPath(bodyPath)

        // Matte black anodized camera body frame
        val bodyPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
          color = 0xFF1D1917.toInt()
          style = Paint.Style.FILL
        }
        canvas.drawPath(bodyPath, bodyPaint)
        if (border.enabled) {
          canvas.drawPath(
            bodyPath,
            Paint(Paint.ANTI_ALIAS_FLAG).apply {
              color = borderArgb
              style = Paint.Style.STROKE
              strokeWidth = (border.thicknessPx * 0.45f).coerceIn(3f, 10f)
            },
          )
        }

        val winRect = RectF(cardRect.left + 16f, cardRect.top + 32f, cardRect.right - 16f, cardRect.bottom - 30f)
        val winPath = Path().apply { addRoundRect(winRect, 8f, 8f, Path.Direction.CW) }
        drawMaskedSubjectInPath(winPath, winRect, studioBackdropDark = true)

        // Crisp Viewfinder L-Corner Brackets inside window
        val bracketLen = min(winRect.width(), winRect.height()) * 0.14f
        val bp = Paint(Paint.ANTI_ALIAS_FLAG).apply {
          color = 0xEEFAF6EE.toInt()
          style = Paint.Style.STROKE
          strokeWidth = 2.6f
          strokeCap = Paint.Cap.SQUARE
        }
        val ins = 10f
        // Top-left
        canvas.drawLine(winRect.left + ins, winRect.top + ins, winRect.left + ins + bracketLen, winRect.top + ins, bp)
        canvas.drawLine(winRect.left + ins, winRect.top + ins, winRect.left + ins, winRect.top + ins + bracketLen, bp)
        // Top-right
        canvas.drawLine(winRect.right - ins, winRect.top + ins, winRect.right - ins - bracketLen, winRect.top + ins, bp)
        canvas.drawLine(winRect.right - ins, winRect.top + ins, winRect.right - ins, winRect.top + ins + bracketLen, bp)
        // Bottom-left
        canvas.drawLine(winRect.left + ins, winRect.bottom - ins, winRect.left + ins + bracketLen, winRect.bottom - ins, bp)
        canvas.drawLine(winRect.left + ins, winRect.bottom - ins, winRect.left + ins, winRect.bottom - ins - bracketLen, bp)
        // Bottom-right
        canvas.drawLine(winRect.right - ins, winRect.bottom - ins, winRect.right - ins - bracketLen, winRect.bottom - ins, bp)
        canvas.drawLine(winRect.right - ins, winRect.bottom - ins, winRect.right - ins, winRect.bottom - ins - bracketLen, bp)

        // Center focus reticle crosshairs
        val cx = winRect.centerX()
        val cy = winRect.centerY()
        val retP = Paint(Paint.ANTI_ALIAS_FLAG).apply {
          color = 0x88E7C26E.toInt()
          strokeWidth = 1.6f
        }
        canvas.drawLine(cx - 10f, cy, cx - 3f, cy, retP)
        canvas.drawLine(cx + 3f, cy, cx + 10f, cy, retP)
        canvas.drawLine(cx, cy - 10f, cx, cy - 3f, retP)
        canvas.drawLine(cx, cy + 3f, cx, cy + 10f, retP)

        // Top-left REC dot & label
        val recDot = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = 0xFFE53935.toInt() }
        canvas.drawCircle(cardRect.left + 26f, cardRect.top + 17f, 4.5f, recDot)
        val hudText = Paint(Paint.ANTI_ALIAS_FLAG).apply {
          color = 0xFFF5EFE2.toInt()
          textSize = 11.5f
          typeface = Typeface.MONOSPACE
          isFakeBoldText = true
        }
        canvas.drawText("REC", cardRect.left + 35f, cardRect.top + 21f, hudText)
        hudText.textAlign = Paint.Align.RIGHT
        hudText.color = 0xFFE0B85E.toInt()
        canvas.drawText("f/1.8 · 1/125", cardRect.right - 20f, cardRect.top + 21f, hudText)

        // Bottom HUD telemetry bar
        hudText.textAlign = Paint.Align.LEFT
        hudText.color = 0xCCFAF6EE.toInt()
        canvas.drawText("RAW · ISO 200", cardRect.left + 20f, cardRect.bottom - 10f, hudText)
        hudText.textAlign = Paint.Align.RIGHT
        canvas.drawText("[ AF ]", cardRect.right - 20f, cardRect.bottom - 10f, hudText)
      }

      StickerTemplateId.POLAROID_TAPE -> {
        val polaroidRect = RectF(m, m + 16f, outW - m, outH - m)
        val cardPath = Path().apply { addRoundRect(polaroidRect, 8f, 8f, Path.Direction.CW) }
        drawSoftShadowPath(cardPath)

        canvas.drawPath(cardPath, Paint(Paint.ANTI_ALIAS_FLAG).apply { color = borderArgb })
        canvas.drawPath(
          cardPath,
          Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = 0x336C543A
            style = Paint.Style.STROKE
            strokeWidth = 1.8f
          },
        )

        val photoRect = RectF(
          polaroidRect.left + 16f,
          polaroidRect.top + 16f,
          polaroidRect.right - 16f,
          polaroidRect.bottom - 56f,
        )
        val photoPath = Path().apply { addRoundRect(photoRect, 3f, 3f, Path.Direction.CW) }
        drawMaskedSubjectInPath(photoPath, photoRect)
        canvas.drawPath(
          photoPath,
          Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = 0x332A211C
            style = Paint.Style.STROKE
            strokeWidth = 1.5f
          },
        )

        // Gold hairline if enabled
        if (border.doubleGoldTrim) {
          canvas.drawRoundRect(
            RectF(polaroidRect.left + 5f, polaroidRect.top + 5f, polaroidRect.right - 5f, polaroidRect.bottom - 5f),
            6f,
            6f,
            Paint(Paint.ANTI_ALIAS_FLAG).apply {
              color = goldArgb
              style = Paint.Style.STROKE
              strokeWidth = 1.5f
            },
          )
        }

        // Translucent golden-amber Washi tape across top center
        val tapeW = polaroidRect.width() * 0.38f
        val tapeH = 24f
        val tapeLeft = polaroidRect.centerX() - tapeW / 2f
        val tapeTop = m + 3f
        canvas.save()
        canvas.rotate(-3.2f, polaroidRect.centerX(), tapeTop + tapeH / 2f)
        val tapeRect = RectF(tapeLeft, tapeTop, tapeLeft + tapeW, tapeTop + tapeH)
        canvas.drawRoundRect(
          tapeRect,
          3f,
          3f,
          Paint(Paint.ANTI_ALIAS_FLAG).apply { color = 0xD8D8AE63.toInt() },
        )
        canvas.drawLine(
          tapeRect.left + 6f,
          tapeRect.centerY() - 3f,
          tapeRect.right - 6f,
          tapeRect.centerY() - 3f,
          Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = 0x44FFFFFF
            strokeWidth = 1.4f
          },
        )
        canvas.restore()

        // Delicate gold divider rule on bottom chin
        canvas.drawLine(
          photoRect.left + 20f,
          polaroidRect.bottom - 24f,
          photoRect.right - 20f,
          polaroidRect.bottom - 24f,
          Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = 0x66B08A4F
            strokeWidth = 1.4f
          },
        )
      }

      StickerTemplateId.VINTAGE_STAMP -> {
        val stampPath = buildStampPerforatedPath(cardRect, holeRadius = 7.5f, step = 20f)
        drawSoftShadowPath(stampPath)

        canvas.drawPath(stampPath, Paint(Paint.ANTI_ALIAS_FLAG).apply { color = borderArgb })
        canvas.drawPath(
          stampPath,
          Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = 0x44593B2B
            style = Paint.Style.STROKE
            strokeWidth = 1.4f
          },
        )

        val winRect = RectF(cardRect.left + 20f, cardRect.top + 20f, cardRect.right - 20f, cardRect.bottom - 20f)
        val winPath = Path().apply { addRect(winRect, Path.Direction.CW) }
        drawMaskedSubjectInPath(winPath, winRect)

        // Antique gold inner stamp border
        canvas.drawRect(
          winRect,
          Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = goldArgb
            style = Paint.Style.STROKE
            strokeWidth = 2.2f
          },
        )
        canvas.drawRect(
          RectF(winRect.left - 4f, winRect.top - 4f, winRect.right + 4f, winRect.bottom + 4f),
          Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = 0x88593B2B.toInt()
            style = Paint.Style.STROKE
            strokeWidth = 1f
          },
        )

        // Vintage circular postmark arc overlay in top-right corner
        val pmPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
          color = 0x66302C29
          style = Paint.Style.STROKE
          strokeWidth = 1.4f
        }
        val pmCx = cardRect.right - 34f
        val pmCy = cardRect.top + 34f
        canvas.drawCircle(pmCx, pmCy, 19f, pmPaint)
        canvas.drawCircle(pmCx, pmCy, 14f, pmPaint)
      }

      StickerTemplateId.FILM_STRIP_FRAME -> {
        val filmPath = Path().apply { addRoundRect(cardRect, 10f, 10f, Path.Direction.CW) }
        drawSoftShadowPath(filmPath)

        canvas.drawPath(filmPath, Paint(Paint.ANTI_ALIAS_FLAG).apply { color = 0xFF171412.toInt() })
        val winRect = RectF(cardRect.left + 28f, cardRect.top + 18f, cardRect.right - 28f, cardRect.bottom - 18f)
        val winPath = Path().apply { addRoundRect(winRect, 5f, 5f, Path.Direction.CW) }
        drawMaskedSubjectInPath(winPath, winRect, studioBackdropDark = true)

        // Sprocket holes along left and right edges
        val holePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = 0xFFF2EAD9.toInt() }
        var sy = cardRect.top + 16f
        while (sy + 12f <= cardRect.bottom - 12f) {
          canvas.drawRoundRect(
            RectF(cardRect.left + 7f, sy, cardRect.left + 19f, sy + 12f),
            3f,
            3f,
            holePaint,
          )
          canvas.drawRoundRect(
            RectF(cardRect.right - 19f, sy, cardRect.right - 7f, sy + 12f),
            3f,
            3f,
            holePaint,
          )
          sy += 24f
        }

        // Amber film edge frame markings
        val filmText = Paint(Paint.ANTI_ALIAS_FLAG).apply {
          color = 0xFFE3A84B.toInt()
          textSize = 10f
          typeface = Typeface.MONOSPACE
          isFakeBoldText = true
        }
        canvas.drawText("35MM  ▸ 24A", winRect.left + 4f, cardRect.top + 13f, filmText)
        filmText.textAlign = Paint.Align.RIGHT
        canvas.drawText("SANKALAN 400", winRect.right - 4f, cardRect.bottom - 5f, filmText)
      }

      StickerTemplateId.TORN_SCRAPBOOK -> {
        val backRect = RectF(cardRect.left + 4f, cardRect.top + 4f, cardRect.right - 2f, cardRect.bottom - 2f)
        val backPath = buildTornPaperPath(backRect, teeth = 14)
        drawSoftShadowPath(backPath)
        canvas.drawPath(backPath, Paint(Paint.ANTI_ALIAS_FLAG).apply { color = 0xFFD9C3A3.toInt() })

        val frontPath = buildTornPaperPath(cardRect, teeth = 16)
        canvas.drawPath(frontPath, Paint(Paint.ANTI_ALIAS_FLAG).apply { color = borderArgb })

        val winRect = RectF(cardRect.left + 18f, cardRect.top + 18f, cardRect.right - 18f, cardRect.bottom - 18f)
        val innerTorn = buildTornPaperPath(winRect, teeth = 12)
        drawMaskedSubjectInPath(innerTorn, winRect)
      }

      StickerTemplateId.ARCH_WINDOW -> {
        val archPath = buildArchPath(cardRect)
        drawSoftShadowPath(archPath)
        canvas.drawPath(archPath, Paint(Paint.ANTI_ALIAS_FLAG).apply { color = borderArgb })

        val winRect = RectF(cardRect.left + 18f, cardRect.top + 18f, cardRect.right - 18f, cardRect.bottom - 18f)
        val winArch = buildArchPath(winRect)
        drawMaskedSubjectInPath(winArch, winRect)

        // Gold arch architectural border
        canvas.drawPath(
          winArch,
          Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = goldArgb
            style = Paint.Style.STROKE
            strokeWidth = 2.4f
          },
        )
        val outerTrimRect = RectF(cardRect.left + 7f, cardRect.top + 7f, cardRect.right - 7f, cardRect.bottom - 7f)
        canvas.drawPath(
          buildArchPath(outerTrimRect),
          Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = if (border.doubleGoldTrim) goldArgb else 0x55B08A4F
            style = Paint.Style.STROKE
            strokeWidth = 1.5f
          },
        )
      }

      StickerTemplateId.CIRCLE_SEAL -> {
        val rad = min(cardRect.width(), cardRect.height()) * 0.5f
        val cx = cardRect.centerX()
        val cy = cardRect.centerY()
        val outerCircle = Path().apply { addCircle(cx, cy, rad, Path.Direction.CW) }
        drawSoftShadowPath(outerCircle)

        canvas.drawCircle(cx, cy, rad, Paint(Paint.ANTI_ALIAS_FLAG).apply { color = borderArgb })
        val innerRad = rad - 16f
        val winRect = RectF(cx - innerRad, cy - innerRad, cx + innerRad, cy + innerRad)
        val innerCircle = Path().apply { addCircle(cx, cy, innerRad, Path.Direction.CW) }
        drawMaskedSubjectInPath(innerCircle, winRect)

        // Twin gold medallion rings + subtle beaded rim dots
        val ringPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
          color = goldArgb
          style = Paint.Style.STROKE
          strokeWidth = 2.4f
        }
        canvas.drawCircle(cx, cy, innerRad + 2f, ringPaint)
        ringPaint.strokeWidth = 1.4f
        canvas.drawCircle(cx, cy, rad - 5f, ringPaint)

        val dotPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = goldArgb }
        for (a in 0 until 24) {
          val ang = a * (2.0 * PI / 24.0)
          val dr = rad - 10f
          canvas.drawCircle(cx + (cos(ang) * dr).toFloat(), cy + (sin(ang) * dr).toFloat(), 1.6f, dotPaint)
        }
      }

      StickerTemplateId.BOTANICAL_OVAL -> {
        val ovalPath = Path().apply { addOval(cardRect, Path.Direction.CW) }
        drawSoftShadowPath(ovalPath)

        canvas.drawPath(ovalPath, Paint(Paint.ANTI_ALIAS_FLAG).apply { color = borderArgb })
        val winRect = RectF(cardRect.left + 16f, cardRect.top + 16f, cardRect.right - 16f, cardRect.bottom - 16f)
        val winOval = Path().apply { addOval(winRect, Path.Direction.CW) }
        drawMaskedSubjectInPath(winOval, winRect)

        val goldPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
          color = goldArgb
          style = Paint.Style.STROKE
          strokeWidth = 2.2f
        }
        canvas.drawOval(winRect, goldPaint)
        goldPaint.strokeWidth = 1.2f
        canvas.drawOval(
          RectF(cardRect.left + 7f, cardRect.top + 7f, cardRect.right - 7f, cardRect.bottom - 7f),
          goldPaint,
        )
        // Gold botanical diamonds at 4 cardinal points
        val dPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = goldArgb }
        val pts = listOf(
          cardRect.centerX() to (cardRect.top + 10f),
          cardRect.centerX() to (cardRect.bottom - 10f),
          (cardRect.left + 10f) to cardRect.centerY(),
          (cardRect.right - 10f) to cardRect.centerY(),
        )
        pts.forEach { (px, py) -> canvas.drawCircle(px, py, 3.2f, dPaint) }
      }

      StickerTemplateId.TICKET_STUB -> {
        val notchR = 14f
        val ticketPath = buildTicketStubPath(cardRect, notchR)
        drawSoftShadowPath(ticketPath)

        canvas.drawPath(ticketPath, Paint(Paint.ANTI_ALIAS_FLAG).apply { color = borderArgb })
        canvas.drawPath(
          ticketPath,
          Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = goldArgb
            style = Paint.Style.STROKE
            strokeWidth = 2.2f
          },
        )

        val stubLineX = cardRect.right - cardRect.width() * 0.23f
        val photoRect = RectF(
          cardRect.left + 20f,
          cardRect.top + 16f,
          stubLineX - 10f,
          cardRect.bottom - 16f,
        )
        val photoPath = Path().apply { addRoundRect(photoRect, 6f, 6f, Path.Direction.CW) }
        drawMaskedSubjectInPath(photoPath, photoRect)

        // Vertical perforated tear line
        canvas.drawLine(
          stubLineX,
          cardRect.top + 10f,
          stubLineX,
          cardRect.bottom - 10f,
          Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = 0xAA8C6B3E.toInt()
            strokeWidth = 1.8f
            pathEffect = DashPathEffect(floatArrayOf(6f, 6f), 0f)
          },
        )

        // Side stub text vertically
        canvas.save()
        canvas.rotate(-90f, (stubLineX + cardRect.right) * 0.5f, cardRect.centerY())
        val stubText = Paint(Paint.ANTI_ALIAS_FLAG).apply {
          color = darkInk
          textSize = 11.5f
          typeface = Typeface.SERIF
          textAlign = Paint.Align.CENTER
          isFakeBoldText = true
        }
        canvas.drawText("ADMIT ONE · স্মৃতি", (stubLineX + cardRect.right) * 0.5f, cardRect.centerY() + 4f, stubText)
        canvas.restore()
      }

      StickerTemplateId.SOFT_CLOUD_BADGE -> {
        val cloudOuter = buildCloudPath(cardRect)
        drawSoftShadowPath(cloudOuter)
        canvas.drawPath(cloudOuter, Paint(Paint.ANTI_ALIAS_FLAG).apply { color = borderArgb })

        val innerRect = RectF(cardRect.left + 14f, cardRect.top + 14f, cardRect.right - 14f, cardRect.bottom - 14f)
        val cloudInner = buildCloudPath(innerRect)
        drawMaskedSubjectInPath(cloudInner, innerRect)

        if (border.doubleGoldTrim) {
          canvas.drawPath(
            cloudOuter,
            Paint(Paint.ANTI_ALIAS_FLAG).apply {
              color = goldArgb
              style = Paint.Style.STROKE
              strokeWidth = 2f
            },
          )
        }
      }

      StickerTemplateId.HEART_KEEPSAKE -> {
        val heartOuter = buildHeartPath(cardRect)
        drawSoftShadowPath(heartOuter)
        canvas.drawPath(heartOuter, Paint(Paint.ANTI_ALIAS_FLAG).apply { color = borderArgb })

        val innerRect = RectF(cardRect.left + 15f, cardRect.top + 15f, cardRect.right - 15f, cardRect.bottom - 15f)
        val heartInner = buildHeartPath(innerRect)
        drawMaskedSubjectInPath(heartInner, innerRect)

        canvas.drawPath(
          heartInner,
          Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = if (border.doubleGoldTrim) goldArgb else 0x55B08A4F
            style = Paint.Style.STROKE
            strokeWidth = 1.8f
          },
        )
      }

      StickerTemplateId.DIE_CUT_CLEAN -> Unit
    }

    if (subjectBitmap.let { !it.isRecycled }) {
      subjectBitmap.recycle()
    }
    return outBitmap
  }

  private fun extractSubjectBitmap(
    sourcePixels: IntArray,
    alpha: IntArray,
    objectBounds: StickerCropRect,
    width: Int,
    height: Int,
    mode: StickerCutoutMode,
  ): Bitmap {
    if (mode == StickerCutoutMode.ORIGINAL_RECT) {
      return Bitmap.createBitmap(sourcePixels, width, height, Bitmap.Config.ARGB_8888)
    }

    val safe = objectBounds.normalized()
    val x0 = (safe.left * width).toInt().coerceIn(0, (width - 1).coerceAtLeast(0))
    val y0 = (safe.top * height).toInt().coerceIn(0, (height - 1).coerceAtLeast(0))
    val x1 = (safe.right * width).roundToInt().coerceIn(x0 + 1, width)
    val y1 = (safe.bottom * height).roundToInt().coerceIn(y0 + 1, height)

    val tw = (x1 - x0).coerceAtLeast(1)
    val th = (y1 - y0).coerceAtLeast(1)
    val cropped = IntArray(tw * th)
    for (y in 0 until th) {
      val sRow = (y0 + y) * width + x0
      val dRow = y * tw
      for (x in 0 until tw) {
        val px = sourcePixels[sRow + x]
        val a = alpha[sRow + x].coerceIn(0, 255)
        cropped[dRow + x] = (px and 0x00FFFFFF) or (a shl 24)
      }
    }
    return Bitmap.createBitmap(cropped, tw, th, Bitmap.Config.ARGB_8888)
  }

  private fun buildStampPerforatedPath(rect: RectF, holeRadius: Float, step: Float): Path {
    val base = Path().apply { addRect(rect, Path.Direction.CW) }
    val punches = Path()
    var x = rect.left + step * 0.5f
    while (x <= rect.right - step * 0.3f) {
      punches.addCircle(x, rect.top, holeRadius, Path.Direction.CW)
      punches.addCircle(x, rect.bottom, holeRadius, Path.Direction.CW)
      x += step
    }
    var y = rect.top + step * 0.5f
    while (y <= rect.bottom - step * 0.3f) {
      punches.addCircle(rect.left, y, holeRadius, Path.Direction.CW)
      punches.addCircle(rect.right, y, holeRadius, Path.Direction.CW)
      y += step
    }
    base.op(punches, Path.Op.DIFFERENCE)
    return base
  }

  private fun buildTornPaperPath(rect: RectF, teeth: Int): Path =
    Path().apply {
      val sx = rect.width() / teeth
      val sy = rect.height() / teeth
      moveTo(rect.left, rect.top + 3f)
      for (i in 0 until teeth) {
        val j = if (i % 2 == 0) 4.5f else -1.5f
        lineTo(rect.left + (i + 0.5f) * sx, rect.top + j)
        lineTo(rect.left + (i + 1f) * sx, rect.top + 2f)
      }
      for (i in 0 until teeth) {
        val j = if (i % 2 == 0) -4.5f else 1.5f
        lineTo(rect.right + j, rect.top + (i + 0.5f) * sy)
        lineTo(rect.right - 2f, rect.top + (i + 1f) * sy)
      }
      for (i in teeth - 1 downTo 0) {
        val j = if (i % 2 == 0) -4.5f else 1.5f
        lineTo(rect.left + (i + 0.5f) * sx, rect.bottom + j)
        lineTo(rect.left + i * sx, rect.bottom - 2f)
      }
      for (i in teeth - 1 downTo 0) {
        val j = if (i % 2 == 0) 4.5f else -1.5f
        lineTo(rect.left + j, rect.top + (i + 0.5f) * sy)
        lineTo(rect.left + 2f, rect.top + i * sy)
      }
      close()
    }

  private fun buildArchPath(rect: RectF): Path =
    Path().apply {
      val archH = rect.height() * 0.42f
      val springY = rect.top + archH
      moveTo(rect.left, rect.bottom)
      lineTo(rect.left, springY)
      cubicTo(
        rect.left,
        rect.top + archH * 0.28f,
        rect.centerX() - rect.width() * 0.22f,
        rect.top,
        rect.centerX(),
        rect.top,
      )
      cubicTo(
        rect.centerX() + rect.width() * 0.22f,
        rect.top,
        rect.right,
        rect.top + archH * 0.28f,
        rect.right,
        springY,
      )
      lineTo(rect.right, rect.bottom)
      close()
    }

  private fun buildTicketStubPath(rect: RectF, notchR: Float): Path {
    val base = Path().apply { addRoundRect(rect, 10f, 10f, Path.Direction.CW) }
    val punches = Path().apply {
      addCircle(rect.left, rect.centerY(), notchR, Path.Direction.CW)
      addCircle(rect.right, rect.centerY(), notchR, Path.Direction.CW)
      val stubX = rect.right - rect.width() * 0.23f
      addCircle(stubX, rect.top, 6.5f, Path.Direction.CW)
      addCircle(stubX, rect.bottom, 6.5f, Path.Direction.CW)
    }
    base.op(punches, Path.Op.DIFFERENCE)
    return base
  }

  private fun buildCloudPath(rect: RectF): Path {
    val cx = rect.centerX()
    val cy = rect.centerY()
    val rx = rect.width() * 0.34f
    val ry = rect.height() * 0.34f
    val lobes = 10
    val cloud = Path()
    for (i in 0 until lobes) {
      val ang = (2.0 * PI * i) / lobes
      val lx = cx + (cos(ang) * rx * 0.86f).toFloat()
      val ly = cy + (sin(ang) * ry * 0.86f).toFloat()
      val lr = min(rect.width(), rect.height()) * (if (i % 2 == 0) 0.23f else 0.19f)
      cloud.addCircle(lx, ly, lr, Path.Direction.CW)
    }
    cloud.addCircle(cx, cy, min(rect.width(), rect.height()) * 0.38f, Path.Direction.CW)
    return cloud
  }

  private fun buildHeartPath(rect: RectF): Path =
    Path().apply {
      val w = rect.width()
      val h = rect.height()
      val topY = rect.top + h * 0.26f
      val bottomY = rect.bottom - h * 0.04f
      moveTo(rect.centerX(), bottomY)
      cubicTo(
        rect.left + w * 0.04f,
        rect.top + h * 0.66f,
        rect.left,
        rect.top + h * 0.20f,
        rect.left + w * 0.28f,
        rect.top + h * 0.06f,
      )
      cubicTo(
        rect.left + w * 0.42f,
        rect.top,
        rect.centerX(),
        rect.top + h * 0.14f,
        rect.centerX(),
        topY,
      )
      cubicTo(
        rect.centerX(),
        rect.top + h * 0.14f,
        rect.right - w * 0.42f,
        rect.top,
        rect.right - w * 0.28f,
        rect.top + h * 0.06f,
      )
      cubicTo(
        rect.right,
        rect.top + h * 0.20f,
        rect.right - w * 0.04f,
        rect.top + h * 0.66f,
        rect.centerX(),
        bottomY,
      )
      close()
    }
}
