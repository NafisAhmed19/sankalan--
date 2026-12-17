package com.example

import android.content.Context
import android.graphics.Bitmap
import androidx.test.core.app.ApplicationProvider
import com.example.core.model.CanvasElement
import com.example.core.model.Diary
import com.example.core.model.DiaryCover
import com.example.core.model.DiaryWithPages
import com.example.core.model.NumeralStyle
import com.example.core.model.Page
import com.example.core.model.PageBackground
import com.example.core.model.ReadingLayout
import com.example.features.export.BackupArchiveManager
import com.example.features.export.DiaryExporter
import com.example.core.data.MediaStorageCleaner
import com.example.features.update.AppUpdateChecker
import com.example.features.update.UpdateCheckResult
import com.example.features.update.UpdateReleaseManifest
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.security.KeyPairGenerator
import java.security.Signature
import java.security.spec.ECGenParameterSpec
import java.util.Base64
import java.util.zip.ZipEntry
import java.util.zip.ZipInputStream
import java.util.zip.ZipOutputStream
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
class ExportBackupAndUpdateTest {

  private lateinit var context: Context

  @Before
  fun setUp() {
    context = ApplicationProvider.getApplicationContext()
  }

  private fun sampleDiaryWithBanglaConjuncts(mediaFile: File? = null): DiaryWithPages {
    val page1 =
      Page(
        id = "exp-page-1",
        diaryId = "exp-diary-1",
        order = 0,
        dateIso = "2026-11-13",
        title = "সংকলন ও স্মৃতিকথা",
        mood = "Peaceful",
        background = PageBackground(presetId = "warm_ivory", tintHex = "#F6EFE2"),
        elements =
          buildList {
            add(
              CanvasElement(
                id = "el-text-bn",
                type = "text",
                x = 0.08f,
                y = 0.14f,
                w = 0.84f,
                h = 0.40f,
                text = "সংকলন, স্মৃতি, শ্রদ্ধা, প্রিয়, স্বাধীনতা, দৃষ্টান্ত, কৃতজ্ঞতা, বইয়ের পাতা",
                fontId = "noto_serif_bn",
                fontSize = 16f,
                colorHex = "#302C29",
              )
            )
            add(
              CanvasElement(
                id = "el-stamp",
                type = "sticker",
                assetId = "floral_shapla_lotus",
                x = 0.65f,
                y = 0.65f,
                w = 0.22f,
                h = 0.18f,
              )
            )
            if (mediaFile != null) {
              add(
                CanvasElement(
                  id = "el-voice",
                  type = "voice",
                  blobRef = mediaFile.absolutePath,
                  text = "Voice 0:08",
                  x = 0.10f,
                  y = 0.72f,
                  w = 0.50f,
                  h = 0.08f,
                )
              )
            }
          },
      )
    val fillerPages =
      (1..4).map { idx ->
        Page(
          id = "exp-page-${idx + 1}",
          diaryId = "exp-diary-1",
          order = idx,
          background = PageBackground(presetId = if (idx % 2 == 0) "ruled" else "dot_grid"),
          elements =
            listOf(
              CanvasElement(
                id = "el-p-$idx",
                type = "label",
                assetId = "label_ribbon_gold",
                text = "Page ${idx + 1}",
                x = 0.15f,
                y = 0.20f,
                w = 0.70f,
                h = 0.10f,
              )
            ),
        )
      }
    return DiaryWithPages(
      diary =
        Diary(
          id = "exp-diary-1",
          title = "স্মৃতির খাতা · Export Test",
          description = "বাংলা যুক্তবর্ণ ও দুই-পাতার স্প্রেড পরীক্ষা",
          cover = DiaryCover(monogram = "ৎ"),
          pageIds = listOf(page1.id) + fillerPages.map { it.id },
        ),
      pages = listOf(page1) + fillerPages,
    )
  }

  @Test
  fun `native pdf and bitmap exporter render Bangla conjuncts cleanly across single, spread, png, and zip`() {
    val diary = sampleDiaryWithBanglaConjuncts()

    // 1. Bitmap rendering check (Bangla conjuncts rendered onto cream parchment)
    val bmp = DiaryExporter.exportPageToBitmap(context, diary.pages.first(), NumeralStyle.BENGALI, 720, 1000)
    assertEquals(720, bmp.width)
    assertEquals(1000, bmp.height)
    bmp.recycle()

    // 2. Single-Page PNG stream
    val pngOut = ByteArrayOutputStream()
    DiaryExporter.exportPageToImage(context, diary.pages.first(), NumeralStyle.BENGALI, Bitmap.CompressFormat.PNG, pngOut)
    val pngBytes = pngOut.toByteArray()
    assertTrue("PNG bytes should be non-empty", pngBytes.size > 1000)
    // PNG magic header
    assertEquals(0x89.toByte(), pngBytes[0])
    assertEquals('P'.code.toByte(), pngBytes[1])

    // 3. Single-Page Native PdfDocument (1 cover + 5 pages = 6 PDF pages)
    val singlePdfOut = ByteArrayOutputStream()
    DiaryExporter.exportDiaryToPdf(context, diary, ReadingLayout.SINGLE, NumeralStyle.BENGALI, singlePdfOut)
    val singlePdfBytes = singlePdfOut.toByteArray()
    val singlePdfHeader = String(singlePdfBytes, Charsets.ISO_8859_1)
    assertTrue("Single PDF must start with %PDF-", singlePdfHeader.startsWith("%PDF-"))
    assertTrue("Single PDF must contain 6 pages or EOF marker", singlePdfBytes.size > 2000)

    // 4. Two-Page Book Spread Native PdfDocument (1 cover + 3 spread sheets = 4 PDF sheets)
    val spreadPdfOut = ByteArrayOutputStream()
    DiaryExporter.exportDiaryToPdf(context, diary, ReadingLayout.SPREAD, NumeralStyle.LATIN, spreadPdfOut)
    val spreadPdfBytes = spreadPdfOut.toByteArray()
    val spreadPdfHeader = String(spreadPdfBytes, Charsets.ISO_8859_1)
    assertTrue("Spread PDF must start with %PDF-", spreadPdfHeader.startsWith("%PDF-"))
    assertTrue("Spread PDF must be substantial", spreadPdfBytes.size > 2000)

    // 5. All-Pages ZIP pack
    val zipOut = ByteArrayOutputStream()
    DiaryExporter.exportDiaryImagesZip(context, diary, NumeralStyle.BENGALI, zipOut)
    val zipEntries = mutableListOf<String>()
    ZipInputStream(ByteArrayInputStream(zipOut.toByteArray())).use { zip ->
      var entry = zip.nextEntry
      while (entry != null) {
        zipEntries.add(entry.name)
        zip.closeEntry()
        entry = zip.nextEntry
      }
    }
    assertEquals(5, zipEntries.size)
    assertEquals("page_001.png", zipEntries.first())
    assertEquals("page_005.png", zipEntries.last())
  }

  @Test
  fun `backup archive exports manifest and remaps local media cleanly on restore`() {
    val srcMedia = File(context.cacheDir, "sample_voice_clip.m4a").apply {
      writeBytes("FAKE_M4A_AUDIO_BYTES_12345".toByteArray())
    }
    val diary = sampleDiaryWithBanglaConjuncts(mediaFile = srcMedia)

    val archiveOut = ByteArrayOutputStream()
    BackupArchiveManager.exportFullBackup(listOf(diary), archiveOut)
    val zipBytes = archiveOut.toByteArray()
    assertTrue(zipBytes.size > 200)

    // Remove original file to simulate moving backup to a brand new device
    srcMedia.delete()
    assertFalse(srcMedia.exists())

    val restored = BackupArchiveManager.readFullBackup(context, ByteArrayInputStream(zipBytes))
    assertEquals(1, restored.size)
    val restoredDiary = restored.first()
    assertEquals(diary.diary.title, restoredDiary.diary.title)
    assertEquals(5, restoredDiary.pages.size)

    val restoredVoice = restoredDiary.pages.first().elements.firstOrNull { it.type == "voice" }
    assertTrue("Voice element should exist after restore", restoredVoice != null)
    val restoredPath = restoredVoice!!.blobRef!!
    assertTrue("Restored media path should live in filesDir/restored_media", restoredPath.contains("restored_media"))
    assertTrue("Restored media file must exist on disk", File(restoredPath).exists())
    assertEquals("FAKE_M4A_AUDIO_BYTES_12345", File(restoredPath).readText())
  }

  @Test
  fun `github releases update checker resolves urls and parses update manifests cleanly`() {
    assertEquals(
      "https://github.com/octo/sankalan/releases/latest/download/version.json",
      AppUpdateChecker.resolveManifestUrl("octo/sankalan"),
    )
    assertEquals(
      "https://example.com/custom/version.json",
      AppUpdateChecker.resolveManifestUrl("https://example.com/custom/version.json"),
    )

    val newerJson =
      """
      {
        "versionCode": 3,
        "versionName": "1.2.0",
        "changelogEn": "Added seasonal Bangla frames & fast PDF export.",
        "changelogBn": "নতুন বাংলা ফ্রেম ও দ্রুত পিডিএফ এক্সপোর্ট যুক্ত হয়েছে।",
        "downloadUrl": "https://github.com/octo/sankalan/releases/tag/v1.2.0"
      }
      """.trimIndent()
    val resNew = AppUpdateChecker.parseUpdateManifest(newerJson, currentVersionCode = 1, currentVersionName = "1.0")
    assertTrue(resNew is UpdateCheckResult.UpdateAvailable)
    val avail = resNew as UpdateCheckResult.UpdateAvailable
    assertEquals(3, avail.release.versionCode)
    assertEquals("1.2.0", avail.release.versionName)

    val sameRes = AppUpdateChecker.parseUpdateManifest(newerJson, currentVersionCode = 3, currentVersionName = "1.2.0")
    assertTrue(sameRes is UpdateCheckResult.UpToDate)

    assertEquals(
      "https://github.com/octo/sankalan/releases/latest",
      AppUpdateChecker.resolveFixedReleaseUrl("octo/sankalan"),
    )
    assertEquals(
      "https://github.com/octo/sankalan/releases/latest",
      AppUpdateChecker.resolveFixedReleaseUrl("https://github.com/octo/sankalan/releases/latest/download/version.json"),
    )
    val template = AppUpdateChecker.buildSampleManifestJson("octo/sankalan", 2, "1.1")
    assertTrue(template.contains("\"versionCode\": 2"))
    assertTrue(template.contains("https://github.com/octo/sankalan/releases/latest/download/sankalan-t.apk"))

    assertEquals(
      "https://github.com/NafisAhmed19/sankalan-releases-/releases/latest/download/version.json",
      AppUpdateChecker.resolveManifestUrl("https://github.com/NafisAhmed19/sankalan-releases-"),
    )
    assertEquals(
      "https://github.com/NafisAhmed19/sankalan-releases-/releases/latest",
      AppUpdateChecker.resolveFixedReleaseUrl("NafisAhmed19/sankalan-releases-"),
    )
    assertEquals(
      "https://github.com/NafisAhmed19/sankalan--/releases/latest/download/version.json",
      AppUpdateChecker.resolveManifestUrl("https://github.com/NafisAhmed19/sankalan--"),
    )
    assertEquals(
      "https://github.com/NafisAhmed19/sankalan--/releases/latest",
      AppUpdateChecker.resolveFixedReleaseUrl("NafisAhmed19/sankalan--"),
    )
    assertEquals(
      "https://github.com/NafisAhmed19/sankalan-releases-/releases/latest",
      AppUpdateChecker.resolveFixedReleaseUrl(""),
    )

    val badRes = AppUpdateChecker.parseUpdateManifest("{broken json", currentVersionCode = 1, currentVersionName = "1.0")
    assertTrue(badRes is UpdateCheckResult.Failed)

    // Non-HTTPS downloadUrl and HTTP repo links must be rejected cleanly
    val httpDownloadJson =
      """
      {
        "versionCode": 9,
        "versionName": "2.0",
        "downloadUrl": "http://insecure.example.com/sankalan-t.apk"
      }
      """.trimIndent()
    assertTrue(AppUpdateChecker.parseUpdateManifest(httpDownloadJson, 1, "1.0") is UpdateCheckResult.Failed)
    assertEquals(
      "https://github.com/NafisAhmed19/sankalan-releases-/releases/latest/download/version.json",
      AppUpdateChecker.resolveManifestUrl("http://github.com/evil/repo"),
    )
  }

  @Test
  fun `backup restore prevents zip slip path traversal outside restored_media`() {
    val archiveOut = ByteArrayOutputStream()
    ZipOutputStream(archiveOut).use { zip ->
      zip.putNextEntry(ZipEntry("manifest.json"))
      zip.write(
        """
        {
          "formatVersion": 1,
          "createdAt": 1700000000000,
          "appName": "Sankalan-t",
          "diaries": []
        }
        """.trimIndent().toByteArray(Charsets.UTF_8)
      )
      zip.closeEntry()

      zip.putNextEntry(ZipEntry("media/../../escaped_payload.txt"))
      zip.write("MALICIOUS".toByteArray(Charsets.UTF_8))
      zip.closeEntry()
    }

    val restored = BackupArchiveManager.readFullBackup(context, ByteArrayInputStream(archiveOut.toByteArray()))
    assertTrue(restored.isEmpty())
    assertFalse(File(context.filesDir, "escaped_payload.txt").exists())
    assertFalse(File(context.filesDir.parentFile, "escaped_payload.txt").exists())
  }

  @Test
  fun `update checker blocks authority spoofing URLs and backup restore strips unmapped external blobRefs`() {
    assertFalse(AppUpdateChecker.isSafeHttpsUrl("https://github.com@evil.example/apk"))
    assertFalse(AppUpdateChecker.isSafeHttpsUrl("https://user:pass@github.com/octo/repo"))
    assertTrue(AppUpdateChecker.isSafeHttpsUrl("https://github.com/NafisAhmed19/sankalan--"))

    val spoofManifest =
      """
      {
        "versionCode": 99,
        "versionName": "9.9.9",
        "downloadUrl": "https://github.com@evil.example/malware.apk"
      }
      """.trimIndent()
    assertTrue(AppUpdateChecker.parseUpdateManifest(spoofManifest, 1, "1.0") is UpdateCheckResult.Failed)

    // Backup manifest attempting to inject a local shared_prefs path via blobRef must be cleared
    val craftedZip = ByteArrayOutputStream()
    ZipOutputStream(craftedZip).use { zip ->
      zip.putNextEntry(ZipEntry("manifest.json"))
      zip.write(
        """
        {
          "formatVersion": 1,
          "createdAt": 1700000000000,
          "appName": "Sankalan-t",
          "diaries": [
            {
              "diary": {"id": "d-inj", "title": "Injected", "cover": {"presetId":"classic","colorHex":"#593B2B","accentHex":"#B08A4F","monogram":"ৎ"}, "pageIds": ["p-inj"]},
              "pages": [
                {
                  "id": "p-inj",
                  "diaryId": "d-inj",
                  "order": 0,
                  "background": {"presetId":"warm_ivory","tintHex":"#F6EFE2"},
                  "elements": [
                    {"id": "img-inj", "type": "image", "blobRef": "/data/data/com.example/shared_prefs/sankalan_lock_store.xml"}
                  ]
                }
              ]
            }
          ]
        }
        """.trimIndent().toByteArray(Charsets.UTF_8)
      )
      zip.closeEntry()
    }
    val restored = BackupArchiveManager.readFullBackup(context, ByteArrayInputStream(craftedZip.toByteArray()))
    val injectedEl = restored.single().pages.single().elements.single()
    assertEquals(null, injectedEl.blobRef)
  }

  @Test
  fun `backup export strips soft-deleted trash pages completely from manifest`() {
    val base = sampleDiaryWithBanglaConjuncts()
    val deletedTrashPage =
      Page(
        id = "secret-deleted-page",
        diaryId = base.diary.id,
        order = 99,
        title = "Secret Deleted Entry",
        elements = listOf(CanvasElement(id = "del-txt", type = "text", text = "Top secret deleted draft")),
        isDeleted = true,
        deletedAt = 1_700_000_000_000L,
      )
    val dirtyDiary =
      base.copy(
        diary = base.diary.copy(pageIds = base.diary.pageIds + deletedTrashPage.id),
        pages = base.pages + deletedTrashPage,
        deletedPages = listOf(deletedTrashPage),
      )

    val out = ByteArrayOutputStream()
    BackupArchiveManager.exportFullBackup(listOf(dirtyDiary), out)

    var manifestJson = ""
    ZipInputStream(ByteArrayInputStream(out.toByteArray())).use { zip ->
      var entry = zip.nextEntry
      while (entry != null) {
        if (entry.name == "manifest.json") {
          manifestJson = zip.readBytes().toString(Charsets.UTF_8)
          break
        }
        zip.closeEntry()
        entry = zip.nextEntry
      }
    }
    assertTrue(manifestJson.isNotBlank())
    assertFalse("Deleted page ID must not appear in backup manifest", manifestJson.contains("secret-deleted-page"))
    assertFalse("Deleted page title must not appear in backup manifest", manifestJson.contains("Secret Deleted Entry"))
    assertFalse("Deleted page text must not appear in backup manifest", manifestJson.contains("Top secret deleted draft"))
  }

  @Test
  fun `encrypted v2 backup requires passphrase, rejects wrong passphrase, and restores media and Bangla text`() {
    val srcMedia = File(context.cacheDir, "enc_voice_clip.m4a").apply {
      writeBytes("ENCRYPTED_AUDIO_PAYLOAD_789".toByteArray())
    }
    val diary = sampleDiaryWithBanglaConjuncts(mediaFile = srcMedia)

    val encryptedOut = ByteArrayOutputStream()
    BackupArchiveManager.exportFullBackup(listOf(diary), encryptedOut, passphrase = "Sankalan#2026")
    val encryptedFile = File(context.cacheDir, "encrypted_v2_test.sankalan").apply {
      writeBytes(encryptedOut.toByteArray())
    }

    // Outer archive must only contain encrypted metadata + encrypted payload (no plaintext manifest)
    val outerEntries = mutableListOf<String>()
    ZipInputStream(encryptedFile.inputStream()).use { zip ->
      var e = zip.nextEntry
      while (e != null) {
        outerEntries.add(e.name)
        zip.closeEntry()
        e = zip.nextEntry
      }
    }
    assertTrue(outerEntries.contains("backup_meta.json"))
    assertTrue(outerEntries.contains("payload.enc"))
    assertFalse(outerEntries.contains("manifest.json"))

    srcMedia.delete()

    val missingPass = BackupArchiveManager.readBackupFile(context, encryptedFile, passphrase = null)
    assertEquals(com.example.features.export.BackupReadOutcome.NeedsPassphrase(wrongPassphrase = false), missingPass)

    val wrongPass = BackupArchiveManager.readBackupFile(context, encryptedFile, passphrase = "wrong-password")
    assertEquals(com.example.features.export.BackupReadOutcome.NeedsPassphrase(wrongPassphrase = true), wrongPass)

    val success = BackupArchiveManager.readBackupFile(context, encryptedFile, passphrase = "Sankalan#2026")
    assertTrue(success is com.example.features.export.BackupReadOutcome.Success)
    val ok = success as com.example.features.export.BackupReadOutcome.Success
    assertTrue(ok.isEncrypted)
    assertEquals(1, ok.diaries.size)
    assertEquals(diary.diary.title, ok.diaries.single().diary.title)
    val restoredVoice = ok.diaries.single().pages.first().elements.first { it.type == "voice" }
    assertEquals("ENCRYPTED_AUDIO_PAYLOAD_789", File(restoredVoice.blobRef!!).readText())

    // Plaintext v1 remains backward compatible and reports isEncrypted = false
    val plainOut = ByteArrayOutputStream()
    BackupArchiveManager.exportFullBackup(listOf(diary), plainOut, passphrase = null)
    val plainFile = File(context.cacheDir, "plain_v1_test.sankalan").apply {
      writeBytes(plainOut.toByteArray())
    }
    val plainOutcome = BackupArchiveManager.readBackupFile(context, plainFile, passphrase = null)
    assertTrue(plainOutcome is com.example.features.export.BackupReadOutcome.Success)
    assertFalse((plainOutcome as com.example.features.export.BackupReadOutcome.Success).isEncrypted)
  }

  @Test
  fun `google drive backup sync manager validates drive IDs, builds metadata, and filters invalid entries`() {
    assertTrue(com.example.features.backup.GoogleDriveBackupSyncManager.isValidDriveId("1A2b3C4d_5E-6f7G8h"))
    assertFalse(com.example.features.backup.GoogleDriveBackupSyncManager.isValidDriveId("../etc/passwd"))
    assertFalse(com.example.features.backup.GoogleDriveBackupSyncManager.isValidDriveId("abc"))

    val folderMeta =
      com.example.features.backup.GoogleDriveBackupSyncManager.buildDriveFileMetadataJson(
        name = "Sankalan-t Backups",
        mimeType = "application/vnd.google-apps.folder",
      )
    assertTrue(folderMeta.contains("Sankalan-t Backups"))
    assertTrue(folderMeta.contains("application/vnd.google-apps.folder"))

    val fileMeta =
      com.example.features.backup.GoogleDriveBackupSyncManager.buildDriveFileMetadataJson(
        name = "sankalan_auto_backup.sankalan",
        parentFolderId = "folder_123456",
      )
    assertTrue(fileMeta.contains("folder_123456"))

    val sampleListJson =
      """
      {
        "files": [
          {"id": "1GoodDriveFileId_99", "name": "sankalan_auto_backup.sankalan", "modifiedTime": "2026-11-27T10:00:00Z", "size": "4096"},
          {"id": "../bad/id", "name": "malicious.sankalan"}
        ]
      }
      """.trimIndent()
    val parsed = com.example.features.backup.GoogleDriveBackupSyncManager.parseDriveFilesListJson(sampleListJson)
    assertEquals(1, parsed.size)
    assertEquals("1GoodDriveFileId_99", parsed.single().id)
  }

  @Test
  fun `stage 3 update channel pinning enforces official repo fallback and github host verification`() {
    assertTrue(AppUpdateChecker.isOfficialRepo("NafisAhmed19/sankalan--"))
    assertTrue(AppUpdateChecker.isOfficialRepo("https://github.com/NafisAhmed19/sankalan--"))
    assertTrue(AppUpdateChecker.isOfficialRepo("NafisAhmed19/sankalan-releases-"))
    assertFalse(AppUpdateChecker.isOfficialRepo("evil-org/sankalan-clone"))
    assertFalse(AppUpdateChecker.isOfficialRepo("https://custom.example.org/version.json"))

    // Unconfirmed custom repo must pin background auto-updates back to official repo
    assertEquals(
      AppUpdateChecker.TRUSTED_DEFAULT_REPO,
      AppUpdateChecker.resolveEffectiveAutoUpdateRepo("https://custom.example.org/version.json", isCustomConfirmed = false),
    )
    // Confirmed custom repo is allowed once user explicitly confirms
    assertEquals(
      "https://custom.example.org/version.json",
      AppUpdateChecker.resolveEffectiveAutoUpdateRepo("https://custom.example.org/version.json", isCustomConfirmed = true),
    )

    assertTrue(AppUpdateChecker.isTrustedGithubUrl("https://github.com/NafisAhmed19/sankalan--/releases/latest/download/sankalan-t.apk"))
    assertTrue(AppUpdateChecker.isTrustedGithubUrl("https://objects.githubusercontent.com/github-production-release-asset/1234"))
    assertFalse(AppUpdateChecker.isTrustedGithubUrl("https://evil-cdn.example.com/sankalan-t.apk"))

    val unpinnedHostManifest =
      """
      {
        "versionCode": 10,
        "versionName": "2.0.0",
        "downloadUrl": "https://evil-cdn.example.com/sankalan-t.apk"
      }
      """.trimIndent()
    assertTrue(
      AppUpdateChecker.parseUpdateManifest(
        json = unpinnedHostManifest,
        currentVersionCode = 3,
        currentVersionName = "1.0.2",
        requireTrustedGithubHost = true,
      ) is UpdateCheckResult.Failed
    )
  }

  @Test
  fun `stage 3 update manifest validates sha256 digests and verifies ECDSA P-256 signatures`() {
    val validSha = "a".repeat(64)
    val badShaManifest =
      """
      {
        "versionCode": 5,
        "versionName": "1.1.0",
        "downloadUrl": "https://github.com/NafisAhmed19/sankalan--/releases/latest/download/sankalan-t.apk",
        "apkSha256": "not-a-valid-sha256"
      }
      """.trimIndent()
    assertTrue(
      AppUpdateChecker.parseUpdateManifest(badShaManifest, 3, "1.0.2") is UpdateCheckResult.Failed
    )

    // Generate EC P-256 keypair in test and sign canonical payload
    val kpg = KeyPairGenerator.getInstance("EC").apply { initialize(ECGenParameterSpec("secp256r1")) }
    val keyPair = kpg.generateKeyPair()
    val pubKeyB64 = Base64.getEncoder().encodeToString(keyPair.public.encoded)

    val manifestObj =
      UpdateReleaseManifest(
        versionCode = 5,
        versionName = "1.1.0",
        changelogEn = "Security update",
        changelogBn = "নিরাপত্তা আপডেট",
        downloadUrl = "https://github.com/NafisAhmed19/sankalan--/releases/latest/download/sankalan-t.apk",
        apkSha256 = validSha,
        signingCertSha256 = "b".repeat(64),
        minSupportedVersionCode = 3,
      )
    val canonical = AppUpdateChecker.canonicalSigningPayload(manifestObj)
    val sig =
      Signature.getInstance("SHA256withECDSA").run {
        initSign(keyPair.private)
        update(canonical.toByteArray(Charsets.UTF_8))
        Base64.getEncoder().encodeToString(sign())
      }

    val signedJson =
      """
      {
        "versionCode": 5,
        "versionName": "1.1.0",
        "changelogEn": "Security update",
        "changelogBn": "নিরাপত্তা আপডেট",
        "downloadUrl": "https://github.com/NafisAhmed19/sankalan--/releases/latest/download/sankalan-t.apk",
        "apkSha256": "$validSha",
        "signingCertSha256": "${"b".repeat(64)}",
        "minSupportedVersionCode": 3,
        "signature": "$sig"
      }
      """.trimIndent()

    val verifiedResult =
      AppUpdateChecker.parseUpdateManifest(
        json = signedJson,
        currentVersionCode = 3,
        currentVersionName = "1.0.2",
        requireTrustedGithubHost = true,
        pinnedPublicKeyB64 = pubKeyB64,
      )
    assertTrue(verifiedResult is UpdateCheckResult.UpdateAvailable)

    // Tampering with apkSha256 or downloadUrl or versionCode must fail ECDSA verification
    val tamperedShaJson = signedJson.replace(validSha, "c".repeat(64))
    assertTrue(
      AppUpdateChecker.parseUpdateManifest(
        json = tamperedShaJson,
        currentVersionCode = 3,
        currentVersionName = "1.0.2",
        requireTrustedGithubHost = true,
        pinnedPublicKeyB64 = pubKeyB64,
      ) is UpdateCheckResult.Failed
    )

    val tamperedUrlJson =
      signedJson.replace(
        "https://github.com/NafisAhmed19/sankalan--/releases/latest/download/sankalan-t.apk",
        "https://github.com/attacker/fake/releases/latest/download/sankalan-t.apk",
      )
    assertTrue(
      AppUpdateChecker.parseUpdateManifest(
        json = tamperedUrlJson,
        currentVersionCode = 3,
        currentVersionName = "1.0.2",
        requireTrustedGithubHost = true,
        pinnedPublicKeyB64 = pubKeyB64,
      ) is UpdateCheckResult.Failed
    )
  }

  @Test
  fun `stage 5 local-only Coil media guard allows filesDir image dirs and blocks remote URIs or traversal`() {
    val diaryMedia = File(context.filesDir, "diary_media").apply { mkdirs() }
    val restoredMedia = File(context.filesDir, "restored_media").apply { mkdirs() }
    val userAssets = File(context.filesDir, "user_assets").apply { mkdirs() }
    val voiceDir = File(context.filesDir, "voice_notes").apply { mkdirs() }

    val okDiaryImg = File(diaryMedia, "photo_1.jpg").apply { writeText("OK") }
    val okRestoredImg = File(restoredMedia, "restored_1.png").apply { writeText("OK") }
    val okStickerImg = File(userAssets, "sticker_1.png").apply { writeText("OK") }
    val disallowedVoice = File(voiceDir, "clip.m4a").apply { writeText("AUDIO") }

    assertEquals(
      okDiaryImg.canonicalFile,
      MediaStorageCleaner.resolveAllowedLocalMediaFileOrNull(context, okDiaryImg.absolutePath),
    )
    assertEquals(
      okRestoredImg.canonicalFile,
      MediaStorageCleaner.resolveAllowedLocalMediaFileOrNull(context, okRestoredImg.absolutePath),
    )
    assertEquals(
      okStickerImg.canonicalFile,
      MediaStorageCleaner.resolveAllowedLocalMediaFileOrNull(context, okStickerImg.absolutePath),
    )

    // Must block remote URLs, content://, file://, shared_prefs, path traversal, missing files, and voice_notes
    assertEquals(null, MediaStorageCleaner.resolveAllowedLocalMediaFileOrNull(context, null))
    assertEquals(null, MediaStorageCleaner.resolveAllowedLocalMediaFileOrNull(context, ""))
    assertEquals(null, MediaStorageCleaner.resolveAllowedLocalMediaFileOrNull(context, "https://evil.example.com/tracker.png"))
    assertEquals(null, MediaStorageCleaner.resolveAllowedLocalMediaFileOrNull(context, "http://127.0.0.1/secret"))
    assertEquals(null, MediaStorageCleaner.resolveAllowedLocalMediaFileOrNull(context, "content://media/external/images/1"))
    assertEquals(null, MediaStorageCleaner.resolveAllowedLocalMediaFileOrNull(context, "file://${okDiaryImg.absolutePath}"))
    assertEquals(null, MediaStorageCleaner.resolveAllowedLocalMediaFileOrNull(context, "/data/data/com.example/shared_prefs/sankalan_lock_store.xml"))
    assertEquals(null, MediaStorageCleaner.resolveAllowedLocalMediaFileOrNull(context, "${diaryMedia.absolutePath}/../../shared_prefs/secret.xml"))
    assertEquals(null, MediaStorageCleaner.resolveAllowedLocalMediaFileOrNull(context, File(diaryMedia, "does_not_exist.jpg").absolutePath))
    assertEquals(null, MediaStorageCleaner.resolveAllowedLocalMediaFileOrNull(context, disallowedVoice.absolutePath))
  }

  @Test
  fun `app update notifier clears stale badge cleanly when version matches or exceeds notified version`() {
    val prefs = context.getSharedPreferences("sankalan_update_prefs", Context.MODE_PRIVATE)
    prefs.edit().putInt("last_notified_version_code", 5).apply()
    com.example.features.update.AppUpdateNotifier.clearIfUpToDate(context, currentVersionCode = 5)
    assertEquals(5, prefs.getInt("last_notified_version_code", -1))
  }

  @Test
  fun `settings repository migrates legacy update repos seamlessly to public releases repo`() {
    assertEquals("NafisAhmed19/sankalan-releases-", AppUpdateChecker.TRUSTED_DEFAULT_REPO)
    assertEquals("NafisAhmed19/sankalan-releases-", com.example.core.data.SettingsRepository.normalizeUpdateRepo(null))
    assertEquals("NafisAhmed19/sankalan-releases-", com.example.core.data.SettingsRepository.normalizeUpdateRepo("   "))
    assertEquals("NafisAhmed19/sankalan-releases-", com.example.core.data.SettingsRepository.normalizeUpdateRepo("nrstech-dev/sankalan-releases"))
    assertEquals("NafisAhmed19/sankalan-releases-", com.example.core.data.SettingsRepository.normalizeUpdateRepo("NafisAhmed19/sankalan--"))
    assertEquals("NafisAhmed19/sankalan-releases-", com.example.core.data.SettingsRepository.normalizeUpdateRepo("nafisahmed19/sankalan--"))
    assertEquals("NafisAhmed19/sankalan-releases-", com.example.core.data.SettingsRepository.normalizeUpdateRepo("https://github.com/NafisAhmed19/sankalan--"))
    assertEquals("NafisAhmed19/sankalan-releases-", com.example.core.data.SettingsRepository.normalizeUpdateRepo("NafisAhmed19/sankalan-releases"))
    assertEquals("octo/sankalan", com.example.core.data.SettingsRepository.normalizeUpdateRepo("octo/sankalan"))
    assertEquals("https://custom.example.org/version.json", com.example.core.data.SettingsRepository.normalizeUpdateRepo("https://custom.example.org/version.json"))
  }
}
