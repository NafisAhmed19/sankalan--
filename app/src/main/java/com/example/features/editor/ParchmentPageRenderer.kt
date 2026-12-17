package com.example.features.editor

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.GenericShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.CalendarToday
import androidx.compose.material.icons.outlined.Mood
import androidx.compose.material.icons.outlined.Photo
import androidx.compose.material.icons.outlined.PushPin
import androidx.compose.material.icons.outlined.RotateRight
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import coil.compose.AsyncImage
import com.example.core.data.MediaStorageCleaner
import com.example.core.i18n.formatDigits
import com.example.core.model.CanvasElement
import com.example.core.model.NumeralStyle
import com.example.core.model.Page
import com.example.features.bookshelf.parseHexColor
import com.example.features.studio.StudioAssetGraphic
import com.example.features.studio.VoiceMemoryElementCard
import com.example.features.studio.findPaperPreset
import androidx.compose.ui.graphics.lerp as lerpColor
import com.example.ui.theme.NotoSerifBengaliFontFamily
import com.example.ui.theme.SankalanTokens
import com.example.ui.theme.resolveEditorFontFamily
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.roundToInt
import kotlin.math.sin

/**
 * Procedural Torn Paper / Deckle Edge Clip Shape for scrapbooking photos and notes.
 */
val TornPaperShape = GenericShape { size, _ ->
  val teeth = 16
  val stepX = size.width / teeth
  val stepY = size.height / (teeth + 4)
  moveTo(0f, 3f)
  for (i in 0 until teeth) {
    val jitter = if (i % 2 == 0) 4f else 0f
    lineTo((i + 0.5f) * stepX, jitter)
    lineTo((i + 1f) * stepX, 3f)
  }
  for (j in 0 until teeth + 4) {
    val jitter = if (j % 2 == 0) size.width - 4f else size.width
    lineTo(jitter, (j + 0.5f) * stepY)
    lineTo(size.width - 2f, (j + 1f) * stepY)
  }
  for (i in teeth downTo 1) {
    val jitter = if (i % 2 == 0) size.height - 4f else size.height
    lineTo((i - 0.5f) * stepX, jitter)
    lineTo((i - 1f) * stepX, size.height - 2f)
  }
  for (j in (teeth + 4) downTo 1) {
    val jitter = if (j % 2 == 0) 4f else 0f
    lineTo(jitter, (j - 0.5f) * stepY)
    lineTo(2f, (j - 1f) * stepY)
  }
  close()
}

/**
 * Unified Physical Parchment Page Renderer shared across:
 * - Layered Canvas Editor (Step 7)
 * - Reading Mode Single & Spread views (Step 6)
 */
@Composable
fun ParchmentPageSurface(
  page: Page,
  numeralStyle: NumeralStyle,
  modifier: Modifier = Modifier,
  selectedElementId: String? = null,
  inlineEditingElementId: String? = null,
  inlinePlaceholder: String = "",
  onInlineTextChange: ((elementId: String, newText: String) -> Unit)? = null,
  showRotationAngleBadge: Boolean = false,
  activeStrokePreview: StrokePayload? = null,
  verticalGuides: List<Float> = emptyList(),
  horizontalGuides: List<Float> = emptyList(),
  liveTransformProvider: () -> LiveElementTransform? = { null },
  playingVoiceElementId: String? = null,
  onVoiceElementClick: ((CanvasElement) -> Unit)? = null,
) {
  val preset = findPaperPreset(page.background.presetId)
  val paperBg = parseHexColor(page.background.tintHex, parseHexColor(preset.tintHex, SankalanTokens.Paper))
  val headerInk = if (preset.isDarkPaper) SankalanTokens.Cream else SankalanTokens.Ink
  val lineInk = if (preset.isDarkPaper) SankalanTokens.AntiqueGold.copy(alpha = 0.24f) else SankalanTokens.Ink.copy(alpha = 0.12f)
  val pageEdgeShape =
    when (page.background.edgeStyle) {
      "torn" -> TornPaperShape
      "deckle" -> RoundedCornerShape(topStart = 12.dp, topEnd = 6.dp, bottomEnd = 14.dp, bottomStart = 8.dp)
      else -> RoundedCornerShape(10.dp)
    }
  val sortedElements = remember(page.elements) { page.elements.filter { !it.hidden }.sortedBy { it.zIndex } }

  BoxWithConstraints(modifier = modifier, contentAlignment = Alignment.Center) {
    val fitByHeight =
      constraints.hasBoundedHeight &&
        constraints.maxHeight > 0 &&
        constraints.maxWidth > 0 &&
        (constraints.maxWidth.toFloat() / constraints.maxHeight.toFloat()) > 0.72f
    Surface(
      shape = pageEdgeShape,
      color = paperBg.copy(alpha = page.background.opacity.coerceIn(0.6f, 1f)),
      border = BorderStroke(1.2.dp, SankalanTokens.AntiqueGold.copy(alpha = 0.65f)),
      shadowElevation = 6.dp,
      modifier = Modifier.aspectRatio(0.72f, matchHeightConstraintsFirst = fitByHeight),
    ) {
      BoxWithConstraints(modifier = Modifier.fillMaxSize()) {
      val density = LocalDensity.current
      val canvasW = constraints.maxWidth.toFloat().coerceAtLeast(1f)
      val canvasH = constraints.maxHeight.toFloat().coerceAtLeast(1f)
      val scaleFactor = (canvasW / 360.dp.value / 2.2f).coerceIn(0.45f, 1.85f)

      // 1. Ambient stationery sheen, tactile paper pattern, and physical 3D spine curvature
      Canvas(modifier = Modifier.fillMaxSize()) {
        // Warm diagonal specular illumination so every paper sheet feels physical and luminous
        drawRect(
          brush =
            Brush.linearGradient(
              colors =
                if (preset.isDarkPaper) {
                  listOf(
                    SankalanTokens.AntiqueGold.copy(alpha = 0.06f),
                    Color.Transparent,
                    Color.Black.copy(alpha = 0.24f),
                  )
                } else {
                  listOf(
                    Color.White.copy(alpha = 0.30f),
                    Color.Transparent,
                    SankalanTokens.Leather.copy(alpha = 0.06f),
                  )
                },
              start = Offset.Zero,
              end = Offset(size.width, size.height),
            )
        )

        when (preset.pattern) {
          "ruled" -> {
            val marginColor =
              if (preset.isDarkPaper) SankalanTokens.AntiqueGold.copy(alpha = 0.28f)
              else SankalanTokens.Terracotta.copy(alpha = 0.26f)
            val marginX = size.width * 0.105f
            drawLine(
              color = marginColor,
              start = Offset(marginX, size.height * 0.04f),
              end = Offset(marginX, size.height * 0.96f),
              strokeWidth = 1.dp.toPx(),
            )
            // Classic double header rule
            val headY = size.height * 0.115f
            drawLine(
              color = marginColor.copy(alpha = marginColor.alpha * 1.15f),
              start = Offset(size.width * 0.055f, headY),
              end = Offset(size.width * 0.945f, headY),
              strokeWidth = 1.dp.toPx(),
            )
            drawLine(
              color = marginColor.copy(alpha = marginColor.alpha * 0.7f),
              start = Offset(size.width * 0.055f, headY + 3.dp.toPx()),
              end = Offset(size.width * 0.945f, headY + 3.dp.toPx()),
              strokeWidth = 0.6.dp.toPx(),
            )
            var y = size.height * 0.155f
            val step = size.height * 0.052f
            while (y < size.height * 0.94f) {
              drawLine(
                color = lineInk,
                start = Offset(size.width * 0.055f, y),
                end = Offset(size.width * 0.945f, y),
                strokeWidth = 0.85.dp.toPx(),
              )
              y += step
            }
          }
          "dot_grid" -> {
            val stepX = size.width * 0.058f
            val stepY = size.height * 0.043f
            val dotColor = lineInk.copy(alpha = (lineInk.alpha * 1.45f).coerceAtMost(0.46f))
            var y = size.height * 0.10f
            while (y < size.height * 0.94f) {
              var x = size.width * 0.08f
              while (x < size.width * 0.93f) {
                drawCircle(
                  color = dotColor,
                  radius = 1.05.dp.toPx(),
                  center = Offset(x, y),
                )
                x += stepX
              }
              y += stepY
            }
          }
          "graph" -> {
            val left = size.width * 0.06f
            val right = size.width * 0.94f
            val top = size.height * 0.06f
            val bottom = size.height * 0.94f
            val step = size.width * 0.055f
            val minorInk = lineInk.copy(alpha = lineInk.alpha * 0.72f)
            val majorInk = lineInk.copy(alpha = (lineInk.alpha * 1.55f).coerceAtMost(0.32f))
            var colIdx = 0
            var x = left
            while (x <= right + 1f) {
              drawLine(
                color = if (colIdx % 4 == 0) majorInk else minorInk,
                start = Offset(x, top),
                end = Offset(x, bottom),
                strokeWidth = (if (colIdx % 4 == 0) 1.dp else 0.55.dp).toPx(),
              )
              x += step
              colIdx++
            }
            var rowIdx = 0
            var y = top
            while (y <= bottom + 1f) {
              drawLine(
                color = if (rowIdx % 4 == 0) majorInk else minorInk,
                start = Offset(left, y),
                end = Offset(right, y),
                strokeWidth = (if (rowIdx % 4 == 0) 1.dp else 0.55.dp).toPx(),
              )
              y += step
              rowIdx++
            }
            drawRect(
              color = majorInk,
              topLeft = Offset(left, top),
              size = Size(right - left, bottom - top),
              style = Stroke(width = 1.dp.toPx()),
            )
          }
          "tea_stained" -> {
            // Layered vintage watercolor washes & organic tea rings
            drawCircle(
              color = SankalanTokens.Leather.copy(alpha = 0.08f),
              radius = size.width * 0.36f,
              center = Offset(size.width * 0.86f, size.height * 0.13f),
            )
            drawCircle(
              color = SankalanTokens.Leather.copy(alpha = 0.12f),
              radius = size.width * 0.36f,
              center = Offset(size.width * 0.86f, size.height * 0.13f),
              style = Stroke(width = 2.dp.toPx()),
            )
            drawCircle(
              color = SankalanTokens.Leather.copy(alpha = 0.065f),
              radius = size.width * 0.30f,
              center = Offset(size.width * 0.15f, size.height * 0.87f),
            )
            drawCircle(
              color = SankalanTokens.AntiqueGold.copy(alpha = 0.06f),
              radius = size.width * 0.22f,
              center = Offset(size.width * 0.78f, size.height * 0.76f),
            )
            listOf(
              Offset(0.18f, 0.24f) to 1.6f,
              Offset(0.74f, 0.34f) to 1.2f,
              Offset(0.32f, 0.72f) to 1.5f,
              Offset(0.84f, 0.62f) to 1.8f,
              Offset(0.56f, 0.16f) to 1.1f,
            ).forEach { (pt, rad) ->
              drawCircle(
                color = SankalanTokens.Leather.copy(alpha = 0.14f),
                radius = rad.dp.toPx(),
                center = Offset(size.width * pt.x, size.height * pt.y),
              )
            }
          }
          "kraft" -> {
            var y = size.height * 0.04f
            val step = size.height * 0.055f
            while (y < size.height) {
              drawLine(
                color = SankalanTokens.Walnut700.copy(alpha = 0.085f),
                start = Offset(0f, y),
                end = Offset(size.width, y + 3.dp.toPx()),
                strokeWidth = 0.9.dp.toPx(),
              )
              y += step
            }
            for (k in 0 until 24) {
              val fx = ((k * 37 + 13) % 92 + 4) / 100f * size.width
              val fy = ((k * 53 + 19) % 92 + 4) / 100f * size.height
              val dx = if (k % 2 == 0) 6.dp.toPx() else -5.dp.toPx()
              drawLine(
                color = SankalanTokens.Walnut900.copy(alpha = 0.11f),
                start = Offset(fx, fy),
                end = Offset(fx + dx, fy + 2.5.dp.toPx()),
                strokeWidth = 0.9.dp.toPx(),
                cap = StrokeCap.Round,
              )
            }
          }
          "airmail" -> {
            val stripeW = 14.dp.toPx()
            val insetYTop = 7.dp.toPx()
            val insetYBottom = size.height - 7.dp.toPx()
            var x = 8.dp.toPx()
            var flip = true
            while (x < size.width - 10.dp.toPx()) {
              val c = if (flip) SankalanTokens.Terracotta.copy(alpha = 0.56f) else Color(0xFF2A4365).copy(alpha = 0.56f)
              val endX = (x + stripeW * 0.68f).coerceAtMost(size.width - 8.dp.toPx())
              drawLine(color = c, start = Offset(x, insetYTop), end = Offset(endX, insetYTop), strokeWidth = 3.2.dp.toPx())
              drawLine(color = c, start = Offset(x, insetYBottom), end = Offset(endX, insetYBottom), strokeWidth = 3.2.dp.toPx())
              x += stripeW
              flip = !flip
            }
            drawRect(
              color = Color(0xFF2A4365).copy(alpha = 0.16f),
              topLeft = Offset(12.dp.toPx(), 14.dp.toPx()),
              size = Size((size.width - 24.dp.toPx()).coerceAtLeast(1f), (size.height - 28.dp.toPx()).coerceAtLeast(1f)),
              style = Stroke(width = 0.9.dp.toPx()),
            )
          }
          "obsidian_gold" -> {
            val outer = 10.dp.toPx()
            val inner = 15.dp.toPx()
            drawRect(
              color = SankalanTokens.AntiqueGold.copy(alpha = 0.52f),
              topLeft = Offset(outer, outer),
              size = Size(size.width - outer * 2, size.height - outer * 2),
              style = Stroke(width = 1.2.dp.toPx()),
            )
            drawRect(
              color = SankalanTokens.AntiqueGold.copy(alpha = 0.28f),
              topLeft = Offset(inner, inner),
              size = Size(size.width - inner * 2, size.height - inner * 2),
              style = Stroke(width = 0.7.dp.toPx()),
            )
            listOf(
              Offset(outer, outer),
              Offset(size.width - outer, outer),
              Offset(outer, size.height - outer),
              Offset(size.width - outer, size.height - outer),
            ).forEach { corner ->
              drawCircle(color = SankalanTokens.GoldHighlight.copy(alpha = 0.8f), radius = 2.6.dp.toPx(), center = corner)
            }
          }
          else -> {
            // Fine laid cotton paper: crisp horizontal laid ribs + subtle vertical chain weave
            val weaveColor =
              if (preset.isDarkPaper) SankalanTokens.AntiqueGold.copy(alpha = 0.09f)
              else SankalanTokens.Leather.copy(alpha = 0.045f)
            val chainColor =
              if (preset.isDarkPaper) SankalanTokens.AntiqueGold.copy(alpha = 0.16f)
              else SankalanTokens.PaperShadow.copy(alpha = 0.28f)
            var ry = 8.dp.toPx()
            val ribStep = 7.dp.toPx()
            while (ry < size.height) {
              drawLine(
                color = weaveColor,
                start = Offset(0f, ry),
                end = Offset(size.width, ry),
                strokeWidth = 0.6.dp.toPx(),
              )
              ry += ribStep
            }
            val chainStep = size.width * 0.085f
            var x = chainStep
            while (x < size.width) {
              drawLine(
                color = chainColor,
                start = Offset(x, 0f),
                end = Offset(x, size.height),
                strokeWidth = 0.7.dp.toPx(),
              )
              x += chainStep
            }
          }
        }

        // Physical left spine binding gutter shadow & subtle curvature ridge highlight
        drawRect(
          brush =
            Brush.horizontalGradient(
              colors =
                listOf(
                  Color.Black.copy(alpha = if (preset.isDarkPaper) 0.34f else 0.13f),
                  (if (preset.isDarkPaper) SankalanTokens.AntiqueGold else Color.White).copy(alpha = if (preset.isDarkPaper) 0.04f else 0.18f),
                  Color.Transparent,
                ),
              startX = 0f,
              endX = size.width * 0.075f,
            ),
          topLeft = Offset.Zero,
          size = Size(size.width * 0.075f, size.height),
        )
        // Soft bottom/right aged paper shadow depth + crisp inner highlight edge
        drawRect(
          brush =
            Brush.verticalGradient(
              colors =
                listOf(
                  Color.Transparent,
                  (if (preset.isDarkPaper) Color.Black else SankalanTokens.Leather).copy(alpha = 0.065f),
                ),
              startY = size.height * 0.85f,
              endY = size.height,
            ),
          topLeft = Offset(0f, size.height * 0.85f),
          size = Size(size.width, size.height * 0.15f),
        )
        if (!preset.isDarkPaper && page.background.edgeStyle == "clean_cut") {
          drawRoundRect(
            color = Color.White.copy(alpha = 0.45f),
            topLeft = Offset(1.5.dp.toPx(), 1.5.dp.toPx()),
            size = Size((size.width - 3.dp.toPx()).coerceAtLeast(1f), (size.height - 3.dp.toPx()).coerceAtLeast(1f)),
            cornerRadius = CornerRadius(9.dp.toPx()),
            style = Stroke(width = 1.dp.toPx()),
          )
        }
      }

      // 2. Optional Page Header (Date, Mood, Pin, Title)
      if (!page.dateIso.isNullOrBlank() || !page.mood.isNullOrBlank() || !page.title.isNullOrBlank() || page.pinned) {
        val pillBg =
          if (preset.isDarkPaper) SankalanTokens.Walnut800.copy(alpha = 0.72f)
          else SankalanTokens.Leather.copy(alpha = 0.08f)
        val moodTint = if (preset.isDarkPaper) SankalanTokens.GoldHighlight else SankalanTokens.Sage
        Column(
          modifier =
            Modifier
              .fillMaxWidth()
              .padding(horizontal = 15.dp, vertical = 11.dp),
          verticalArrangement = Arrangement.spacedBy(5.dp),
        ) {
          Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
          ) {
            Row(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.CenterVertically) {
              if (!page.dateIso.isNullOrBlank()) {
                Surface(
                  shape = RoundedCornerShape(8.dp),
                  color = pillBg,
                  border = BorderStroke(0.7.dp, SankalanTokens.AntiqueGold.copy(alpha = 0.35f)),
                ) {
                  Row(
                    modifier = Modifier.padding(horizontal = 7.dp, vertical = 2.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(4.dp),
                  ) {
                    Icon(
                      imageVector = Icons.Outlined.CalendarToday,
                      contentDescription = null,
                      tint = if (preset.isDarkPaper) SankalanTokens.AntiqueGold else SankalanTokens.Leather,
                      modifier = Modifier.size(10.dp),
                    )
                    Text(
                      text = formatDigits(page.dateIso, numeralStyle),
                      style = MaterialTheme.typography.labelSmall,
                      fontSize = 10.sp,
                      color = headerInk,
                    )
                  }
                }
              }
              if (!page.mood.isNullOrBlank()) {
                Surface(
                  shape = RoundedCornerShape(8.dp),
                  color = moodTint.copy(alpha = 0.13f),
                  border = BorderStroke(0.7.dp, moodTint.copy(alpha = 0.38f)),
                ) {
                  Row(
                    modifier = Modifier.padding(horizontal = 7.dp, vertical = 2.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(3.dp),
                  ) {
                    Icon(
                      imageVector = Icons.Outlined.Mood,
                      contentDescription = null,
                      tint = moodTint,
                      modifier = Modifier.size(10.dp),
                    )
                    Text(
                      text = page.mood,
                      style = MaterialTheme.typography.labelSmall,
                      fontSize = 10.sp,
                      color = moodTint,
                    )
                  }
                }
              }
            }
            if (page.pinned) {
              Icon(
                imageVector = Icons.Outlined.PushPin,
                contentDescription = null,
                tint = SankalanTokens.Terracotta,
                modifier = Modifier.size(13.dp),
              )
            }
          }
          if (!page.title.isNullOrBlank()) {
            Text(
              text = page.title,
              fontFamily = NotoSerifBengaliFontFamily,
              fontWeight = FontWeight.SemiBold,
              fontSize = (15.5f * scaleFactor.coerceAtLeast(0.85f)).sp,
              color = headerInk,
              maxLines = 1,
            )
            Row(
              modifier = Modifier.fillMaxWidth(),
              verticalAlignment = Alignment.CenterVertically,
              horizontalArrangement = Arrangement.spacedBy(6.dp),
            ) {
              Box(
                modifier =
                  Modifier
                    .weight(1f)
                    .height(1.dp)
                    .background(
                      Brush.horizontalGradient(
                        colors = listOf(SankalanTokens.AntiqueGold.copy(alpha = 0.55f), SankalanTokens.AntiqueGold.copy(alpha = 0.15f))
                      )
                    )
              )
              Box(
                modifier =
                  Modifier
                    .size(4.dp)
                    .rotate(45f)
                    .background(SankalanTokens.AntiqueGold.copy(alpha = 0.72f))
              )
              Box(
                modifier =
                  Modifier
                    .weight(0.25f)
                    .height(1.dp)
                    .background(SankalanTokens.AntiqueGold.copy(alpha = 0.18f))
              )
            }
          }
        }
      }

      // 3. Layered Canvas Elements (sorted by zIndex)
      sortedElements.forEach { el ->
        when (el.type) {
          "stroke" -> {
            val payload = remember(el.strokePointsJson) { CanvasPayloadCodec.decodeStroke(el.strokePointsJson) }
            if (payload != null && payload.points.isNotEmpty()) {
              Canvas(modifier = Modifier.fillMaxSize().alpha(el.opacity)) {
                drawStrokePayload(payload)
              }
            }
          }
          else -> {
            val px = (el.x * canvasW).roundToInt()
            val py = (el.y * canvasH).roundToInt()
            val pwDp = with(density) { (el.w * canvasW).toDp() }
            val phDp = with(density) { (el.h * canvasH).toDp() }
            val isPageBody = isPageBodyElement(el)
            val isTextElement = el.type == "text"
            val isDiagramBox = isDiagramTextBox(el) && el.assetId == DIAGRAM_BOX_ASSET_ID
            val isSelected = !isPageBody && el.id == selectedElementId
            val isInlineEditing = el.id == inlineEditingElementId && isTextElement && onInlineTextChange != null
            val activeLt = if (!isPageBody) liveTransformProvider() else null
            val isRatioResizing = activeLt?.isResizing == true && activeLt.anchorElementId == el.id
            val isLiveRotating = activeLt?.showRotationBadge == true && activeLt.anchorElementId == el.id

            Box(
              modifier =
                Modifier
                  .offset { IntOffset(px, py) }
                  .width(pwDp.coerceAtLeast(24.dp))
                  .height(phDp.coerceAtLeast(20.dp))
                  .graphicsLayer {
                    val lt = if (!isPageBody) liveTransformProvider() else null
                    if (lt != null && el.id in lt.targetIds) {
                      translationX = lt.dxNorm * canvasW
                      translationY = lt.dyNorm * canvasH
                      if (el.id == lt.anchorElementId) {
                        scaleX = lt.scaleX
                        scaleY = lt.scaleY
                        rotationZ = lt.rotationOverrideDeg ?: (el.rotation + lt.rotationDeltaDeg)
                      } else {
                        rotationZ = el.rotation
                      }
                    } else {
                      rotationZ = el.rotation
                    }
                    transformOrigin = TransformOrigin.Center
                  }
                  .alpha(el.opacity)
                  .then(
                    when {
                      isInlineEditing && isPageBody -> Modifier
                      isInlineEditing ->
                        Modifier
                          .background(
                            if (preset.isDarkPaper) SankalanTokens.Walnut900.copy(alpha = 0.25f)
                            else SankalanTokens.AntiqueGold.copy(alpha = 0.08f),
                            RoundedCornerShape(6.dp),
                          )
                          .border(
                            width = 1.6.dp,
                            color = SankalanTokens.AntiqueGold,
                            shape = RoundedCornerShape(6.dp),
                          )
                      isSelected && isTextElement ->
                        Modifier.border(
                          width = 1.8.dp,
                          color = SankalanTokens.AntiqueGold,
                          shape = RoundedCornerShape(5.dp),
                        )
                      isRatioResizing ->
                        Modifier.border(
                          width = 1.6.dp,
                          color = SankalanTokens.AntiqueGold.copy(alpha = 0.92f),
                          shape = RoundedCornerShape(4.dp),
                        )
                      isDiagramBox ->
                        Modifier
                          .background(
                            if (preset.isDarkPaper) SankalanTokens.Walnut900.copy(alpha = 0.16f)
                            else SankalanTokens.AntiqueGold.copy(alpha = 0.06f),
                            RoundedCornerShape(6.dp),
                          )
                          .border(
                            width = 0.9.dp,
                            color = SankalanTokens.AntiqueGold.copy(alpha = 0.45f),
                            shape = RoundedCornerShape(6.dp),
                          )
                      else -> Modifier
                    }
                  ),
            ) {
              when (el.type) {
                "text" -> {
                  if (isInlineEditing) {
                    RenderInlineTextEditor(
                      el = el,
                      scaleFactor = scaleFactor,
                      placeholder = inlinePlaceholder,
                      isDarkPaper = preset.isDarkPaper,
                      isPageBody = isPageBody,
                      onTextChange = { nextTxt -> onInlineTextChange?.invoke(el.id, nextTxt) },
                    )
                  } else {
                    RenderTextElement(el, scaleFactor, isPageBody = isPageBody)
                  }
                }
                "image" -> RenderImageElement(el)
                "shape" -> RenderShapeElement(el)
                "tape", "frame", "label", "sticker" ->
                  StudioAssetGraphic(
                    assetId = el.assetId,
                    elementType = el.type,
                    labelText = el.text,
                    customTintHex = el.colorHex,
                    blobRef = el.blobRef,
                  )
                "voice" ->
                  VoiceMemoryElementCard(
                    element = el,
                    isPlaying = el.id == playingVoiceElementId,
                    modifier =
                      if (onVoiceElementClick != null) {
                        Modifier.clickable { onVoiceElementClick(el) }
                      } else {
                        Modifier
                      },
                  )
              }

              if (!isInlineEditing) {
                if (isTextElement && isSelected) {
                  // Top-center rotation stem & gold rotate handle knob for text boxes
                  Box(
                    modifier =
                      Modifier
                        .align(Alignment.TopCenter)
                        .offset(y = (-30).dp),
                    contentAlignment = Alignment.TopCenter,
                  ) {
                    Column(horizontalAlignment = Alignment.CenterHorizontally) {
                      Surface(
                        shape = CircleShape,
                        color = SankalanTokens.AntiqueGold,
                        border = BorderStroke(1.6.dp, SankalanTokens.Walnut900),
                        shadowElevation = 4.dp,
                        modifier = Modifier.size(24.dp),
                      ) {
                        Box(contentAlignment = Alignment.Center) {
                          Icon(
                            imageVector = Icons.Outlined.RotateRight,
                            contentDescription = null,
                            tint = SankalanTokens.Walnut900,
                            modifier = Modifier.size(15.dp),
                          )
                        }
                      }
                      Box(
                        modifier =
                          Modifier
                            .width(1.8.dp)
                            .height(8.dp)
                            .background(SankalanTokens.AntiqueGold)
                      )
                    }
                  }

                  val liveAngle =
                    if (activeLt != null && activeLt.anchorElementId == el.id) {
                      activeLt.rotationOverrideDeg ?: (el.rotation + activeLt.rotationDeltaDeg)
                    } else {
                      el.rotation
                    }
                  if (showRotationAngleBadge || isLiveRotating || kotlin.math.abs(liveAngle) > 0.5f) {
                    Surface(
                      shape = RoundedCornerShape(8.dp),
                      color = SankalanTokens.Walnut900.copy(alpha = 0.88f),
                      border = BorderStroke(1.dp, SankalanTokens.AntiqueGold),
                      modifier = Modifier.align(Alignment.TopEnd).offset(x = 8.dp, y = (-24).dp),
                    ) {
                      Text(
                        text = "${(((liveAngle % 360f) + 360f) % 360f).roundToInt()}°",
                        fontSize = 10.sp,
                        fontWeight = FontWeight.Bold,
                        color = SankalanTokens.GoldHighlight,
                        modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp),
                      )
                    }
                  }

                  // Resize knob for text boxes
                  Box(
                    modifier =
                      Modifier
                        .align(Alignment.BottomEnd)
                        .offset(x = 7.dp, y = 7.dp)
                        .size(18.dp)
                        .background(SankalanTokens.AntiqueGold, CircleShape)
                        .border(1.6.dp, SankalanTokens.Walnut900, CircleShape)
                  )
                } else if (!isTextElement) {
                  // Stickers, photos, shapes & tapes: NO permanent selection box.
                  // Show subtle corner ratio handle dot when selected (for optional 1-finger ratio resize),
                  // and draw the ratio guide box & scale pill ONLY while resizing, or angle pill ONLY while rotating.
                  if (isLiveRotating) {
                    val liveAngle = activeLt.rotationOverrideDeg ?: (el.rotation + activeLt.rotationDeltaDeg)
                    Surface(
                      shape = RoundedCornerShape(8.dp),
                      color = SankalanTokens.Walnut900.copy(alpha = 0.88f),
                      border = BorderStroke(1.dp, SankalanTokens.AntiqueGold),
                      modifier = Modifier.align(Alignment.TopEnd).offset(x = 6.dp, y = (-24).dp),
                    ) {
                      Text(
                        text = "${(((liveAngle % 360f) + 360f) % 360f).roundToInt()}°",
                        fontSize = 10.sp,
                        fontWeight = FontWeight.Bold,
                        color = SankalanTokens.GoldHighlight,
                        modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp),
                      )
                    }
                  }

                  if (isRatioResizing) {
                    val pct = (activeLt.scaleX * 100f).roundToInt().coerceIn(20, 450)
                    Surface(
                      shape = RoundedCornerShape(8.dp),
                      color = SankalanTokens.Walnut900.copy(alpha = 0.88f),
                      border = BorderStroke(1.dp, SankalanTokens.AntiqueGold),
                      modifier = Modifier.align(Alignment.TopStart).offset(x = (-4).dp, y = (-24).dp),
                    ) {
                      Text(
                        text = "${pct}%",
                        fontSize = 10.sp,
                        fontWeight = FontWeight.Bold,
                        color = SankalanTokens.GoldHighlight,
                        modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp),
                      )
                    }
                    // Active ratio corner anchor dots on the temporary resize box
                    listOf(
                      Alignment.TopStart to Pair((-4).dp, (-4).dp),
                      Alignment.TopEnd to Pair(4.dp, (-4).dp),
                      Alignment.BottomStart to Pair((-4).dp, 4.dp),
                      Alignment.BottomEnd to Pair(4.dp, 4.dp),
                    ).forEach { (cornerAlign, offsets) ->
                      Box(
                        modifier =
                          Modifier
                            .align(cornerAlign)
                            .offset(x = offsets.first, y = offsets.second)
                            .size(9.dp)
                            .background(SankalanTokens.AntiqueGold, CircleShape)
                            .border(1.2.dp, SankalanTokens.Walnut900, CircleShape)
                      )
                    }
                  } else if (isSelected) {
                    // Unobtrusive bottom-right dot for optional ratio-wise resize (box remains hidden until resizing)
                    Box(
                      modifier =
                        Modifier
                          .align(Alignment.BottomEnd)
                          .offset(x = 5.dp, y = 5.dp)
                          .size(13.dp)
                          .alpha(0.76f)
                          .background(SankalanTokens.AntiqueGold, CircleShape)
                          .border(1.2.dp, SankalanTokens.Walnut900, CircleShape)
                    )
                  }
                }
              }
            }
          }
        }
      }

      // 4. Live In-Progress Ink Stroke Preview
      if (activeStrokePreview != null && activeStrokePreview.points.isNotEmpty()) {
        Canvas(modifier = Modifier.fillMaxSize()) {
          drawStrokePayload(activeStrokePreview)
        }
      }

      // 5. Magnetic Snapping Alignment Guides (Gold dashed hairlines read inside Draw phase)
      Canvas(modifier = Modifier.fillMaxSize()) {
        val lt = liveTransformProvider()
        val vList = lt?.verticalGuides ?: verticalGuides
        val hList = lt?.horizontalGuides ?: horizontalGuides
        if (vList.isNotEmpty() || hList.isNotEmpty()) {
          val dash = PathEffect.dashPathEffect(floatArrayOf(10f, 8f), 0f)
          vList.forEach { gx ->
            drawLine(
              color = SankalanTokens.AntiqueGold,
              start = Offset(gx * size.width, 0f),
              end = Offset(gx * size.width, size.height),
              strokeWidth = 1.2.dp.toPx(),
              pathEffect = dash,
            )
          }
          hList.forEach { gy ->
            drawLine(
              color = SankalanTokens.AntiqueGold,
              start = Offset(0f, gy * size.height),
              end = Offset(size.width, gy * size.height),
              strokeWidth = 1.2.dp.toPx(),
              pathEffect = dash,
            )
          }
        }
      }
    }
  }
}
}

private fun androidx.compose.ui.graphics.drawscope.DrawScope.drawStrokePayload(payload: StrokePayload) {
  val pen = PenKind.fromId(payload.tool)
  if (pen == PenKind.BRUSH) {
    drawRongtuliBrushStroke(payload)
    return
  }

  val baseColor = parseHexColor(payload.colorHex, SankalanTokens.Ink)
  val alpha =
    when (pen) {
      PenKind.HIGHLIGHTER -> 0.34f
      PenKind.PENCIL -> 0.72f
      PenKind.MARKER -> 0.90f
      else -> payload.opacity.coerceIn(0.1f, 1f)
    }
  val widthMultiplier =
    when (pen) {
      PenKind.HIGHLIGHTER -> 2.4f
      PenKind.MARKER -> 1.65f
      PenKind.PENCIL -> 0.8f
      else -> 1.0f
    }
  val pts = payload.points
  if (pts.isEmpty()) return
  if (pts.size == 1) {
    val r = (payload.widthRatio * size.width * widthMultiplier * (0.6f + pts[0].pressure * 0.6f)).coerceAtLeast(1.5f)
    drawCircle(
      color = baseColor.copy(alpha = alpha),
      radius = r / 2f,
      center = Offset(pts[0].x * size.width, pts[0].y * size.height),
    )
    return
  }

  // Smooth natural handwriting via quadratic midpoint curves (for pressure-uniform segments or subtle pressure feel)
  val avgPressure = pts.map { it.pressure }.average().toFloat().coerceIn(0.25f, 1.35f)
  val smoothW = (payload.widthRatio * size.width * widthMultiplier * (0.65f + avgPressure * 0.55f)).coerceAtLeast(1.5f)
  if (pts.size >= 3 && pen != PenKind.MARKER) {
    val path = buildSmoothStrokePath(pts, size.width, size.height)
    drawPath(
      path = path,
      color = baseColor.copy(alpha = alpha),
      style = Stroke(width = smoothW, cap = StrokeCap.Round, join = StrokeJoin.Round),
    )
    return
  }

  for (i in 0 until pts.lastIndex) {
    val p0 = pts[i]
    val p1 = pts[i + 1]
    val segPressure = ((p0.pressure + p1.pressure) * 0.5f).coerceIn(0.25f, 1.35f)
    val strokeW =
      (payload.widthRatio * size.width * widthMultiplier * (0.65f + segPressure * 0.55f))
        .coerceAtLeast(1.5f)
    drawLine(
      color = baseColor.copy(alpha = alpha),
      start = Offset(p0.x * size.width, p0.y * size.height),
      end = Offset(p1.x * size.width, p1.y * size.height),
      strokeWidth = strokeW,
      cap = if (pen == PenKind.MARKER) StrokeCap.Square else StrokeCap.Round,
    )
  }
}

private fun buildSmoothStrokePath(
  pts: List<StrokePoint>,
  canvasW: Float,
  canvasH: Float,
  dx: Float = 0f,
  dy: Float = 0f,
): Path =
  Path().apply {
    moveTo(pts[0].x * canvasW + dx, pts[0].y * canvasH + dy)
    if (pts.size == 2) {
      lineTo(pts[1].x * canvasW + dx, pts[1].y * canvasH + dy)
    } else {
      for (i in 1 until pts.lastIndex) {
        val x0 = pts[i].x * canvasW + dx
        val y0 = pts[i].y * canvasH + dy
        val x1 = pts[i + 1].x * canvasW + dx
        val y1 = pts[i + 1].y * canvasH + dy
        quadraticTo(x0, y0, (x0 + x1) * 0.5f, (y0 + y1) * 0.5f)
      }
      lineTo(pts.last().x * canvasW + dx, pts.last().y * canvasH + dy)
    }
  }

private fun androidx.compose.ui.graphics.drawscope.DrawScope.drawRongtuliBrushStroke(payload: StrokePayload) {
  val pts = payload.points
  if (pts.isEmpty()) return

  val brushType = RongtuliBrushType.fromId(payload.brushType)
  val flow = payload.opacity.coerceIn(0.20f, 1.0f)
  val primary = parseHexColor(payload.colorHex, SankalanTokens.Ink)
  val hasExplicitMix = !payload.secondaryColorHex.isNullOrBlank()
  val secondary =
    payload.secondaryColorHex?.let { parseHexColor(it, primary) }
      ?: lerpColor(primary, Color(0xFFF6EFE2), 0.28f)
  val tertiary = payload.tertiaryColorHex?.let { parseHexColor(it, secondary) }

  val avgPressure = pts.map { it.pressure }.average().toFloat().coerceIn(0.3f, 1.35f)
  val baseW = (payload.widthRatio * size.width * 1.45f * (0.72f + avgPressure * 0.45f)).coerceAtLeast(3.5f)

  val gradientColors =
    if (hasExplicitMix) {
      listOfNotNull(primary, secondary, tertiary)
    } else {
      listOf(primary, secondary, primary)
    }

  val minX = pts.minOf { it.x } * size.width
  val minY = pts.minOf { it.y } * size.height
  val maxX = (pts.maxOf { it.x } * size.width).coerceAtLeast(minX + 18f)
  val maxY = (pts.maxOf { it.y } * size.height).coerceAtLeast(minY + 18f)

  fun makeBrush(alphaScale: Float): Brush =
    Brush.linearGradient(
      colors = gradientColors.map { it.copy(alpha = (alphaScale * flow).coerceIn(0.03f, 1f)) },
      start = Offset(minX, minY),
      end = Offset(maxX, maxY),
    )

  if (pts.size == 1) {
    val c = Offset(pts[0].x * size.width, pts[0].y * size.height)
    when (brushType) {
      RongtuliBrushType.WATERCOLOR -> {
        drawCircle(
          brush =
            Brush.radialGradient(
              colors =
                listOf(
                  primary.copy(alpha = (0.48f * flow).coerceIn(0.05f, 1f)),
                  secondary.copy(alpha = (0.28f * flow).coerceIn(0.03f, 1f)),
                  (tertiary ?: secondary).copy(alpha = 0.04f),
                ),
              center = c,
              radius = baseW * 1.35f,
            ),
          radius = baseW * 1.35f,
          center = c,
        )
      }
      RongtuliBrushType.SPLATTER -> {
        drawCircle(color = primary.copy(alpha = 0.72f * flow), radius = baseW * 0.42f, center = c)
        for (d in 0 until 6) {
          val seed = (pts[0].x * 911f + pts[0].y * 577f + d * 43f)
          val angle = ((seed * 1.7f) % (2.0 * PI)).toFloat()
          val dist = baseW * (0.65f + ((seed * 0.37f) % 1.25f))
          val dropR = (baseW * (0.12f + ((seed * 0.19f) % 0.18f))).coerceAtLeast(1.5f)
          val dropColor = gradientColors[d % gradientColors.size]
          drawCircle(
            color = dropColor.copy(alpha = 0.72f * flow),
            radius = dropR,
            center = Offset(c.x + cos(angle) * dist, c.y + sin(angle) * dist),
          )
        }
      }
      else -> {
        drawCircle(color = primary.copy(alpha = 0.78f * flow), radius = baseW * 0.7f, center = c)
      }
    }
    return
  }

  val mainPath = buildSmoothStrokePath(pts, size.width, size.height)

  when (brushType) {
    RongtuliBrushType.WATERCOLOR -> {
      // Layer 1: Wide wet-edge bleed halo
      drawPath(
        path = mainPath,
        brush = makeBrush(0.15f),
        style = Stroke(width = baseW * 2.45f, cap = StrokeCap.Round, join = StrokeJoin.Round),
      )
      // Layer 2: Luminous mid watercolor wash
      drawPath(
        path = mainPath,
        brush = makeBrush(0.28f),
        style = Stroke(width = baseW * 1.65f, cap = StrokeCap.Round, join = StrokeJoin.Round),
      )
      // Layer 3: Concentrated pigment spine
      drawPath(
        path = mainPath,
        brush = makeBrush(0.45f),
        style = Stroke(width = baseW * 0.88f, cap = StrokeCap.Round, join = StrokeJoin.Round),
      )
      // Layer 4: Organic pigment blooms pooled along stroke path
      val step = (pts.size / 7).coerceAtLeast(1)
      for (i in pts.indices step step) {
        val pt = pts[i]
        val c = Offset(pt.x * size.width, pt.y * size.height)
        val bloomColor = gradientColors[(i / step) % gradientColors.size]
        val r = baseW * (1.15f + (i % 3) * 0.28f)
        drawCircle(
          brush =
            Brush.radialGradient(
              colors =
                listOf(
                  bloomColor.copy(alpha = (0.18f * flow).coerceIn(0.02f, 0.45f)),
                  bloomColor.copy(alpha = (0.08f * flow).coerceIn(0.01f, 0.25f)),
                  Color.Transparent,
                ),
              center = c,
              radius = r,
            ),
          radius = r,
          center = c,
        )
      }
    }

    RongtuliBrushType.ROUND_BRISTLE -> {
      // Soft under-wash uniting the hairs
      drawPath(
        path = mainPath,
        brush = makeBrush(0.36f),
        style = Stroke(width = baseW * 1.40f, cap = StrokeCap.Round, join = StrokeJoin.Round),
      )
      // Parallel brush hair tracks with individual pigment variations
      val offsets = floatArrayOf(-0.42f, -0.20f, 0f, 0.20f, 0.42f)
      offsets.forEachIndexed { idx, factor ->
        val shift = factor * baseW
        val hairPath = buildSmoothStrokePath(pts, size.width, size.height, dx = shift * 0.65f, dy = shift)
        val hairColor = gradientColors[idx % gradientColors.size]
        val hairAlpha = (if (idx == 2) 0.78f else 0.56f) * flow
        val hairWidth = (baseW * (if (idx == 2) 0.36f else 0.24f)).coerceAtLeast(1.2f)
        drawPath(
          path = hairPath,
          color = hairColor.copy(alpha = hairAlpha.coerceIn(0.05f, 1f)),
          style = Stroke(width = hairWidth, cap = StrokeCap.Round, join = StrokeJoin.Round),
        )
      }
    }

    RongtuliBrushType.FLAT_GOUACHE -> {
      // Thick opaque chisel body
      drawPath(
        path = mainPath,
        brush = makeBrush(0.90f),
        style = Stroke(width = baseW * 1.85f, cap = StrokeCap.Square, join = StrokeJoin.Bevel),
      )
      // Painterly impasto ridge offset slightly along top-left edge
      val ridgePath = buildSmoothStrokePath(pts, size.width, size.height, dx = baseW * 0.20f, dy = -baseW * 0.18f)
      drawPath(
        path = ridgePath,
        color = (tertiary ?: secondary).copy(alpha = (0.55f * flow).coerceIn(0.05f, 1f)),
        style = Stroke(width = (baseW * 0.52f).coerceAtLeast(1.5f), cap = StrokeCap.Square, join = StrokeJoin.Bevel),
      )
    }

    RongtuliBrushType.DRY_CALLIGRAPHY -> {
      // Textured core with soft outer edge
      drawPath(
        path = mainPath,
        brush = makeBrush(0.76f),
        style = Stroke(width = baseW * 1.05f, cap = StrokeCap.Round, join = StrokeJoin.Round),
      )
      // Broken dry-bristle drag streaks across paper tooth
      val dashA = PathEffect.dashPathEffect(floatArrayOf(baseW * 1.5f, baseW * 0.65f, baseW * 0.6f, baseW * 0.9f), 0f)
      val dashB = PathEffect.dashPathEffect(floatArrayOf(baseW * 0.85f, baseW * 0.8f, baseW * 1.9f, baseW * 0.55f), baseW * 0.7f)
      val streaks =
        listOf(
          Triple(-baseW * 0.34f, baseW * 0.26f, dashA),
          Triple(baseW * 0.32f, -baseW * 0.24f, dashB),
          Triple(baseW * 0.14f, baseW * 0.34f, dashA),
        )
      streaks.forEachIndexed { idx, (dx, dy, effect) ->
        val p = buildSmoothStrokePath(pts, size.width, size.height, dx = dx, dy = dy)
        val c = gradientColors[(idx + 1) % gradientColors.size]
        drawPath(
          path = p,
          color = c.copy(alpha = (0.64f * flow).coerceIn(0.05f, 1f)),
          style = Stroke(width = (baseW * 0.28f).coerceAtLeast(1.2f), cap = StrokeCap.Butt, pathEffect = effect),
        )
      }
    }

    RongtuliBrushType.SPLATTER -> {
      // Delicate watercolor mist ribbon underneath
      drawPath(
        path = mainPath,
        brush = makeBrush(0.32f),
        style = Stroke(width = baseW * 0.75f, cap = StrokeCap.Round, join = StrokeJoin.Round),
      )
      // Deterministic organic spray droplets (zero frame flicker)
      val stride = (pts.size / 26).coerceAtLeast(1)
      for (i in pts.indices step stride) {
        val pt = pts[i]
        val cx = pt.x * size.width
        val cy = pt.y * size.height
        val dropsHere = 3 + (i % 3)
        for (d in 0 until dropsHere) {
          val seed = kotlin.math.abs(pt.x * 1397f + pt.y * 733f + i * 19f + d * 53f)
          val angle = ((seed * 2.17f) % (2.0 * PI)).toFloat()
          val dist = baseW * (0.35f + ((seed * 0.41f) % 2.15f))
          val dropR = (baseW * (0.07f + ((seed * 0.23f) % 0.24f))).coerceAtLeast(1.2f)
          val dropColor = gradientColors[(i + d) % gradientColors.size]
          val dropAlpha = ((0.45f + ((seed * 0.13f) % 0.45f)) * flow).coerceIn(0.08f, 0.95f)
          drawCircle(
            color = dropColor.copy(alpha = dropAlpha),
            radius = dropR,
            center = Offset(cx + cos(angle) * dist, cy + sin(angle) * dist),
          )
        }
      }
    }
  }
}

@Composable
private fun RenderInlineTextEditor(
  el: CanvasElement,
  scaleFactor: Float,
  placeholder: String,
  isDarkPaper: Boolean,
  isPageBody: Boolean,
  onTextChange: (String) -> Unit,
) {
  val fontFamily = resolveEditorFontFamily(el.fontId)
  val baseSize = (el.fontSize ?: 15f) * scaleFactor.coerceIn(0.65f, 1.35f)
  val ink = parseHexColor(el.colorHex ?: if (isDarkPaper) "#F6EFE2" else "#302C29", SankalanTokens.Ink)
  val align =
    when (el.align) {
      "center" -> TextAlign.Center
      "right" -> TextAlign.End
      else -> TextAlign.Start
    }
  val textStyle =
    TextStyle(
      fontFamily = fontFamily,
      fontSize = baseSize.sp,
      lineHeight = (baseSize * if (isPageBody) 1.62f else 1.50f).sp,
      fontWeight = if (el.bold) FontWeight.Bold else FontWeight.Normal,
      fontStyle = if (el.italic) FontStyle.Italic else FontStyle.Normal,
      textDecoration = if (el.underline) TextDecoration.Underline else TextDecoration.None,
      color = ink,
      textAlign = align,
    )
  val focusRequester = remember { FocusRequester() }
  val keyboardController = LocalSoftwareKeyboardController.current

  LaunchedEffect(el.id) {
    focusRequester.requestFocus()
    keyboardController?.show()
  }

  val baseModifier =
    if (isPageBody) {
      Modifier.fillMaxSize().padding(horizontal = 2.dp, vertical = 1.dp).verticalScroll(rememberScrollState())
    } else {
      Modifier.fillMaxSize().padding(5.dp)
    }

  BasicTextField(
    value = el.text.orEmpty(),
    onValueChange = onTextChange,
    textStyle = textStyle,
    cursorBrush = SolidColor(ink),
    modifier = baseModifier.focusRequester(focusRequester),
    decorationBox = { innerTextField ->
      Box(modifier = Modifier.fillMaxSize()) {
        if (el.text.isNullOrEmpty() && placeholder.isNotEmpty()) {
          Text(
            text = placeholder,
            style = textStyle.copy(color = ink.copy(alpha = 0.42f)),
          )
        }
        innerTextField()
      }
    },
  )
}

@Composable
private fun RenderTextElement(
  el: CanvasElement,
  scaleFactor: Float,
  isPageBody: Boolean = false,
) {
  val fontFamily = resolveEditorFontFamily(el.fontId)
  val baseSize = (el.fontSize ?: 15f) * scaleFactor.coerceIn(0.65f, 1.35f)
  val ink = parseHexColor(el.colorHex ?: "#302C29", SankalanTokens.Ink)
  val align =
    when (el.align) {
      "center" -> TextAlign.Center
      "right" -> TextAlign.End
      else -> TextAlign.Start
    }
  Text(
    text = el.text.orEmpty(),
    style =
      TextStyle(
        fontFamily = fontFamily,
        fontSize = baseSize.sp,
        lineHeight = (baseSize * if (isPageBody) 1.62f else 1.50f).sp,
        fontWeight = if (el.bold) FontWeight.Bold else FontWeight.Normal,
        fontStyle = if (el.italic) FontStyle.Italic else FontStyle.Normal,
        textDecoration = if (el.underline) TextDecoration.Underline else TextDecoration.None,
        color = ink,
        textAlign = align,
      ),
    modifier =
      if (isPageBody) Modifier.fillMaxSize().padding(horizontal = 2.dp, vertical = 1.dp)
      else Modifier.fillMaxSize().padding(5.dp),
  )
}

@Composable
private fun RenderImageElement(el: CanvasElement) {
  val context = LocalContext.current
  val framePayload = remember(el.strokePointsJson) { CanvasPayloadCodec.decodeImageFrame(el.strokePointsJson) }
  val frameStyle = PhotoFrameStyle.fromId(framePayload.frameStyle)
  val safeModel =
    remember(el.blobRef, context) {
      MediaStorageCleaner.resolveAllowedLocalMediaFileOrNull(context, el.blobRef)
    }

  val clipShape =
    when (frameStyle) {
      PhotoFrameStyle.TORN_PAPER -> TornPaperShape
      PhotoFrameStyle.ROUNDED -> RoundedCornerShape(12.dp)
      PhotoFrameStyle.OVAL -> CircleShape
      PhotoFrameStyle.POLAROID,
      PhotoFrameStyle.CLEAN -> RoundedCornerShape(3.dp)
    }

  if (frameStyle == PhotoFrameStyle.POLAROID) {
    Surface(
      shape = RoundedCornerShape(4.dp),
      color = SankalanTokens.Cream,
      border = BorderStroke(1.dp, SankalanTokens.PaperShadow),
      shadowElevation = 4.dp,
      modifier = Modifier.fillMaxSize(),
    ) {
      Column(modifier = Modifier.fillMaxSize().padding(start = 6.dp, end = 6.dp, top = 6.dp, bottom = 14.dp)) {
        if (safeModel != null) {
          AsyncImage(
            model = safeModel,
            contentDescription = el.text ?: "Diary photo",
            contentScale = ContentScale.Crop,
            modifier =
              Modifier
                .weight(1f)
                .fillMaxWidth()
                .clip(RoundedCornerShape(2.dp))
                .graphicsLayer {
                  scaleX = framePayload.cropZoom
                  scaleY = framePayload.cropZoom
                  translationX = framePayload.cropOffsetX * 80f
                  translationY = framePayload.cropOffsetY * 80f
                },
          )
        } else {
          Box(
            modifier =
              Modifier
                .weight(1f)
                .fillMaxWidth()
                .clip(RoundedCornerShape(2.dp))
                .background(SankalanTokens.PaperShadow),
            contentAlignment = Alignment.Center,
          ) {
            Icon(
              imageVector = Icons.Outlined.Photo,
              contentDescription = el.text ?: "Photo unavailable",
              tint = SankalanTokens.Muted,
              modifier = Modifier.size(28.dp),
            )
          }
        }
      }
    }
  } else {
    Box(
      modifier =
        Modifier
          .fillMaxSize()
          .shadow(if (frameStyle == PhotoFrameStyle.TORN_PAPER) 4.dp else 2.dp, clipShape)
          .clip(clipShape)
          .background(SankalanTokens.PaperShadow),
      contentAlignment = Alignment.Center,
    ) {
      if (safeModel != null) {
        AsyncImage(
          model = safeModel,
          contentDescription = el.text ?: "Diary photo",
          contentScale = ContentScale.Crop,
          modifier =
            Modifier
              .fillMaxSize()
              .graphicsLayer {
                scaleX = framePayload.cropZoom
                scaleY = framePayload.cropZoom
                translationX = framePayload.cropOffsetX * 80f
                translationY = framePayload.cropOffsetY * 80f
              },
        )
      } else {
        Icon(
          imageVector = Icons.Outlined.Photo,
          contentDescription = el.text ?: "Photo unavailable",
          tint = SankalanTokens.Muted,
          modifier = Modifier.size(28.dp),
        )
      }
    }
  }
}

@Composable
private fun RenderShapeElement(el: CanvasElement) {
  val shapeColor = parseHexColor(el.colorHex ?: "#B08A4F", SankalanTokens.AntiqueGold)
  Canvas(modifier = Modifier.fillMaxSize()) {
    when (el.assetId) {
      ShapeKind.CIRCLE.id -> {
        drawCircle(color = shapeColor.copy(alpha = 0.25f))
        drawCircle(color = shapeColor, style = Stroke(width = 2.dp.toPx()))
      }
      ShapeKind.ROUNDED_CARD.id -> {
        drawRoundRect(
          color = shapeColor.copy(alpha = 0.16f),
          cornerRadius = CornerRadius(10.dp.toPx()),
        )
        drawRoundRect(
          color = shapeColor,
          cornerRadius = CornerRadius(10.dp.toPx()),
          style = Stroke(width = 1.5.dp.toPx()),
        )
      }
      ShapeKind.RIBBON_BANNER.id -> {
        val path =
          Path().apply {
            moveTo(0f, 0f)
            lineTo(size.width, 0f)
            lineTo(size.width * 0.92f, size.height * 0.5f)
            lineTo(size.width, size.height)
            lineTo(0f, size.height)
            lineTo(size.width * 0.08f, size.height * 0.5f)
            close()
          }
        drawPath(path, color = shapeColor.copy(alpha = 0.85f))
      }
      ShapeKind.DIVIDER_RULE.id -> {
        val midY = size.height / 2f
        drawLine(
          color = shapeColor,
          start = Offset(0f, midY),
          end = Offset(size.width, midY),
          strokeWidth = 2.dp.toPx(),
          cap = StrokeCap.Round,
        )
        drawCircle(color = shapeColor, radius = 3.5.dp.toPx(), center = Offset(size.width / 2f, midY))
      }
      ShapeKind.HEART.id -> {
        val w = size.width
        val h = size.height
        val path =
          Path().apply {
            moveTo(w * 0.5f, h * 0.88f)
            cubicTo(w * 0.1f, h * 0.62f, w * 0.05f, h * 0.22f, w * 0.3f, h * 0.18f)
            cubicTo(w * 0.44f, h * 0.16f, w * 0.5f, h * 0.30f, w * 0.5f, h * 0.36f)
            cubicTo(w * 0.5f, h * 0.30f, w * 0.56f, h * 0.16f, w * 0.7f, h * 0.18f)
            cubicTo(w * 0.95f, h * 0.22f, w * 0.9f, h * 0.62f, w * 0.5f, h * 0.88f)
            close()
          }
        drawPath(path, color = shapeColor.copy(alpha = 0.82f))
      }
      else -> {
        // 5-point star / emblem
        val cx = size.width / 2f
        val cy = size.height / 2f
        val outerR = size.minDimension * 0.46f
        val innerR = outerR * 0.42f
        val path = Path()
        for (i in 0 until 10) {
          val angle = Math.toRadians(-90.0 + i * 36.0)
          val r = if (i % 2 == 0) outerR else innerR
          val x = cx + (r * kotlin.math.cos(angle)).toFloat()
          val y = cy + (r * kotlin.math.sin(angle)).toFloat()
          if (i == 0) path.moveTo(x, y) else path.lineTo(x, y)
        }
        path.close()
        drawPath(path, color = shapeColor.copy(alpha = 0.85f))
      }
    }
  }
}
