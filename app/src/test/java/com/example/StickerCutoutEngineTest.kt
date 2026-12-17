package com.example

import android.graphics.Bitmap
import com.example.core.i18n.StringsBnBd
import com.example.core.i18n.StringsEn
import com.example.features.studio.StickerBorderOptions
import com.example.features.studio.StickerBrushAction
import com.example.features.studio.StickerBrushStroke
import com.example.features.studio.StickerCropRect
import com.example.features.studio.StickerCutoutEngine
import com.example.features.studio.StickerCutoutMode
import com.example.features.studio.StickerTemplateId
import kotlin.math.abs
import kotlin.math.hypot
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class StickerCutoutEngineTest {

  private fun makeSyntheticObjectImage(w: Int = 80, h: Int = 80): IntArray {
    // Cream background (#EEE4D4) with a distinct Terracotta-Red circular flower/object in the center (radius 18)
    val bg = 0xFFEEE4D4.toInt()
    val obj = 0xFFC83E2B.toInt()
    val cx = w * 0.5f
    val cy = h * 0.5f
    val r = 18f
    return IntArray(w * h) { idx ->
      val x = idx % w
      val y = idx / w
      if (hypot((x - cx).toDouble(), (y - cy).toDouble()) <= r) obj else bg
    }
  }

  private fun makeOffCenterRingObjectImage(w: Int = 96, h: Int = 96): IntArray {
    // Off-center object centered at (64, 58) with an outer blue-teal shell and an enclosed cream center
    val bg = 0xFFEEE4D4.toInt()
    val shell = 0xFF1F5D7A.toInt()
    val innerCore = 0xFFEEE4D4.toInt()
    val cx = 64.0
    val cy = 58.0
    return IntArray(w * h) { idx ->
      val x = idx % w
      val y = idx / w
      val d = hypot(x - cx, y - cy)
      when {
        d <= 7.0 -> innerCore
        d <= 20.0 -> shell
        else -> bg
      }
    }
  }

  @Test
  fun `auto subject isolates central object from surrounding backdrop`() {
    val w = 80
    val h = 80
    val pixels = makeSyntheticObjectImage(w, h)
    val alpha =
      StickerCutoutEngine.computeSmartCutoutAlpha(
        pixels = pixels,
        width = w,
        height = h,
        mode = StickerCutoutMode.AUTO_SUBJECT,
      )

    // Center pixel of object must be opaque
    assertTrue(alpha[40 * w + 40] >= 200)
    // Corner pixel of background must be transparent
    assertTrue(alpha[4 * w + 4] <= 20)
  }

  @Test
  fun `analyzeAndDetectObject locates off center object bounds and preserves enclosed core`() {
    val w = 96
    val h = 96
    val pixels = makeOffCenterRingObjectImage(w, h)
    val detection =
      StickerCutoutEngine.analyzeAndDetectObject(
        pixels = pixels,
        width = w,
        height = h,
        mode = StickerCutoutMode.AUTO_SUBJECT,
      )

    // Outer shell of off-center object kept, background corner transparent
    assertTrue(detection.alpha[58 * w + 76] >= 180)
    assertTrue(detection.alpha[4 * w + 4] <= 20)
    // Geodesic hole preservation keeps enclosed interior pixel
    assertTrue(detection.alpha[58 * w + 64] >= 128)
    // Bounds should be biased toward the right-bottom quadrant where (64, 58) sits
    assertTrue(detection.objectBounds.left > 0.35f)
    assertTrue(detection.objectBounds.top > 0.25f)
    assertTrue(detection.objectBounds.right > 0.80f)
  }

  @Test
  fun `tapSeeds focus segmentation onto tapped secondary object`() {
    val w = 96
    val h = 96
    val bg = 0xFFF2EAD9.toInt()
    val objA = 0xFFC83E2B.toInt()
    val objB = 0xFF2B6F4B.toInt()
    val pixels =
      IntArray(w * h) { idx ->
        val x = idx % w
        val y = idx / w
        when {
          hypot(x - 24.0, y - 24.0) <= 10.0 -> objA
          hypot(x - 74.0, y - 72.0) <= 12.0 -> objB
          else -> bg
        }
      }

    val detection =
      StickerCutoutEngine.analyzeAndDetectObject(
        pixels = pixels,
        width = w,
        height = h,
        mode = StickerCutoutMode.AUTO_SUBJECT,
        tapSeeds = listOf(74f / w to 72f / h),
      )

    assertTrue(detection.alpha[72 * w + 74] >= 200)
    assertTrue(detection.alpha[6 * w + 88] <= 20)
  }

  @Test
  fun `selection overlay dims background and draws gold luminous contour`() {
    val w = 80
    val h = 80
    val pixels = makeSyntheticObjectImage(w, h)
    val bmp = Bitmap.createBitmap(pixels, w, h, Bitmap.Config.ARGB_8888)
    val detection =
      StickerCutoutEngine.analyzeAndDetectObject(
        pixels = pixels,
        width = w,
        height = h,
        mode = StickerCutoutMode.AUTO_SUBJECT,
      )
    val overlay = StickerCutoutEngine.renderSelectionOverlayBitmap(bmp, detection.alpha)

    assertEquals(w, overlay.width)
    assertEquals(h, overlay.height)
    // Background pixel dimmed compared to original cream (#EEE4D4, R=238)
    val bgPx = overlay.getPixel(4, 4)
    val bgRed = (bgPx ushr 16) and 0xFF
    assertTrue(bgRed < 150)

    // At least one gold contour pixel (246, 205, 106) present around object boundary
    val outPx = IntArray(w * h)
    overlay.getPixels(outPx, 0, w, 0, 0, w, h)
    val hasGoldOutline =
      outPx.any { px ->
        val r = (px ushr 16) and 0xFF
        val g = (px ushr 8) and 0xFF
        val b = px and 0xFF
        abs(r - 246) <= 2 && abs(g - 205) <= 2 && abs(b - 106) <= 2
      }
    assertTrue(hasGoldOutline)
  }

  @Test
  fun `all twelve photo sticker templates render valid non empty bitmaps`() {
    val w = 96
    val h = 96
    val pixels = makeSyntheticObjectImage(w, h)
    val source = Bitmap.createBitmap(pixels, w, h, Bitmap.Config.ARGB_8888)

    assertEquals(12, StickerTemplateId.entries.size)

    StickerTemplateId.entries.forEach { tpl ->
      val outAuto =
        StickerCutoutEngine.renderStickerBitmap(
          cropped = source,
          mode = StickerCutoutMode.AUTO_SUBJECT,
          template = tpl,
          border = StickerBorderOptions(enabled = true, thicknessPx = 10, doubleGoldTrim = true),
        )
      assertTrue("${tpl.id} width", outAuto.width >= 30)
      assertTrue("${tpl.id} height", outAuto.height >= 30)

      val px = IntArray(outAuto.width * outAuto.height)
      outAuto.getPixels(px, 0, outAuto.width, 0, 0, outAuto.width, outAuto.height)
      assertTrue("${tpl.id} must have opaque content", px.any { ((it ushr 24) and 0xFF) > 200 })

      val outOrig =
        StickerCutoutEngine.renderStickerBitmap(
          cropped = source,
          mode = StickerCutoutMode.ORIGINAL_RECT,
          template = tpl,
        )
      assertTrue("${tpl.id} ORIGINAL_RECT width", outOrig.width >= 30)
    }
  }

  @Test
  fun `rough oversized finger lasso snaps tightly to inner object and trims background collar`() {
    val w = 80
    val h = 80
    val pixels = makeSyntheticObjectImage(w, h)
    // User draws a rough oversized octagon/box from 0.12..0.88 (well outside radius-18 object!)
    val roughFingerLoop =
      listOf(
        0.12f to 0.15f,
        0.88f to 0.12f,
        0.90f to 0.85f,
        0.14f to 0.88f,
      )

    val alpha =
      StickerCutoutEngine.computeSmartCutoutAlpha(
        pixels = pixels,
        width = w,
        height = h,
        mode = StickerCutoutMode.LASSO_SMART_SNAP,
        lassoPolygon = roughFingerLoop,
      )

    // Center object preserved cleanly
    assertTrue(alpha[40 * w + 40] >= 200)
    // Outer margin INSIDE the rough finger loop (e.g. (14, 14) which is inside 0.12..0.88 but outside radius 18) should be trimmed away!
    assertEquals(0, alpha[14 * w + 14])
    // Corner outside lasso must definitely be transparent
    assertEquals(0, alpha[2 * w + 2])
  }

  @Test
  fun `keep and erase brushes override cutout decision`() {
    val w = 64
    val h = 64
    val pixels = makeSyntheticObjectImage(w, h)
    val strokes =
      listOf(
        StickerBrushStroke(
          action = StickerBrushAction.KEEP_OBJECT,
          points = listOf(0.10f to 0.10f),
          radiusNorm = 0.06f,
        ),
        StickerBrushStroke(
          action = StickerBrushAction.ERASE_BACKGROUND,
          points = listOf(0.50f to 0.50f),
          radiusNorm = 0.06f,
        ),
      )

    val alpha =
      StickerCutoutEngine.computeSmartCutoutAlpha(
        pixels = pixels,
        width = w,
        height = h,
        mode = StickerCutoutMode.AUTO_SUBJECT,
        brushStrokes = strokes,
      )

    // Top-left kept by Keep brush
    assertTrue(alpha[6 * w + 6] >= 180)
    // Exact center erased by Erase brush
    assertTrue(alpha[32 * w + 32] <= 64)
  }

  @Test
  fun `die cut sticker border is enabled by default and builds rounded halo around object`() {
    val w = 60
    val h = 60
    val pixels = makeSyntheticObjectImage(w, h)
    val alpha = IntArray(w * h) { idx ->
      val x = idx % w
      val y = idx / w
      if (hypot((x - 30).toDouble(), (y - 30).toDouble()) <= 10.0) 255 else 0
    }

    val defaultBorder = StickerBorderOptions()
    assertTrue(defaultBorder.enabled)

    val (outPixels, outW, outH) =
      StickerCutoutEngine.applyDieCutStickerBorder(
        pixels = pixels,
        alpha = alpha,
        width = w,
        height = h,
        border = defaultBorder.copy(thicknessPx = 8, shadowEnabled = false),
        trimToBounds = true,
      )

    // Object radius 10 + border 8 -> trimmed bounding box width roughly 36..46px
    assertTrue(outW in 32..50)
    assertTrue(outH in 32..50)

    // Border pixel ~4px outside radius-10 edge should be opaque white (#FFFDF8)
    val cx = outW / 2
    val cy = outH / 2
    val haloPixel = outPixels[cy * outW + (cx + 13)]
    val haloAlpha = (haloPixel ushr 24) and 0xFF
    val haloRed = (haloPixel ushr 16) and 0xFF
    assertEquals(255, haloAlpha)
    assertEquals(255, haloRed)
  }

  @Test
  fun `crop rect normalizes bounds safely`() {
    val safe = StickerCropRect(left = -0.2f, top = 0.85f, right = 0.86f, bottom = 0.5f).normalized()
    assertTrue(safe.left in 0f..1f)
    assertTrue(safe.right > safe.left)
    assertTrue(safe.bottom > safe.top)
  }

  @Test
  fun `bilingual sticker studio strings are complete`() {
    listOf(StringsEn, StringsBnBd).forEach { s ->
      assertTrue(s.stickerEditorTitle.isNotBlank())
      assertTrue(s.stickerTabCrop.isNotBlank())
      assertTrue(s.stickerTabCutout.isNotBlank())
      assertTrue(s.stickerTabBorder.isNotBlank())
      assertTrue(s.stickerLassoGuideHint.isNotBlank())
      assertTrue(s.stickerTapGuideHint.isNotBlank())
      assertTrue(s.stickerToolTapObject.isNotBlank())
      assertTrue(s.stickerAutoRedetectBtn.isNotBlank())
      assertTrue(s.stickerFitCropToObjectBtn.isNotBlank())
      assertTrue(s.stickerViewSelectionLabel.isNotBlank())
      assertTrue(s.stickerViewCutoutLabel.isNotBlank())
      assertTrue(s.stickerDetectedBoxLabel.isNotBlank())
      assertTrue(s.stickerTemplateSectionTitle.isNotBlank())
      assertTrue(s.stickerTplDieCut.isNotBlank())
      assertTrue(s.stickerTplCamera.isNotBlank())
      assertTrue(s.stickerTplPolaroid.isNotBlank())
      assertTrue(s.stickerTplStamp.isNotBlank())
      assertTrue(s.stickerTplFilmStrip.isNotBlank())
      assertTrue(s.stickerTplTornPaper.isNotBlank())
      assertTrue(s.stickerTplArchWindow.isNotBlank())
      assertTrue(s.stickerTplGoldSeal.isNotBlank())
      assertTrue(s.stickerTplBotanicalOval.isNotBlank())
      assertTrue(s.stickerTplTicketStub.isNotBlank())
      assertTrue(s.stickerTplSoftCloud.isNotBlank())
      assertTrue(s.stickerTplHeart.isNotBlank())
      assertTrue(s.stickerBorderToggleLabel.isNotBlank())
      assertTrue(s.stickerSaveBtn.isNotBlank())
      assertTrue(s.stickerEditExistingBtn.isNotBlank())
    }
  }
}
