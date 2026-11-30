package com.example.features.export

import android.content.Context
import android.os.Build
import androidx.annotation.Keep
import com.example.core.model.DiaryWithPages
import com.squareup.moshi.Moshi
import com.squareup.moshi.kotlin.reflect.KotlinJsonAdapterFactory
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.io.InputStream
import java.io.OutputStream
import java.security.SecureRandom
import java.util.UUID
import java.util.zip.ZipEntry
import java.util.zip.ZipInputStream
import java.util.zip.ZipOutputStream
import javax.crypto.AEADBadTagException
import javax.crypto.Cipher
import javax.crypto.SecretKeyFactory
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.PBEKeySpec
import javax.crypto.spec.SecretKeySpec

@Keep
data class SankalanBackupManifest(
  val formatVersion: Int = 1,
  val createdAt: Long = System.currentTimeMillis(),
  val appName: String = "Sankalan-t",
  val diaries: List<DiaryWithPages>,
)

@Keep
data class EncryptedBackupMetadata(
  val formatVersion: Int = 2,
  val kdf: String = "PBKDF2WithHmacSHA256",
  val iterations: Int = 120_000,
  val saltHex: String,
  val ivHex: String,
  val cipher: String = "AES/GCM/NoPadding",
  val createdAt: Long = System.currentTimeMillis(),
)

sealed interface BackupReadOutcome {
  data class Success(val diaries: List<DiaryWithPages>, val isEncrypted: Boolean) : BackupReadOutcome
  data class NeedsPassphrase(val wrongPassphrase: Boolean = false) : BackupReadOutcome
  data class Failed(val reason: String) : BackupReadOutcome
}

/**
 * Step 10 + Stage 2 Portable Offline Archive (.sankalan ZIP).
 * - Strips soft-deleted trash pages before exporting so deleted entries never leak.
 * - Supports optional AES-256-GCM + PBKDF2 encrypted v2 archives while maintaining 100%
 *   backward compatibility with v1 plaintext .sankalan backups.
 */
object BackupArchiveManager {
  private const val ENTRY_MANIFEST = "manifest.json"
  private const val ENTRY_ENCRYPTED_META = "backup_meta.json"
  private const val ENTRY_ENCRYPTED_PAYLOAD = "payload.enc"

  private const val KDF_SHA256 = "PBKDF2WithHmacSHA256"
  private const val KDF_SHA1 = "PBKDF2WithHmacSHA1"
  private const val DEFAULT_KDF_ITERATIONS = 120_000
  private const val MIN_KDF_ITERATIONS = 10_000
  private const val MAX_KDF_ITERATIONS = 500_000
  private const val AES_KEY_BITS = 256
  private const val GCM_TAG_BITS = 128

  private const val MAX_MANIFEST_BYTES = 16L * 1024L * 1024L // 16 MB
  private const val MAX_MEDIA_ENTRY_BYTES = 50L * 1024L * 1024L // 50 MB
  private const val MAX_TOTAL_RESTORED_BYTES = 256L * 1024L * 1024L // 256 MB
  private const val MAX_ENCRYPTED_PAYLOAD_BYTES = 260L * 1024L * 1024L // 260 MB
  private const val MAX_ARCHIVE_ENTRIES = 5_000

  private val moshi = Moshi.Builder().addLast(KotlinJsonAdapterFactory()).build()
  private val manifestAdapter = moshi.adapter(SankalanBackupManifest::class.java)
  private val metaAdapter = moshi.adapter(EncryptedBackupMetadata::class.java)

  fun isValidPassphrase(passphrase: String): Boolean = passphrase.trim().length >= 4

  fun exportFullBackup(
    diaries: List<DiaryWithPages>,
    outputStream: OutputStream,
    passphrase: String? = null,
  ) {
    val cleanPassphrase = passphrase?.takeIf { it.isNotBlank() }
    if (cleanPassphrase == null) {
      writePlaintextZip(diaries, outputStream)
      return
    }
    require(isValidPassphrase(cleanPassphrase)) { "Passphrase must be at least 4 characters" }

    val innerBytes =
      ByteArrayOutputStream().use { innerOut ->
        writePlaintextZip(diaries, innerOut)
        innerOut.toByteArray()
      }

    val random = SecureRandom()
    val salt = ByteArray(16).apply { random.nextBytes(this) }
    val iv = ByteArray(12).apply { random.nextBytes(this) }
    val (kdfName, keySpec) = deriveAesKey(cleanPassphrase, salt, DEFAULT_KDF_ITERATIONS, preferredKdf = null)

    val cipher = Cipher.getInstance("AES/GCM/NoPadding")
    cipher.init(Cipher.ENCRYPT_MODE, keySpec, GCMParameterSpec(GCM_TAG_BITS, iv))
    val encryptedPayload = cipher.doFinal(innerBytes)

    val meta =
      EncryptedBackupMetadata(
        formatVersion = 2,
        kdf = kdfName,
        iterations = DEFAULT_KDF_ITERATIONS,
        saltHex = salt.toHex(),
        ivHex = iv.toHex(),
      )
    val metaJson = metaAdapter.toJson(meta)

    ZipOutputStream(outputStream).use { outerZip ->
      outerZip.putNextEntry(ZipEntry(ENTRY_ENCRYPTED_META))
      outerZip.write(metaJson.toByteArray(Charsets.UTF_8))
      outerZip.closeEntry()

      outerZip.putNextEntry(ZipEntry(ENTRY_ENCRYPTED_PAYLOAD))
      outerZip.write(encryptedPayload)
      outerZip.closeEntry()
    }
  }

  private fun writePlaintextZip(
    diaries: List<DiaryWithPages>,
    outputStream: OutputStream,
  ) {
    val mediaToPack = linkedMapOf<String, String>() // absPath -> zipEntryName
    val remappedDiaries =
      diaries.map { bundle ->
        val activePages = bundle.pages.filter { !it.isDeleted }
        val activeIds = activePages.map { it.id }.toSet()
        bundle.copy(
          diary = bundle.diary.copy(pageIds = bundle.diary.pageIds.filter { it in activeIds }),
          pages =
            activePages.map { page ->
              page.copy(
                elements =
                  page.elements.map { el ->
                    val ref = el.blobRef
                    if (!ref.isNullOrBlank() && File(ref).exists()) {
                      val zipName =
                        mediaToPack.getOrPut(ref) {
                          val ext = File(ref).extension.ifBlank { "bin" }
                          "media/${UUID.randomUUID()}.$ext"
                        }
                      el.copy(blobRef = zipName)
                    } else {
                      el.copy(blobRef = null)
                    }
                  }
              )
            },
          deletedPages = emptyList(), // Never leak soft-deleted trash pages in exported backups
        )
      }

    val json = manifestAdapter.toJson(SankalanBackupManifest(diaries = remappedDiaries))
    ZipOutputStream(outputStream).use { zip ->
      zip.putNextEntry(ZipEntry(ENTRY_MANIFEST))
      zip.write(json.toByteArray(Charsets.UTF_8))
      zip.closeEntry()

      mediaToPack.forEach { (absPath, zipEntryPath) ->
        val src = File(absPath)
        if (src.exists()) {
          zip.putNextEntry(ZipEntry(zipEntryPath))
          FileInputStream(src).use { it.copyTo(zip) }
          zip.closeEntry()
        }
      }
    }
  }

  fun readFullBackup(
    context: Context,
    inputStream: InputStream,
    passphrase: String? = null,
  ): List<DiaryWithPages> {
    return when (val outcome = readBackupStream(context, inputStream, passphrase)) {
      is BackupReadOutcome.Success -> outcome.diaries
      is BackupReadOutcome.NeedsPassphrase ->
        error(if (outcome.wrongPassphrase) "Incorrect backup passphrase" else "Backup passphrase required")
      is BackupReadOutcome.Failed -> error(outcome.reason)
    }
  }

  fun readBackupFile(
    context: Context,
    archiveFile: File,
    passphrase: String? = null,
  ): BackupReadOutcome {
    return runCatching {
      FileInputStream(archiveFile).use { input ->
        readBackupStream(context, input, passphrase)
      }
    }.getOrElse { t ->
      BackupReadOutcome.Failed(t.message ?: "Unable to read backup archive")
    }
  }

  fun copyBoundedArchiveToTempFile(
    inputStream: InputStream,
    tempFile: File,
  ) {
    FileOutputStream(tempFile).use { out ->
      copyBounded(inputStream, out, MAX_ENCRYPTED_PAYLOAD_BYTES, MAX_ENCRYPTED_PAYLOAD_BYTES)
    }
  }

  private fun readBackupStream(
    context: Context,
    inputStream: InputStream,
    passphrase: String?,
  ): BackupReadOutcome {
    val restoredMediaDir = File(context.filesDir, "restored_media").apply { mkdirs() }
    val canonicalBase = restoredMediaDir.canonicalPath + File.separator

    var manifestJson: String? = null
    var encryptedMetaJson: String? = null
    var encryptedPayloadBytes: ByteArray? = null
    val extractedMediaPaths = mutableMapOf<String, String>() // zipEntryName -> newAbsPath
    var totalBytesRestored = 0L
    var entryCount = 0

    try {
      ZipInputStream(inputStream).use { zip ->
        var entry = zip.nextEntry
        while (entry != null) {
          entryCount += 1
          if (entryCount > MAX_ARCHIVE_ENTRIES) {
            return BackupReadOutcome.Failed("Archive exceeds safe entry limit")
          }
          if (!entry.isDirectory) {
            when {
              entry.name == ENTRY_ENCRYPTED_META -> {
                val bytes = readBoundedBytes(zip, 64L * 1024L)
                encryptedMetaJson = bytes.toString(Charsets.UTF_8)
              }
              entry.name == ENTRY_ENCRYPTED_PAYLOAD -> {
                encryptedPayloadBytes = readBoundedBytes(zip, MAX_ENCRYPTED_PAYLOAD_BYTES)
              }
              entry.name == ENTRY_MANIFEST -> {
                val manifestBytes = readBoundedBytes(zip, MAX_MANIFEST_BYTES)
                totalBytesRestored += manifestBytes.size
                if (totalBytesRestored > MAX_TOTAL_RESTORED_BYTES) {
                  return BackupReadOutcome.Failed("Archive exceeds safe size limit")
                }
                manifestJson = manifestBytes.toString(Charsets.UTF_8)
              }
              entry.name.startsWith("media/") -> {
                val rawName = entry.name.removePrefix("media/")
                val sanitized =
                  rawName
                    .replace("\\", "/")
                    .substringAfterLast('/')
                    .replace(Regex("[^A-Za-z0-9._-]"), "_")
                if (sanitized.isNotBlank() && sanitized != "." && sanitized != "..") {
                  val outFile = File(restoredMediaDir, sanitized)
                  if (outFile.canonicalPath.startsWith(canonicalBase)) {
                    val remainingBudget = MAX_TOTAL_RESTORED_BYTES - totalBytesRestored
                    val written =
                      FileOutputStream(outFile).use {
                        copyBounded(zip, it, MAX_MEDIA_ENTRY_BYTES, remainingBudget)
                      }
                    totalBytesRestored += written
                    extractedMediaPaths[entry.name] = outFile.absolutePath
                  }
                }
              }
            }
          }
          zip.closeEntry()
          entry = zip.nextEntry
        }
      }
    } catch (t: Throwable) {
      return BackupReadOutcome.Failed(t.message ?: "Invalid archive")
    }

    // Encrypted v2 container branch
    if (encryptedMetaJson != null || encryptedPayloadBytes != null) {
      val meta =
        encryptedMetaJson?.let { runCatching { metaAdapter.fromJson(it) }.getOrNull() }
          ?: return BackupReadOutcome.Failed("Corrupt encrypted backup metadata")
      val payload =
        encryptedPayloadBytes
          ?: return BackupReadOutcome.Failed("Missing encrypted payload")
      if (meta.formatVersion != 2 || meta.cipher != "AES/GCM/NoPadding") {
        return BackupReadOutcome.Failed("Unsupported encrypted backup format")
      }
      val cleanPassphrase = passphrase?.takeIf { it.isNotBlank() }
        ?: return BackupReadOutcome.NeedsPassphrase(wrongPassphrase = false)

      val salt = hexToBytesOrNull(meta.saltHex)
        ?: return BackupReadOutcome.Failed("Invalid backup salt")
      val iv = hexToBytesOrNull(meta.ivHex)
        ?: return BackupReadOutcome.Failed("Invalid backup IV")
      val iterations = meta.iterations.coerceIn(MIN_KDF_ITERATIONS, MAX_KDF_ITERATIONS)

      val decryptedBytes =
        try {
          val (_, keySpec) = deriveAesKey(cleanPassphrase, salt, iterations, preferredKdf = meta.kdf)
          val cipher = Cipher.getInstance("AES/GCM/NoPadding")
          cipher.init(Cipher.DECRYPT_MODE, keySpec, GCMParameterSpec(GCM_TAG_BITS, iv))
          cipher.doFinal(payload)
        } catch (_: AEADBadTagException) {
          return BackupReadOutcome.NeedsPassphrase(wrongPassphrase = true)
        } catch (t: Throwable) {
          return BackupReadOutcome.Failed(t.message ?: "Decryption failed")
        }

      return when (val inner = ByteArrayInputStream(decryptedBytes).use { readBackupStream(context, it, passphrase = null) }) {
        is BackupReadOutcome.Success -> BackupReadOutcome.Success(inner.diaries, isEncrypted = true)
        is BackupReadOutcome.NeedsPassphrase -> BackupReadOutcome.Failed("Unexpected nested encryption")
        is BackupReadOutcome.Failed -> inner
      }
    }

    // Plaintext v1 branch
    val rawManifest = manifestJson ?: return BackupReadOutcome.Failed("Missing manifest.json inside archive")
    val decoded =
      runCatching { manifestAdapter.fromJson(rawManifest) }.getOrNull()
        ?: return BackupReadOutcome.Failed("Corrupt manifest.json")
    val remapped =
      decoded.diaries.map { bundle ->
        bundle.copy(
          pages =
            bundle.pages.filter { !it.isDeleted }.map { page ->
              page.copy(
                elements =
                  page.elements.map { el ->
                    // Only keep blobRef if it was safely extracted from this archive's media/ directory.
                    val mapped = el.blobRef?.let { extractedMediaPaths[it] }
                    el.copy(blobRef = mapped)
                  }
              )
            },
          deletedPages = emptyList(),
        )
      }
    return BackupReadOutcome.Success(remapped, isEncrypted = false)
  }

  private fun deriveAesKey(
    passphrase: String,
    salt: ByteArray,
    iterations: Int,
    preferredKdf: String?,
  ): Pair<String, SecretKeySpec> {
    val targetKdf =
      when (preferredKdf) {
        KDF_SHA1 -> KDF_SHA1
        KDF_SHA256 -> KDF_SHA256
        else -> if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) KDF_SHA256 else KDF_SHA1
      }
    val chars = passphrase.toCharArray()
    return try {
      val derived =
        runCatching {
          val spec = PBEKeySpec(chars, salt, iterations, AES_KEY_BITS)
          try {
            SecretKeyFactory.getInstance(targetKdf).generateSecret(spec).encoded
          } finally {
            spec.clearPassword()
          }
        }
      if (derived.isSuccess) {
        targetKdf to SecretKeySpec(derived.getOrThrow(), "AES")
      } else {
        val fallbackSpec = PBEKeySpec(chars, salt, iterations, AES_KEY_BITS)
        try {
          val bytes = SecretKeyFactory.getInstance(KDF_SHA1).generateSecret(fallbackSpec).encoded
          KDF_SHA1 to SecretKeySpec(bytes, "AES")
        } finally {
          fallbackSpec.clearPassword()
        }
      }
    } finally {
      chars.fill('\u0000')
    }
  }

  private fun readBoundedBytes(input: InputStream, maxBytes: Long): ByteArray {
    val buffer = ByteArray(8192)
    val out = ByteArrayOutputStream()
    var total = 0L
    while (true) {
      val read = input.read(buffer)
      if (read <= 0) break
      total += read
      if (total > maxBytes) error("Archive entry exceeds safe size limit")
      out.write(buffer, 0, read)
    }
    return out.toByteArray()
  }

  private fun copyBounded(
    input: InputStream,
    output: OutputStream,
    maxEntryBytes: Long,
    remainingArchiveBudget: Long,
  ): Long {
    val buffer = ByteArray(8192)
    var total = 0L
    while (true) {
      val read = input.read(buffer)
      if (read <= 0) break
      total += read
      if (total > maxEntryBytes || total > remainingArchiveBudget) {
        error("Media entry exceeds safe size limit")
      }
      output.write(buffer, 0, read)
    }
    return total
  }

  private fun ByteArray.toHex(): String = joinToString("") { "%02x".format(it) }

  private fun hexToBytesOrNull(hex: String): ByteArray? {
    val clean = hex.trim()
    if (clean.isEmpty() || clean.length % 2 != 0) return null
    return runCatching {
      ByteArray(clean.length / 2) { idx ->
        clean.substring(idx * 2, idx * 2 + 2).toInt(16).toByte()
      }
    }.getOrNull()
  }
}
