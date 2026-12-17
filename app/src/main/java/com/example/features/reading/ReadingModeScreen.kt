package com.example.features.reading

import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.calculatePan
import androidx.compose.foundation.gestures.calculateZoom
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.ArrowBack
import androidx.compose.material.icons.automirrored.outlined.ArrowForward
import androidx.compose.material.icons.automirrored.outlined.MenuBook
import androidx.compose.material.icons.outlined.Close
import androidx.compose.material.icons.outlined.CollectionsBookmark
import androidx.compose.material.icons.outlined.Edit
import androidx.compose.material.icons.outlined.Fullscreen
import androidx.compose.material.icons.outlined.FullscreenExit
import androidx.compose.material.icons.outlined.PictureAsPdf
import androidx.compose.material.icons.outlined.ZoomOutMap
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.minimumInteractiveComponentSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.pointer.positionChange
import androidx.compose.ui.input.pointer.util.VelocityTracker
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.example.core.i18n.LocalStrings
import com.example.core.i18n.formatNumber
import com.example.core.model.AppSettings
import com.example.core.model.DiaryWithPages
import com.example.core.model.NumeralStyle
import com.example.core.model.ReadingLayout
import com.example.features.bookshelf.BookCoverArt
import com.example.features.editor.ParchmentPageSurface
import com.example.features.editor.VoiceNoteManager
import com.example.ui.components.SankalanAtmosphericBackdrop
import com.example.ui.theme.LocalSankalanPalette
import com.example.ui.theme.SankalanSpacing
import com.example.ui.theme.SankalanTokens
import kotlin.math.abs
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch

@Composable
fun ReadingModeScreen(
  diaryWithPages: DiaryWithPages,
  settings: AppSettings,
  initialPageId: String?,
  onDismiss: () -> Unit,
  onOpenPageManager: (currentPageId: String?) -> Unit,
  onRequestEditPage: (diaryId: String, pageId: String) -> Unit,
  onRequestExport: (activePageId: String?) -> Unit = {},
) {
  val strings = LocalStrings.current
  val palette = LocalSankalanPalette.current
  val context = LocalContext.current
  val scope = rememberCoroutineScope()

  val diary = diaryWithPages.diary
  val pages = remember(diaryWithPages.pages) { diaryWithPages.pages.sortedBy { it.order } }

  var activeLayout by remember(settings.readingLayout) { mutableStateOf(settings.readingLayout) }
  var preservedPageId by remember(diary.id, initialPageId) { mutableStateOf(initialPageId) }

  val slots =
    remember(diary, pages, activeLayout) {
      ReadingSlotBuilder.buildSlots(diary = diary, activePages = pages, layout = activeLayout)
    }

  var currentSlotIndex by remember(diary.id) {
    mutableIntStateOf(ReadingSlotBuilder.findSlotIndexForPageId(slots, initialPageId))
  }

  // Re-sync slot index whenever slots rebuild (layout switch or Page Manager reorder) while preserving Page.id!
  LaunchedEffect(slots, preservedPageId) {
    val targetIdx = ReadingSlotBuilder.findSlotIndexForPageId(slots, preservedPageId)
    if (preservedPageId != null) {
      currentSlotIndex = targetIdx.coerceIn(0, slots.lastIndex)
    } else if (currentSlotIndex > slots.lastIndex) {
      currentSlotIndex = slots.lastIndex.coerceAtLeast(0)
    }
  }

  val currentSlot = slots.getOrNull(currentSlotIndex)
  val currentPageId = ReadingSlotBuilder.primaryPageId(currentSlot)

  // Offline paper-turn SoundPool player & voice memory clip player
  val soundPlayer = remember { PageTurnSoundPlayer(context) }
  val voiceManager = remember(context) { VoiceNoteManager(context) }
  var playingVoiceElementId by remember { mutableStateOf<String?>(null) }
  DisposableEffect(Unit) {
    onDispose {
      soundPlayer.release()
      voiceManager.release()
    }
  }

  var isFullscreen by remember { mutableStateOf(false) }
  var zoomScale by remember { mutableFloatStateOf(1f) }
  var panOffset by remember { mutableStateOf(Offset.Zero) }

  // Interactive Page-Curl drag state (-1f..+1f; negative = curling forward to next slot)
  val curlProgress = remember { Animatable(0f) }
  var dragStartYFraction by remember { mutableFloatStateOf(0.5f) }
  var transitionJob by remember { mutableStateOf<Job?>(null) }
  val useCurl = settings.pageTurnAnimation && !settings.liteMode && !settings.reducedMotion

  val latestSlotIndex = rememberUpdatedState(currentSlotIndex)
  val latestSlots = rememberUpdatedState(slots)
  val latestUseCurl = rememberUpdatedState(useCurl)
  val latestZoomScale = rememberUpdatedState(zoomScale)
  val latestPanOffset = rememberUpdatedState(panOffset)

  fun goToSlot(newIndex: Int) {
    val slotList = latestSlots.value
    val curIdx = latestSlotIndex.value
    val clamped = newIndex.coerceIn(0, slotList.lastIndex.coerceAtLeast(0))
    if (clamped == curIdx || slotList.isEmpty()) {
      transitionJob?.cancel()
      transitionJob = scope.launch { curlProgress.animateTo(0f, tween(160)) }
      return
    }
    val direction = if (clamped > curIdx) -1f else 1f
    transitionJob?.cancel()
    transitionJob =
      scope.launch {
        val remainingRatio = (1f - abs(curlProgress.value)).coerceIn(0.15f, 1f)
        val durationMs = ((if (latestUseCurl.value) 230 else 160) * remainingRatio).toInt().coerceIn(80, 250)
        curlProgress.animateTo(
          targetValue = direction,
          animationSpec = tween(durationMillis = durationMs, easing = FastOutSlowInEasing),
        )
        currentSlotIndex = clamped
        preservedPageId = ReadingSlotBuilder.primaryPageId(slotList[clamped])
        zoomScale = 1f
        panOffset = Offset.Zero
        voiceManager.stopPlayback()
        playingVoiceElementId = null
        soundPlayer.playIfEnabled(settings.pageTurnSound)
        curlProgress.snapTo(0f)
      }
  }

  BackHandler {
    if (isFullscreen) {
      isFullscreen = false
    } else {
      onDismiss()
    }
  }

  Box(
    modifier =
      Modifier
        .fillMaxSize()
        .clickable(
          interactionSource = remember { MutableInteractionSource() },
          indication = null,
          onClick = {},
        )
  ) {
    Surface(
      color = palette.background,
      contentColor = palette.textPrimary,
      modifier = Modifier.fillMaxSize(),
    ) {
      SankalanAtmosphericBackdrop(modifier = Modifier.fillMaxSize()) {
        Column(
          modifier = Modifier.fillMaxSize().windowInsetsPadding(WindowInsets.safeDrawing),
          horizontalAlignment = Alignment.CenterHorizontally,
        ) {
          // Top Reading HUD
          AnimatedVisibility(
            visible = !isFullscreen,
            enter = fadeIn(tween(180)),
            exit = fadeOut(tween(180)),
          ) {
            Surface(
              color = palette.shelfSurface.copy(alpha = 0.96f),
              modifier = Modifier.fillMaxWidth(),
            ) {
              Column(modifier = Modifier.fillMaxWidth()) {
                BoxWithConstraints(modifier = Modifier.fillMaxWidth()) {
                  val isCompactHeader = maxWidth < 600.dp

                if (isCompactHeader) {
                  Column(
                    modifier =
                      Modifier
                        .fillMaxWidth()
                        .padding(horizontal = SankalanSpacing.sm, vertical = SankalanSpacing.xs),
                    verticalArrangement = Arrangement.spacedBy(4.dp),
                  ) {
                    Row(
                      modifier = Modifier.fillMaxWidth(),
                      verticalAlignment = Alignment.CenterVertically,
                    ) {
                      IconButton(
                        onClick = onDismiss,
                        modifier = Modifier.minimumInteractiveComponentSize().testTag("reading_close_button"),
                      ) {
                        Icon(Icons.Outlined.Close, contentDescription = strings.closeLabel, tint = palette.textPrimary)
                      }

                      Column(modifier = Modifier.weight(1f).padding(horizontal = 4.dp)) {
                        Text(
                          text = diary.title,
                          style = MaterialTheme.typography.titleMedium,
                          color = palette.textPrimary,
                          maxLines = 1,
                          overflow = TextOverflow.Ellipsis,
                        )
                        Text(
                          text = formatSlotLabel(currentSlot, settings.numeralStyle),
                          style = MaterialTheme.typography.labelSmall,
                          color = palette.goldAccent,
                          maxLines = 1,
                          overflow = TextOverflow.Ellipsis,
                        )
                      }

                      if (currentPageId != null) {
                        IconButton(
                          onClick = { onRequestEditPage(diary.id, currentPageId) },
                          modifier = Modifier.minimumInteractiveComponentSize().testTag("reading_edit_page_button"),
                        ) {
                          Icon(
                            imageVector = Icons.Outlined.Edit,
                            contentDescription = strings.editPage,
                            tint = palette.goldAccent,
                          )
                        }
                      }

                      IconButton(
                        onClick = { isFullscreen = true },
                        modifier = Modifier.minimumInteractiveComponentSize().testTag("reading_fullscreen_button"),
                      ) {
                        Icon(
                          imageVector = Icons.Outlined.Fullscreen,
                          contentDescription = strings.toggleFullscreenLabel,
                          tint = palette.textPrimary,
                        )
                      }
                    }

                    Row(
                      modifier =
                        Modifier
                          .fillMaxWidth()
                          .horizontalScroll(rememberScrollState())
                          .padding(horizontal = SankalanSpacing.xs, vertical = 2.dp),
                      horizontalArrangement = Arrangement.spacedBy(8.dp),
                      verticalAlignment = Alignment.CenterVertically,
                    ) {
                      OutlinedButton(
                        onClick = {
                          val savedId = currentPageId
                          activeLayout =
                            if (activeLayout == ReadingLayout.SINGLE) ReadingLayout.SPREAD
                            else ReadingLayout.SINGLE
                          preservedPageId = savedId
                        },
                        border = BorderStroke(1.dp, palette.borderGold),
                        shape = MaterialTheme.shapes.small,
                        contentPadding = PaddingValues(horizontal = 10.dp, vertical = 6.dp),
                        modifier = Modifier.testTag("reading_layout_toggle"),
                      ) {
                        Icon(
                          imageVector = Icons.AutoMirrored.Outlined.MenuBook,
                          contentDescription = strings.readingLayoutLabel,
                          tint = palette.goldAccent,
                          modifier = Modifier.size(16.dp),
                        )
                        Spacer(modifier = Modifier.width(5.dp))
                        Text(
                          text =
                            if (activeLayout == ReadingLayout.SINGLE) strings.singlePageLayout
                            else strings.twoPageSpreadLayout,
                          style = MaterialTheme.typography.labelSmall,
                          color = palette.textPrimary,
                          maxLines = 1,
                        )
                      }

                      OutlinedButton(
                        onClick = { onOpenPageManager(currentPageId) },
                        border = BorderStroke(1.dp, palette.borderSubtle),
                        shape = MaterialTheme.shapes.small,
                        contentPadding = PaddingValues(horizontal = 10.dp, vertical = 6.dp),
                        modifier = Modifier.testTag("reading_open_page_manager"),
                      ) {
                        Icon(
                          imageVector = Icons.Outlined.CollectionsBookmark,
                          contentDescription = strings.pageManager,
                          tint = palette.goldAccent,
                          modifier = Modifier.size(16.dp),
                        )
                        Spacer(modifier = Modifier.width(5.dp))
                        Text(
                          text = strings.pageManager,
                          style = MaterialTheme.typography.labelSmall,
                          color = palette.textPrimary,
                          maxLines = 1,
                        )
                      }

                      OutlinedButton(
                        onClick = { onRequestExport(currentPageId) },
                        border = BorderStroke(1.dp, palette.borderSubtle),
                        shape = MaterialTheme.shapes.small,
                        contentPadding = PaddingValues(horizontal = 10.dp, vertical = 6.dp),
                        modifier = Modifier.testTag("reading_export_button"),
                      ) {
                        Icon(
                          imageVector = Icons.Outlined.PictureAsPdf,
                          contentDescription = strings.exportDiaryTitle,
                          tint = palette.goldAccent,
                          modifier = Modifier.size(16.dp),
                        )
                        Spacer(modifier = Modifier.width(5.dp))
                        Text(
                          text = strings.exportDiaryTitle,
                          style = MaterialTheme.typography.labelSmall,
                          color = palette.textPrimary,
                          maxLines = 1,
                        )
                      }
                    }
                  }
                } else {
                  Row(
                    modifier =
                      Modifier
                        .fillMaxWidth()
                        .padding(horizontal = SankalanSpacing.md, vertical = SankalanSpacing.sm),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                  ) {
                    IconButton(
                      onClick = onDismiss,
                      modifier = Modifier.minimumInteractiveComponentSize().testTag("reading_close_button"),
                    ) {
                      Icon(Icons.Outlined.Close, contentDescription = strings.closeLabel, tint = palette.textPrimary)
                    }

                    Column(modifier = Modifier.weight(1f).padding(horizontal = SankalanSpacing.xs)) {
                      Text(
                        text = diary.title,
                        style = MaterialTheme.typography.titleMedium,
                        color = palette.textPrimary,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                      )
                      Text(
                        text = formatSlotLabel(currentSlot, settings.numeralStyle),
                        style = MaterialTheme.typography.labelSmall,
                        color = palette.goldAccent,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                      )
                    }

                    OutlinedButton(
                      onClick = {
                        val savedId = currentPageId
                        activeLayout =
                          if (activeLayout == ReadingLayout.SINGLE) ReadingLayout.SPREAD
                          else ReadingLayout.SINGLE
                        preservedPageId = savedId
                      },
                      border = BorderStroke(1.dp, palette.borderGold),
                      shape = MaterialTheme.shapes.small,
                      contentPadding = PaddingValues(horizontal = 10.dp, vertical = 6.dp),
                      modifier = Modifier.minimumInteractiveComponentSize().testTag("reading_layout_toggle"),
                    ) {
                      Icon(
                        imageVector = Icons.AutoMirrored.Outlined.MenuBook,
                        contentDescription = strings.readingLayoutLabel,
                        tint = palette.goldAccent,
                        modifier = Modifier.size(16.dp),
                      )
                      Spacer(modifier = Modifier.width(4.dp))
                      Text(
                        text =
                          if (activeLayout == ReadingLayout.SINGLE) strings.singlePageLayout
                          else strings.twoPageSpreadLayout,
                        style = MaterialTheme.typography.labelSmall,
                        color = palette.textPrimary,
                        maxLines = 1,
                      )
                    }

                    IconButton(
                      onClick = { onOpenPageManager(currentPageId) },
                      modifier = Modifier.minimumInteractiveComponentSize().testTag("reading_open_page_manager"),
                    ) {
                      Icon(
                        imageVector = Icons.Outlined.CollectionsBookmark,
                        contentDescription = strings.pageManager,
                        tint = palette.goldAccent,
                      )
                    }

                    if (currentPageId != null) {
                      IconButton(
                        onClick = { onRequestEditPage(diary.id, currentPageId) },
                        modifier = Modifier.minimumInteractiveComponentSize().testTag("reading_edit_page_button"),
                      ) {
                        Icon(
                          imageVector = Icons.Outlined.Edit,
                          contentDescription = strings.editPage,
                          tint = palette.goldAccent,
                        )
                      }
                    }

                    IconButton(
                      onClick = { onRequestExport(currentPageId) },
                      modifier = Modifier.minimumInteractiveComponentSize().testTag("reading_export_button"),
                    ) {
                      Icon(
                        imageVector = Icons.Outlined.PictureAsPdf,
                        contentDescription = strings.exportDiaryTitle,
                        tint = palette.goldAccent,
                      )
                    }

                    IconButton(
                      onClick = { isFullscreen = true },
                      modifier = Modifier.minimumInteractiveComponentSize().testTag("reading_fullscreen_button"),
                    ) {
                      Icon(
                        imageVector = Icons.Outlined.Fullscreen,
                        contentDescription = strings.toggleFullscreenLabel,
                        tint = palette.textPrimary,
                      )
                    }
                  }
                }
              }
                val progress =
                  if (slots.size <= 1) 1f
                  else ((currentSlotIndex + 1).toFloat() / slots.size.toFloat()).coerceIn(0f, 1f)
                Box(
                  modifier =
                    Modifier
                      .fillMaxWidth()
                      .height(2.dp)
                      .background(palette.borderSubtle.copy(alpha = 0.55f)),
                ) {
                  Box(
                    modifier =
                      Modifier
                        .fillMaxHeight()
                        .fillMaxWidth(progress)
                        .background(
                          Brush.horizontalGradient(
                            colors = listOf(palette.goldAccent.copy(alpha = 0.7f), SankalanTokens.GoldHighlight)
                          )
                        ),
                  )
                }
              }
            }
          }

          // Center Interactive Book Stage (Unified Corner/Edge Drag Curl + Pinch Zoom + Double-Tap Zoom)
          Box(
            modifier =
              Modifier
                .weight(1f)
                .fillMaxWidth()
                .widthIn(max = 980.dp)
                .padding(
                  horizontal = if (isFullscreen) SankalanSpacing.sm else SankalanSpacing.md,
                  vertical = if (isFullscreen) SankalanSpacing.sm else SankalanSpacing.md,
                )
                .testTag("reading_book_stage")
                .pointerInput(Unit) {
                  awaitEachGesture {
                    val down = awaitFirstDown(requireUnconsumed = false)
                    val startPos = down.position
                    val stageW = size.width.coerceAtLeast(1).toFloat()
                    val stageH = size.height.coerceAtLeast(1).toFloat()
                    val startYFrac = (startPos.y / stageH).coerceIn(0.1f, 0.9f)
                    val nearCornerOrEdge = startPos.x <= stageW * 0.24f || startPos.x >= stageW * 0.76f
                    val velocityTracker = VelocityTracker().apply {
                      addPosition(down.uptimeMillis, startPos)
                    }
                    var mode = 0 // 0=undecided, 1=page_turn, 2=pan_zoomed, 3=pinch_zoom
                    while (true) {
                      val event = awaitPointerEvent()
                      val pressed = event.changes.filter { it.pressed }
                      if (pressed.isEmpty()) break

                      if (pressed.size >= 2) {
                        mode = 3
                        val zoomChange = event.calculateZoom()
                        val panChange = event.calculatePan()
                        val newZoom = (latestZoomScale.value * zoomChange).coerceIn(1f, 3f)
                        zoomScale = newZoom
                        panOffset =
                          if (newZoom <= 1.02f) Offset.Zero
                          else {
                            val maxPanX = size.width * (newZoom - 1f) * 0.45f
                            val maxPanY = size.height * (newZoom - 1f) * 0.45f
                            Offset(
                              x = (latestPanOffset.value.x + panChange.x).coerceIn(-maxPanX, maxPanX),
                              y = (latestPanOffset.value.y + panChange.y).coerceIn(-maxPanY, maxPanY),
                            )
                          }
                        event.changes.forEach { it.consume() }
                        if (abs(curlProgress.value) > 0.005f) {
                          transitionJob?.cancel()
                          transitionJob = scope.launch { curlProgress.animateTo(0f, tween(120)) }
                        }
                      } else {
                        val change = pressed.first()
                        val delta = change.positionChange()
                        if (mode == 3) {
                          // Stay in pinch mode until all fingers lift
                          change.consume()
                        } else if (latestZoomScale.value > 1.05f) {
                          val totalOffset = change.position - startPos
                          if (mode == 2 || totalOffset.getDistance() > viewConfiguration.touchSlop) {
                            mode = 2
                            val curZoom = latestZoomScale.value
                            val maxPanX = size.width * (curZoom - 1f) * 0.45f
                            val maxPanY = size.height * (curZoom - 1f) * 0.45f
                            panOffset =
                              Offset(
                                x = (latestPanOffset.value.x + delta.x).coerceIn(-maxPanX, maxPanX),
                                y = (latestPanOffset.value.y + delta.y).coerceIn(-maxPanY, maxPanY),
                              )
                            change.consume()
                          }
                        } else {
                          if (mode == 0) {
                            val totalOffset = change.position - startPos
                            if (totalOffset.getDistance() > viewConfiguration.touchSlop &&
                              PageTurnPhysics.isPageTurnDragSlope(totalOffset.x, totalOffset.y, nearCornerOrEdge)
                            ) {
                              mode = 1
                              dragStartYFraction = startYFrac
                              transitionJob?.cancel()
                              val lastIdx = latestSlots.value.lastIndex
                              val curIdx = latestSlotIndex.value
                              val next =
                                PageTurnPhysics.computeDragProgress(
                                  dragDeltaPx = totalOffset.x,
                                  stageWidthPx = stageW,
                                  currentProgress = curlProgress.value,
                                  canFlipForward = curIdx < lastIdx,
                                  canFlipBackward = curIdx > 0,
                                )
                              scope.launch(start = CoroutineStart.UNDISPATCHED) {
                                curlProgress.snapTo(next)
                              }
                              velocityTracker.addPosition(change.uptimeMillis, change.position)
                              change.consume()
                            }
                          } else if (mode == 1) {
                            velocityTracker.addPosition(change.uptimeMillis, change.position)
                            change.consume()
                            val lastIdx = latestSlots.value.lastIndex
                            val curIdx = latestSlotIndex.value
                            val next =
                              PageTurnPhysics.computeDragProgress(
                                dragDeltaPx = delta.x,
                                stageWidthPx = stageW,
                                currentProgress = curlProgress.value,
                                canFlipForward = curIdx < lastIdx,
                                canFlipBackward = curIdx > 0,
                              )
                            scope.launch(start = CoroutineStart.UNDISPATCHED) {
                              curlProgress.snapTo(next)
                            }
                          }
                        }
                      }
                    }

                    if (mode == 1) {
                      val velocityX = velocityTracker.calculateVelocity().x
                      val curIdx = latestSlotIndex.value
                      val lastIdx = latestSlots.value.lastIndex
                      val targetIdx =
                        PageTurnPhysics.resolveSwipeOutcome(
                          progress = curlProgress.value,
                          velocityX = velocityX,
                          currentSlotIndex = curIdx,
                          lastSlotIndex = lastIdx,
                        )
                      if (targetIdx != curIdx) {
                        goToSlot(targetIdx)
                      } else {
                        transitionJob?.cancel()
                        transitionJob =
                          scope.launch {
                            curlProgress.animateTo(
                              targetValue = 0f,
                              animationSpec = spring(stiffness = 520f, dampingRatio = 0.84f),
                            )
                          }
                      }
                    }
                  }
                }
                .pointerInput(Unit) {
                  detectTapGestures(
                    onDoubleTap = {
                      if (latestZoomScale.value > 1.05f) {
                        zoomScale = 1f
                        panOffset = Offset.Zero
                      } else {
                        zoomScale = 1.85f
                      }
                    },
                    onTap = { tapOffset ->
                      val curIdx = latestSlotIndex.value
                      val lastIdx = latestSlots.value.lastIndex
                      val w = size.width.toFloat().coerceAtLeast(1f)
                      val h = size.height.toFloat().coerceAtLeast(1f)
                      val tappedRightCorner =
                        latestZoomScale.value <= 1.05f &&
                          tapOffset.x >= w * 0.78f &&
                          tapOffset.y >= h * 0.78f &&
                          curIdx < lastIdx
                      val tappedLeftCorner =
                        latestZoomScale.value <= 1.05f &&
                          tapOffset.x <= w * 0.22f &&
                          tapOffset.y >= h * 0.78f &&
                          curIdx > 0
                      when {
                        tappedRightCorner -> {
                          dragStartYFraction = 0.85f
                          goToSlot(curIdx + 1)
                        }
                        tappedLeftCorner -> {
                          dragStartYFraction = 0.85f
                          goToSlot(curIdx - 1)
                        }
                        else -> isFullscreen = !isFullscreen
                      }
                    },
                  )
                },
            contentAlignment = Alignment.Center,
          ) {
            val dragNorm = curlProgress.value
            val absCurl = abs(dragNorm).coerceIn(0f, 1f)
            val underneathSlot =
              when {
                dragNorm < -0.002f -> slots.getOrNull(currentSlotIndex + 1)
                dragNorm > 0.002f -> slots.getOrNull(currentSlotIndex - 1)
                else -> null
              }
            val onVoiceClick: (com.example.core.model.CanvasElement) -> Unit = { el ->
              voiceManager.togglePlay(el.id, el.blobRef) { activeId ->
                playingVoiceElementId = activeId
              }
            }

            // Underneath revealing page (next or previous slot revealed while peeling top page)
            if (underneathSlot != null) {
              Box(
                modifier =
                  Modifier
                    .fillMaxSize()
                    .graphicsLayer {
                      val revealScale = 0.96f + 0.04f * absCurl
                      scaleX = revealScale
                      scaleY = revealScale
                      alpha = (0.62f + 0.38f * absCurl).coerceIn(0f, 1f)
                    },
                contentAlignment = Alignment.Center,
              ) {
                SlotContentRenderer(
                  slot = underneathSlot,
                  numeralStyle = settings.numeralStyle,
                  playingVoiceElementId = playingVoiceElementId,
                  onVoiceElementClick = onVoiceClick,
                )
                Box(
                  modifier =
                    Modifier
                      .fillMaxSize()
                      .background(Color.Black.copy(alpha = (1f - absCurl) * 0.26f))
                )
              }
            }

            // Active top page (follows finger drag 1:1 from any corner or edge)
            Box(
              modifier =
                Modifier
                  .fillMaxSize()
                  .graphicsLayer {
                    scaleX = zoomScale
                    scaleY = zoomScale
                    translationX = panOffset.x + dragNorm * size.width * 0.92f
                    translationY = panOffset.y
                    if (useCurl && absCurl > 0.002f) {
                      rotationY = dragNorm * 24f
                      rotationZ = dragNorm * (dragStartYFraction - 0.5f) * 14f
                      cameraDistance = 16f * density
                      transformOrigin =
                        if (dragNorm < 0f) TransformOrigin(0f, dragStartYFraction)
                        else TransformOrigin(1f, dragStartYFraction)
                      alpha = (1f - ((absCurl - 0.72f).coerceAtLeast(0f) / 0.28f) * 0.65f).coerceIn(0.35f, 1f)
                    } else if (!useCurl && absCurl > 0.002f) {
                      alpha = (1f - absCurl * 0.35f).coerceIn(0.45f, 1f)
                    }
                  },
              contentAlignment = Alignment.Center,
            ) {
              SlotContentRenderer(
                slot = currentSlot,
                numeralStyle = settings.numeralStyle,
                playingVoiceElementId = playingVoiceElementId,
                onVoiceElementClick = onVoiceClick,
                useCurl = useCurl,
                dragNorm = dragNorm,
                showRestCues = zoomScale <= 1.05f && absCurl < 0.03f,
                canFlipForward = currentSlotIndex < slots.lastIndex,
                canFlipBackward = currentSlotIndex > 0,
              )
            }

            // Floating Fullscreen Exit + Zoom Reset Chips
            if (zoomScale > 1.05f || isFullscreen) {
              Row(
                modifier = Modifier.align(Alignment.TopEnd).padding(SankalanSpacing.sm),
                horizontalArrangement = Arrangement.spacedBy(SankalanSpacing.xs),
              ) {
                if (zoomScale > 1.05f) {
                  Surface(
                    shape = RoundedCornerShape(18.dp),
                    color = palette.shelfSurface.copy(alpha = 0.92f),
                    border = BorderStroke(1.dp, palette.borderGold),
                    onClick = {
                      zoomScale = 1f
                      panOffset = Offset.Zero
                    },
                    modifier = Modifier.testTag("reading_reset_zoom"),
                  ) {
                    Row(
                      modifier = Modifier.padding(horizontal = 10.dp, vertical = 6.dp),
                      verticalAlignment = Alignment.CenterVertically,
                      horizontalArrangement = Arrangement.spacedBy(4.dp),
                    ) {
                      Icon(Icons.Outlined.ZoomOutMap, contentDescription = null, tint = palette.goldAccent, modifier = Modifier.size(16.dp))
                      Text(text = strings.resetZoomLabel, style = MaterialTheme.typography.labelSmall)
                    }
                  }
                }
                if (isFullscreen) {
                  Surface(
                    shape = RoundedCornerShape(18.dp),
                    color = palette.shelfSurface.copy(alpha = 0.92f),
                    border = BorderStroke(1.dp, palette.borderGold),
                    onClick = { isFullscreen = false },
                    modifier = Modifier.testTag("reading_exit_fullscreen"),
                  ) {
                    Icon(
                      imageVector = Icons.Outlined.FullscreenExit,
                      contentDescription = strings.toggleFullscreenLabel,
                      tint = palette.goldAccent,
                      modifier = Modifier.padding(8.dp).size(18.dp),
                    )
                  }
                }
              }
            }
          }

          // Bottom Prev / Hint / Next Controls
          AnimatedVisibility(
            visible = !isFullscreen,
            enter = fadeIn(tween(180)),
            exit = fadeOut(tween(180)),
          ) {
            Surface(
              color = palette.shelfSurface.copy(alpha = 0.94f),
              modifier = Modifier.fillMaxWidth(),
            ) {
              Column(
                modifier = Modifier.fillMaxWidth(),
                horizontalAlignment = Alignment.CenterHorizontally,
              ) {
                HorizontalDivider(color = palette.borderGold.copy(alpha = 0.4f), thickness = 1.dp)
                Column(
                  modifier =
                    Modifier
                      .fillMaxWidth()
                      .widthIn(max = 980.dp)
                      .padding(horizontal = SankalanSpacing.md)
                      .padding(top = SankalanSpacing.xs, bottom = SankalanSpacing.sm),
                  verticalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                  Text(
                    text = strings.tapToToggleHudHint,
                    style = MaterialTheme.typography.labelSmall,
                    color = palette.textSecondary,
                    textAlign = TextAlign.Center,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.fillMaxWidth(),
                  )

                  Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(SankalanSpacing.xs),
                    verticalAlignment = Alignment.CenterVertically,
                  ) {
                    OutlinedButton(
                      onClick = { goToSlot(currentSlotIndex - 1) },
                      enabled = currentSlotIndex > 0,
                      border = BorderStroke(1.dp, palette.borderGold),
                      shape = MaterialTheme.shapes.small,
                      contentPadding = PaddingValues(horizontal = 8.dp, vertical = 6.dp),
                      modifier = Modifier.weight(1f).minimumInteractiveComponentSize().testTag("reading_prev_button"),
                    ) {
                      Icon(Icons.AutoMirrored.Outlined.ArrowBack, contentDescription = null, modifier = Modifier.size(16.dp))
                      Spacer(modifier = Modifier.width(4.dp))
                      Text(text = strings.prevPageLabel, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    }

                    OutlinedButton(
                      onClick = { goToSlot(0) },
                      enabled = currentSlotIndex != 0,
                      border = BorderStroke(1.dp, palette.borderSubtle),
                      shape = MaterialTheme.shapes.small,
                      contentPadding = PaddingValues(horizontal = 12.dp, vertical = 6.dp),
                      modifier = Modifier.minimumInteractiveComponentSize().testTag("reading_cover_button"),
                    ) {
                      Text(text = strings.coverLabel, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    }

                    Button(
                      onClick = { goToSlot(currentSlotIndex + 1) },
                      enabled = currentSlotIndex < slots.lastIndex,
                      colors =
                        ButtonDefaults.buttonColors(
                          containerColor = palette.goldAccent,
                          contentColor = SankalanTokens.Walnut900,
                        ),
                      shape = MaterialTheme.shapes.small,
                      contentPadding = PaddingValues(horizontal = 8.dp, vertical = 6.dp),
                      modifier = Modifier.weight(1f).minimumInteractiveComponentSize().testTag("reading_next_button"),
                    ) {
                      Text(text = strings.nextPageLabel, maxLines = 1, overflow = TextOverflow.Ellipsis)
                      Spacer(modifier = Modifier.width(4.dp))
                      Icon(Icons.AutoMirrored.Outlined.ArrowForward, contentDescription = null, modifier = Modifier.size(16.dp))
                    }
                  }
                }
              }
            }
          }
        }
      }
    }
  }
}

@Composable
private fun SlotContentRenderer(
  slot: ReadingSlot?,
  numeralStyle: NumeralStyle,
  playingVoiceElementId: String?,
  onVoiceElementClick: (com.example.core.model.CanvasElement) -> Unit,
  useCurl: Boolean = false,
  dragNorm: Float = 0f,
  showRestCues: Boolean = false,
  canFlipForward: Boolean = false,
  canFlipBackward: Boolean = false,
) {
  when (slot) {
    is ReadingSlot.FrontCover -> {
      BoxWithConstraints(
        modifier = Modifier.fillMaxSize().widthIn(max = 560.dp),
        contentAlignment = Alignment.Center,
      ) {
        val fitByHeight = maxHeight > 0.dp && (maxWidth / maxHeight) > 0.72f
        Box(modifier = Modifier.aspectRatio(0.72f, matchHeightConstraintsFirst = fitByHeight)) {
          BookCoverArt(
            diary = slot.diary,
            pageCount = slot.totalPages,
            numeralStyle = numeralStyle,
            isBack = false,
            modifier = Modifier.fillMaxSize(),
          )
          ReadingPageCurlOverlay(
            useCurl = useCurl,
            dragNorm = dragNorm,
            showRestCues = showRestCues,
            canFlipForward = canFlipForward,
            canFlipBackward = canFlipBackward,
            cornerShape = RoundedCornerShape(topStart = 4.dp, bottomStart = 4.dp, topEnd = 12.dp, bottomEnd = 12.dp),
            modifier = Modifier.matchParentSize(),
          )
        }
      }
    }
    is ReadingSlot.BackCover -> {
      BoxWithConstraints(
        modifier = Modifier.fillMaxSize().widthIn(max = 560.dp),
        contentAlignment = Alignment.Center,
      ) {
        val fitByHeight = maxHeight > 0.dp && (maxWidth / maxHeight) > 0.72f
        Box(modifier = Modifier.aspectRatio(0.72f, matchHeightConstraintsFirst = fitByHeight)) {
          BookCoverArt(
            diary = slot.diary,
            pageCount = slot.totalPages,
            numeralStyle = numeralStyle,
            isBack = true,
            modifier = Modifier.fillMaxSize(),
          )
          ReadingPageCurlOverlay(
            useCurl = useCurl,
            dragNorm = dragNorm,
            showRestCues = showRestCues,
            canFlipForward = canFlipForward,
            canFlipBackward = canFlipBackward,
            cornerShape = RoundedCornerShape(topStart = 4.dp, bottomStart = 4.dp, topEnd = 12.dp, bottomEnd = 12.dp),
            modifier = Modifier.matchParentSize(),
          )
        }
      }
    }
    is ReadingSlot.SinglePage -> {
      BoxWithConstraints(
        modifier = Modifier.fillMaxSize().widthIn(max = 560.dp).padding(end = 6.dp, bottom = 6.dp),
        contentAlignment = Alignment.Center,
      ) {
        val fitByHeight = maxHeight > 0.dp && (maxWidth / maxHeight) > 0.72f
        Box(modifier = Modifier.aspectRatio(0.72f, matchHeightConstraintsFirst = fitByHeight)) {
          // Underlying stacked parchment sheets strictly matching the exact 0.72f page bounds
          Box(
            modifier =
              Modifier
                .matchParentSize()
                .graphicsLayer {
                  translationX = 5.dp.toPx()
                  translationY = 5.dp.toPx()
                }
                .shadow(10.dp, RoundedCornerShape(10.dp))
                .clip(RoundedCornerShape(10.dp))
                .background(Color(0xFFD6C4A6))
                .border(0.8.dp, SankalanTokens.Leather.copy(alpha = 0.35f), RoundedCornerShape(10.dp))
          )
          Box(
            modifier =
              Modifier
                .matchParentSize()
                .graphicsLayer {
                  translationX = 2.5.dp.toPx()
                  translationY = 2.5.dp.toPx()
                }
                .clip(RoundedCornerShape(10.dp))
                .background(Color(0xFFE7DAC2))
                .border(0.8.dp, SankalanTokens.Leather.copy(alpha = 0.25f), RoundedCornerShape(10.dp))
          )
          ParchmentPageSurface(
            page = slot.page,
            numeralStyle = numeralStyle,
            playingVoiceElementId = playingVoiceElementId,
            onVoiceElementClick = onVoiceElementClick,
            modifier = Modifier.fillMaxSize(),
          )
          ReadingPageCurlOverlay(
            useCurl = useCurl,
            dragNorm = dragNorm,
            showRestCues = showRestCues,
            canFlipForward = canFlipForward,
            canFlipBackward = canFlipBackward,
            cornerShape = RoundedCornerShape(10.dp),
            modifier = Modifier.matchParentSize(),
          )
        }
      }
    }
    is ReadingSlot.SpreadPages -> {
      BoxWithConstraints(
        modifier = Modifier.fillMaxSize(),
        contentAlignment = Alignment.Center,
      ) {
        val fitByHeight = maxHeight > 0.dp && (maxWidth / maxHeight) > 1.48f
        Box(
          modifier =
            Modifier
              .aspectRatio(1.48f, matchHeightConstraintsFirst = fitByHeight)
              .shadow(12.dp, RoundedCornerShape(14.dp))
              .clip(RoundedCornerShape(14.dp))
              .background(
                Brush.verticalGradient(
                  colors = listOf(SankalanTokens.Walnut700, SankalanTokens.Walnut900)
                )
              )
              .border(1.5.dp, SankalanTokens.AntiqueGold.copy(alpha = 0.72f), RoundedCornerShape(14.dp))
              .padding(horizontal = 8.dp, vertical = 7.dp),
        ) {
          Row(
            modifier = Modifier.fillMaxSize(),
            verticalAlignment = Alignment.CenterVertically,
          ) {
            // Left fore-edge stacked page layers
            ReaderForeEdgeStack(isLeft = true)

            Box(
              modifier =
                Modifier
                  .weight(1f)
                  .fillMaxHeight()
                  .clip(RoundedCornerShape(topStart = 4.dp, bottomStart = 4.dp)),
              contentAlignment = Alignment.Center,
            ) {
              ParchmentPageSurface(
                page = slot.leftPage,
                numeralStyle = numeralStyle,
                playingVoiceElementId = playingVoiceElementId,
                onVoiceElementClick = onVoiceElementClick,
              )
            }

            // Realistic 3D Center Book Spine Valley + Gold Stitched Binding Cord
            Box(
              modifier =
                Modifier
                  .width(12.dp)
                  .fillMaxHeight()
                  .background(
                    Brush.horizontalGradient(
                      colors =
                        listOf(
                          SankalanTokens.PaperShadow.copy(alpha = 0.85f),
                          Color(0xFF4A372B),
                          Color(0xFF281B14),
                          Color(0xFF4A372B),
                          SankalanTokens.PaperShadow.copy(alpha = 0.85f),
                        )
                    )
                  ),
            ) {
              Canvas(modifier = Modifier.fillMaxSize()) {
                val cx = size.width * 0.5f
                var y = 16.dp.toPx()
                val step = 20.dp.toPx()
                while (y < size.height - 16.dp.toPx()) {
                  drawLine(
                    color = SankalanTokens.GoldHighlight.copy(alpha = 0.78f),
                    start = Offset(cx, y),
                    end = Offset(cx, y + 7.dp.toPx()),
                    strokeWidth = 1.4.dp.toPx(),
                  )
                  y += step
                }
              }
            }

            Box(
              modifier =
                Modifier
                  .weight(1f)
                  .fillMaxHeight()
                  .clip(RoundedCornerShape(topEnd = 4.dp, bottomEnd = 4.dp)),
              contentAlignment = Alignment.Center,
            ) {
              ParchmentPageSurface(
                page = slot.rightPage,
                numeralStyle = numeralStyle,
                playingVoiceElementId = playingVoiceElementId,
                onVoiceElementClick = onVoiceElementClick,
              )
            }

            // Right fore-edge stacked page layers
            ReaderForeEdgeStack(isLeft = false)
          }

          ReadingPageCurlOverlay(
            useCurl = useCurl,
            dragNorm = dragNorm,
            showRestCues = showRestCues,
            canFlipForward = canFlipForward,
            canFlipBackward = canFlipBackward,
            cornerShape = RoundedCornerShape(10.dp),
            modifier = Modifier.matchParentSize(),
          )
        }
      }
    }
    null -> Unit
  }
}

@Composable
private fun ReadingPageCurlOverlay(
  useCurl: Boolean,
  dragNorm: Float,
  showRestCues: Boolean,
  canFlipForward: Boolean,
  canFlipBackward: Boolean,
  cornerShape: RoundedCornerShape,
  modifier: Modifier = Modifier,
) {
  val absCurl = abs(dragNorm).coerceIn(0f, 1f)
  Box(modifier = modifier.clip(cornerShape)) {
    if (useCurl && absCurl > 0.02f) {
      Canvas(modifier = Modifier.fillMaxSize()) {
        val curlsFromRight = dragNorm < 0f
        val curlX =
          if (curlsFromRight) size.width * (1f - absCurl * 0.55f)
          else size.width * (absCurl * 0.55f)
        val bandW = 48.dp.toPx() * (0.45f + absCurl * 0.55f)

        drawRect(
          brush =
            Brush.horizontalGradient(
              colors =
                listOf(
                  Color.Transparent,
                  SankalanTokens.Cream.copy(alpha = 0.55f * absCurl),
                  SankalanTokens.PaperShadow.copy(alpha = 0.72f * absCurl),
                  Color.Black.copy(alpha = 0.30f * absCurl),
                  Color.Transparent,
                ),
              startX = (curlX - bandW).coerceAtLeast(0f),
              endX = (curlX + bandW).coerceAtMost(size.width),
            ),
          topLeft = Offset.Zero,
          size = size,
        )
      }
    }

    if (showRestCues) {
      Canvas(modifier = Modifier.fillMaxSize()) {
        val cornerSize = 22.dp.toPx()
        if (canFlipForward) {
          val brShadow =
            Path().apply {
              moveTo(size.width - cornerSize - 3.dp.toPx(), size.height)
              lineTo(size.width, size.height - cornerSize - 3.dp.toPx())
              lineTo(size.width, size.height)
              close()
            }
          drawPath(brShadow, color = Color.Black.copy(alpha = 0.22f))
          val brFold =
            Path().apply {
              moveTo(size.width - cornerSize, size.height)
              lineTo(size.width - cornerSize * 0.24f, size.height - cornerSize * 0.24f)
              lineTo(size.width, size.height - cornerSize)
              close()
            }
          drawPath(brFold, color = SankalanTokens.AntiqueGold.copy(alpha = 0.88f))
        }
        if (canFlipBackward) {
          val blShadow =
            Path().apply {
              moveTo(0f, size.height - cornerSize - 3.dp.toPx())
              lineTo(cornerSize + 3.dp.toPx(), size.height)
              lineTo(0f, size.height)
              close()
            }
          drawPath(blShadow, color = Color.Black.copy(alpha = 0.18f))
          val blFold =
            Path().apply {
              moveTo(0f, size.height - cornerSize)
              lineTo(cornerSize * 0.24f, size.height - cornerSize * 0.24f)
              lineTo(cornerSize, size.height)
              close()
            }
          drawPath(blFold, color = SankalanTokens.AntiqueGold.copy(alpha = 0.74f))
        }
      }
    }
  }
}

@Composable
private fun ReaderForeEdgeStack(isLeft: Boolean) {
  Row(modifier = Modifier.fillMaxHeight().padding(vertical = 2.dp)) {
    val layers =
      if (isLeft) listOf(SankalanTokens.PaperShadow, Color(0xFFDDCBB2), SankalanTokens.Paper)
      else listOf(SankalanTokens.Paper, Color(0xFFDDCBB2), SankalanTokens.PaperShadow)
    layers.forEach { layerColor ->
      Box(
        modifier =
          Modifier
            .width(1.6.dp)
            .fillMaxHeight()
            .background(layerColor)
      )
    }
  }
}

@Composable
private fun formatSlotLabel(slot: ReadingSlot?, numeralStyle: NumeralStyle): String {
  val strings = LocalStrings.current
  return when (slot) {
    is ReadingSlot.FrontCover -> strings.frontCoverTag
    is ReadingSlot.BackCover -> strings.backCoverTag
    is ReadingSlot.SinglePage ->
      "${strings.pageNumberPrefix} ${formatNumber(slot.pageIndex + 1, numeralStyle)} / ${formatNumber(slot.totalPages, numeralStyle)}"
    is ReadingSlot.SpreadPages ->
      "${strings.spreadLabel} ${formatNumber(slot.leftIndex + 1, numeralStyle)}–${formatNumber(slot.rightIndex + 1, numeralStyle)} / ${formatNumber(slot.totalPages, numeralStyle)}"
    null -> ""
  }
}
