package com.example.core.data

import android.content.Context
import com.example.core.model.CanvasElement
import java.io.File

/**
 * Reference-counted page media cleanup (Stage 4) and strict local-only Coil media guard (Stage 5).
 */
object MediaStorageCleaner {
  private val MANAGED_PAGE_MEDIA_DIRS = listOf("voice_notes", "diary_media", "restored_media")
  private val ALLOWED_COIL_MEDIA_DIRS = listOf("diary_media", "restored_media", "user_assets")

  private fun isInsideSubdir(baseRoot: File, subDirs: List<String>, rawPath: String?): File? {
    val clean = rawPath?.trim().orEmpty()
    if (clean.isEmpty() || clean.contains("://")) return null
    val canonical = runCatching { File(clean).canonicalFile }.getOrNull() ?: return null
    val matchesDir =
      subDirs.any { sub ->
        val dirPrefix =
          runCatching { File(baseRoot, sub).canonicalPath + File.separator }.getOrNull()
            ?: return@any false
        canonical.path.startsWith(dirPrefix)
      }
    return if (matchesDir) canonical else null
  }

  /**
   * Returns true strictly for canonical paths inside `filesDir/voice_notes`, `filesDir/diary_media`,
   * or `filesDir/restored_media`. Never matches `user_assets/` (reusable studio stickers) or external paths.
   */
  fun isManagedPageMediaPath(context: Context, rawPath: String?): Boolean =
    isInsideSubdir(context.filesDir, MANAGED_PAGE_MEDIA_DIRS, rawPath) != null

  fun canonicalManagedPathOrNull(context: Context, rawPath: String?): String? =
    isInsideSubdir(context.filesDir, MANAGED_PAGE_MEDIA_DIRS, rawPath)?.path

  /**
   * Stage 5 Coil Guard: returns a verified local [File] only if [rawPath] is non-blank,
   * contains no URI scheme (`http://`, `https://`, `content://`, `file://`, etc.), exists as a file,
   * and canonicalizes strictly inside `filesDir/diary_media`, `filesDir/restored_media`, or `filesDir/user_assets`.
   */
  fun resolveAllowedLocalMediaFileOrNull(context: Context, rawPath: String?): File? {
    val candidate = isInsideSubdir(context.filesDir, ALLOWED_COIL_MEDIA_DIRS, rawPath) ?: return null
    return candidate.takeIf { it.isFile && it.exists() }
  }

  fun extractManagedCanonicalPaths(context: Context, elements: List<CanvasElement>): Set<String> =
    elements.mapNotNull { el -> canonicalManagedPathOrNull(context, el.blobRef) }.toSet()

  fun deleteUnreferencedPaths(
    context: Context,
    candidatePaths: Set<String>,
    stillReferencedPaths: Set<String>,
  ): Int {
    var deleted = 0
    candidatePaths.forEach { raw ->
      val canonical = canonicalManagedPathOrNull(context, raw) ?: return@forEach
      if (canonical !in stillReferencedPaths) {
        val f = File(canonical)
        if (f.isFile && f.exists() && runCatching { f.delete() }.getOrDefault(false)) {
          deleted++
        }
      }
    }
    return deleted
  }

  fun sweepOrphanedMediaFiles(
    context: Context,
    stillReferencedPaths: Set<String>,
    minAgeMs: Long = 5L * 60L * 1000L,
    nowMs: Long = System.currentTimeMillis(),
  ): Int {
    var deleted = 0
    MANAGED_PAGE_MEDIA_DIRS.forEach { sub ->
      val dir = File(context.filesDir, sub)
      if (!dir.isDirectory) return@forEach
      dir.listFiles()?.forEach { file ->
        if (!file.isFile) return@forEach
        val canonical = runCatching { file.canonicalPath }.getOrNull() ?: return@forEach
        if (canonical in stillReferencedPaths) return@forEach
        val ageMs = nowMs - file.lastModified()
        if (ageMs >= minAgeMs && runCatching { file.delete() }.getOrDefault(false)) {
          deleted++
        }
      }
    }
    return deleted
  }
}
