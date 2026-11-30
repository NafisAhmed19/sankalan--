package com.example

import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.example.core.data.DiaryRepository
import com.example.core.data.local.SankalanDatabase
import com.example.core.model.CanvasElement
import com.example.core.model.CoverStyle
import com.example.core.model.Diary
import com.example.core.model.DiaryCover
import com.example.core.model.DiaryInvariants
import com.example.core.model.Page
import com.example.core.model.SaveStatus
import com.example.core.model.SpineStyle
import com.example.core.model.Visibility
import java.io.File
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class DiaryInvariantsAndRepoTest {

  private lateinit var context: Context
  private lateinit var database: SankalanDatabase
  private lateinit var repository: DiaryRepository

  @Before
  fun setUp() {
    context = ApplicationProvider.getApplicationContext()
    context.getSharedPreferences("sankalan_seed_prefs", Context.MODE_PRIVATE).edit().clear().commit()
    database =
      Room.inMemoryDatabaseBuilder(context, SankalanDatabase::class.java)
        .allowMainThreadQueries()
        .build()
    repository = DiaryRepository(context = context, dao = database.diaryDao())
  }

  @After
  fun tearDown() {
    database.close()
  }

  @Test
  fun `page count invariants enforce 5 to 200 bounds`() {
    assertFalse(DiaryInvariants.canDeletePages(currentActiveCount = 5))
    assertTrue(DiaryInvariants.canDeletePages(currentActiveCount = 6))
    assertTrue(DiaryInvariants.canAddPages(currentActiveCount = 199))
    assertFalse(DiaryInvariants.canAddPages(currentActiveCount = 200))
    assertEquals(5, DiaryInvariants.validateInitialPageCount(2))
    assertEquals(12, DiaryInvariants.validateInitialPageCount(12))
    assertEquals(200, DiaryInvariants.validateInitialPageCount(250))
  }

  @Test
  fun `validateDiaryPages rejects duplicate order or orphan pageIds`() {
    val pages =
      (0 until 5).map { idx ->
        Page(id = "p-$idx", diaryId = "d-1", order = idx)
      }
    val validDiary = Diary(id = "d-1", title = "Valid", pageIds = pages.map { it.id })
    assertTrue(DiaryInvariants.validateDiaryPages(validDiary, pages).isSuccess)

    val duplicateOrder = pages.toMutableList().apply { this[4] = this[4].copy(order = 0) }
    assertTrue(DiaryInvariants.validateDiaryPages(validDiary, duplicateOrder).isFailure)

    val mismatchedDiary = validDiary.copy(pageIds = listOf("p-0", "p-1", "p-2", "p-3", "missing"))
    assertTrue(DiaryInvariants.validateDiaryPages(mismatchedDiary, pages).isFailure)
  }

  @Test
  fun `normalizeForSearch unifies Bangla NFC forms and trims English case`() {
    // Decomposed ড + ় vs precomposed ড় (U+09DC)
    val decomposed = "\u09A1\u09BC\u09BE\u09AF\u09BC\u09C7\u09B0\u09BF"
    val precomposed = "\u09DC\u09BE\u09DF\u09C7\u09B0\u09BF"
    assertEquals(
      DiaryRepository.normalizeForSearch(precomposed),
      DiaryRepository.normalizeForSearch(decomposed),
    )
    assertEquals("autumn journal", DiaryRepository.normalizeForSearch("  Autumn JOURNAL "))
  }

  @Test
  fun `demo diary seeds 6 pages once and creates new journals with min 5 pages`() = runBlocking {
    repository.seedDemoDiaryIfFirstLaunch()
    repository.seedDemoDiaryIfFirstLaunch() // Should be idempotent

    val afterSeed = repository.allDiariesFlow.first()
    assertEquals(1, afterSeed.size)
    val demo = afterSeed.first()
    assertTrue(demo.diary.isDemo)
    assertEquals(Visibility.PRIVATE, demo.diary.visibility)
    assertEquals(6, demo.pages.size)
    assertTrue(DiaryInvariants.validateDiaryPages(demo.diary, demo.pages).isSuccess)

    // Create new diary requesting <5 pages; repository coerces to 5 active pages
    val createResult =
      repository.createDiary(
        title = "রাতের কাব্য",
        description = "Short poems",
        cover =
          DiaryCover(
            style = CoverStyle.ARTISTIC,
            colorHex = "#4E5E48",
            accentHex = "#F4EBDD",
            spineStyle = SpineStyle.STITCHED_CLOTH,
          ),
        initialPageCount = 3,
      )
    assertTrue(createResult.isSuccess)
    assertEquals(SaveStatus.Saved, repository.saveStatus.value)

    val all = repository.allDiariesFlow.first()
    assertEquals(2, all.size)
    val created = all.first { it.diary.id == createResult.getOrThrow() }
    assertEquals(5, created.pages.size)
    assertTrue(DiaryInvariants.validateDiaryPages(created.diary, created.pages).isSuccess)

    // Add dated page and verify dated query
    val datedRes =
      repository.addDatedPage(
        diaryId = created.diary.id,
        dateIso = "2026-11-15",
        title = "শীতের আগমন",
        bodyText = "প্রথম কুয়াশা",
      )
    assertTrue(datedRes.isSuccess)
    val datedPages = repository.allDatedPagesFlow.first()
    assertTrue(datedPages.any { it.dateIso == "2026-11-15" && it.title == "শীতের আগমন" })

    // Archive and restore
    repository.setArchived(created.diary.id, true)
    assertTrue(repository.allDiariesFlow.first().first { it.diary.id == created.diary.id }.diary.archived)
    repository.setArchived(created.diary.id, false)
    assertFalse(repository.allDiariesFlow.first().first { it.diary.id == created.diary.id }.diary.archived)
  }

  @Test
  fun `backup conflict inspection and safe restore preserve existing diaries by default and replace only on explicit choice`() = runBlocking {
    val defaultCover = DiaryCover(colorHex = "#593B2B", accentHex = "#B08A4F", monogram = "ৎ")
    val firstId = repository.createDiary(title = "Original Journal", description = null, cover = defaultCover, initialPageCount = 5).getOrThrow()
    val otherId = repository.createDiary(title = "Untouched Journal", description = null, cover = defaultCover, initialPageCount = 5).getOrThrow()
    val snapshot = repository.getAllDiariesOnce()
    val originalBundle = snapshot.first { it.diary.id == firstId }

    // Mutate existing diary locally after backup was taken
    repository.renameDiary(firstId, "Original Journal (Edited Locally)", null)
    val modifiedBackupBundle =
      originalBundle.copy(
        diary = originalBundle.diary.copy(title = "Original Journal"),
      )

    val report = repository.inspectBackupConflicts(listOf(modifiedBackupBundle))
    assertTrue(report.hasAnyConflict)
    assertEquals(1, report.totalDiariesInBackup)
    assertEquals(listOf("Original Journal (Edited Locally)"), report.conflictingDiaryTitles)

    // Default KEEP_BOTH_AS_NEW_COPIES keeps the edited original intact and adds a "(Restored)" copy with new IDs
    val keepBothRes =
      repository.restoreDiariesFromBackup(
        listOf(modifiedBackupBundle),
        conflictResolution = com.example.core.data.BackupConflictResolution.KEEP_BOTH_AS_NEW_COPIES,
      )
    assertTrue(keepBothRes.isSuccess)
    assertEquals(1, keepBothRes.getOrThrow())

    val afterKeepBoth = repository.getAllDiariesOnce()
    assertEquals(3, afterKeepBoth.size)
    assertTrue(afterKeepBoth.any { it.diary.id == firstId && it.diary.title == "Original Journal (Edited Locally)" })
    val copied = afterKeepBoth.first { it.diary.title == "Original Journal (Restored)" }
    assertTrue(copied.diary.id != firstId)
    val originalPageIds = afterKeepBoth.first { it.diary.id == firstId }.pages.map { it.id }.toSet()
    assertTrue(copied.pages.none { it.id in originalPageIds })
    assertTrue(DiaryInvariants.validateDiaryPages(copied.diary, copied.pages).isSuccess)

    // Explicit REPLACE_EXISTING updates the colliding diary cleanly without touching unrelated diaries
    val replaceRes =
      repository.restoreDiariesFromBackup(
        listOf(modifiedBackupBundle),
        conflictResolution = com.example.core.data.BackupConflictResolution.REPLACE_EXISTING,
      )
    assertTrue(replaceRes.isSuccess)
    val afterReplace = repository.getAllDiariesOnce()
    assertEquals(3, afterReplace.size)
    assertEquals("Original Journal", afterReplace.first { it.diary.id == firstId }.diary.title)
    assertEquals("Untouched Journal", afterReplace.first { it.diary.id == otherId }.diary.title)
  }

  @Test
  fun `stage 4 reference-counted media GC deletes orphans cleanly while protecting duplicate copies, trash, undo, and user stickers`() = runBlocking {
    val voiceDir = File(context.filesDir, "voice_notes").apply { mkdirs() }
    val photoDir = File(context.filesDir, "diary_media").apply { mkdirs() }
    val stickerDir = File(context.filesDir, "user_assets").apply { mkdirs() }

    val voiceFile = File(voiceDir, "voice_test_1.m4a").apply { writeText("VOICE") }
    val photoFile = File(photoDir, "img_test_1.jpg").apply { writeText("PHOTO") }
    val sharedPhotoFile = File(photoDir, "img_shared.jpg").apply { writeText("SHARED_PHOTO") }
    val userStickerFile = File(stickerDir, "sticker_test.png").apply { writeText("STICKER") }
    val oldOrphanFile =
      File(photoDir, "stale_orphan.jpg").apply {
        writeText("OLD_ORPHAN")
        setLastModified(System.currentTimeMillis() - 10L * 60L * 1000L)
      }

    val cover = DiaryCover(colorHex = "#593B2B", accentHex = "#B08A4F", monogram = "ৎ")
    val diaryId = repository.createDiary("Media Test", null, cover, 6).getOrThrow()
    val bundle = repository.getAllDiariesOnce().first { it.diary.id == diaryId }
    val page0 = bundle.pages[0]
    val page1 = bundle.pages[1]

    // Attach voice + photo + user sticker on page0, and sharedPhoto on page1
    val updatedPage0 =
      page0.copy(
        elements =
          listOf(
            CanvasElement(id = "v1", type = "voice", blobRef = voiceFile.absolutePath),
            CanvasElement(id = "p1", type = "image", blobRef = photoFile.absolutePath),
            CanvasElement(id = "s1", type = "sticker", blobRef = userStickerFile.absolutePath),
          )
      )
    val updatedPage1 =
      page1.copy(
        elements = listOf(CanvasElement(id = "p-shared", type = "image", blobRef = sharedPhotoFile.absolutePath))
      )
    assertTrue(repository.savePageChanges(diaryId, updatedPage0).isSuccess)
    assertTrue(repository.savePageChanges(diaryId, updatedPage1).isSuccess)

    // 1. Live editor save with pruneRemovedMedia = false keeps removed file on disk for Undo/Redo
    assertTrue(
      repository.savePageChanges(
        diaryId = diaryId,
        updatedPage = updatedPage0.copy(elements = updatedPage0.elements.filterNot { it.id == "p1" }),
        pruneRemovedMedia = false,
      ).isSuccess
    )
    assertTrue("Photo must stay on disk during live edit for Undo", photoFile.exists())

    // 2. Finalizing save with pruneRemovedMedia = true + session candidate set deletes removed photo, keeps voice & sticker
    assertTrue(
      repository.savePageChanges(
        diaryId = diaryId,
        updatedPage = updatedPage0.copy(elements = updatedPage0.elements.filterNot { it.id == "p1" }),
        pruneRemovedMedia = true,
        extraCandidateMediaPaths = setOf(photoFile.absolutePath),
      ).isSuccess
    )
    assertFalse("Removed photo must be deleted on final save", photoFile.exists())
    assertTrue(voiceFile.exists())
    assertTrue(userStickerFile.exists())

    // 2b. Direct single-shot save with pruneRemovedMedia = true diffs DB previous vs next without extraCandidateMediaPaths
    val directPhotoFile = File(photoDir, "img_direct_remove.jpg").apply { writeText("DIRECT_PHOTO") }
    val withDirectPhoto =
      updatedPage0.copy(
        elements =
          updatedPage0.elements.filterNot { it.id == "p1" } +
            CanvasElement(id = "p-direct", type = "image", blobRef = directPhotoFile.absolutePath),
      )
    assertTrue(repository.savePageChanges(diaryId, withDirectPhoto, pruneRemovedMedia = true).isSuccess)
    assertTrue(directPhotoFile.exists())
    assertTrue(
      repository.savePageChanges(
        diaryId = diaryId,
        updatedPage = withDirectPhoto.copy(elements = withDirectPhoto.elements.filterNot { it.id == "p-direct" }),
        pruneRemovedMedia = true,
      ).isSuccess
    )
    assertFalse("Direct single-shot save must delete newly removed photo immediately", directPhotoFile.exists())

    // 3. Soft-delete preserves voiceFile until permanent deletion
    assertTrue(repository.softDeletePage(diaryId, page0.id).isSuccess)
    assertTrue("Soft-deleted trash page must keep voice note intact", voiceFile.exists())

    // Permanently deleting page0 removes voiceFile, but never deletes user_assets sticker
    assertTrue(repository.permanentlyDeletePage(page0.id).isSuccess)
    assertFalse("Permanently deleted page must remove unreferenced voice file", voiceFile.exists())
    assertTrue("Reusable user_assets sticker must never be deleted by page GC", userStickerFile.exists())

    // 4. Duplicate diary shares sharedPhotoFile; deleting one diary preserves it, deleting both removes it
    val copyId = repository.duplicateDiary(diaryId).getOrThrow()
    assertTrue(repository.deleteDiary(diaryId).isSuccess)
    assertTrue("Deleting original diary must keep shared media referenced by duplicate", sharedPhotoFile.exists())

    assertTrue(repository.deleteDiary(copyId).isSuccess)
    assertFalse("Deleting last diary referencing shared media must delete file", sharedPhotoFile.exists())

    // 5. Startup orphan sweep removes stale unreferenced files (>5 min old)
    val sweptCount = repository.sweepOrphanedMediaFiles()
    assertTrue(sweptCount >= 1)
    assertFalse("Stale orphan file must be swept", oldOrphanFile.exists())
    assertTrue("user_assets sticker must remain untouched by sweep", userStickerFile.exists())
  }
}
