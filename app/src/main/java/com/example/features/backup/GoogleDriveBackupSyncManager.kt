package com.example.features.backup

import android.Manifest
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.job.JobInfo
import android.app.job.JobParameters
import android.app.job.JobScheduler
import android.app.job.JobService
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.IntentSender
import android.content.pm.PackageManager
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.os.Build
import androidx.annotation.Keep
import androidx.core.app.NotificationCompat
import androidx.core.content.ContextCompat
import com.example.MainActivity
import com.example.R
import com.example.core.data.DiaryRepository
import com.example.core.data.SettingsRepository
import com.example.core.model.AppLanguage
import com.example.core.model.DiaryWithPages
import com.example.features.export.BackupArchiveManager
import com.google.android.gms.auth.api.identity.AuthorizationRequest
import com.google.android.gms.auth.api.identity.Identity
import com.google.android.gms.common.api.Scope
import com.squareup.moshi.Moshi
import com.squareup.moshi.kotlin.reflect.KotlinJsonAdapterFactory
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder
import java.util.UUID
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.tasks.await
import kotlinx.coroutines.withContext

@Keep
data class DriveFileItem(
  val id: String = "",
  val name: String = "",
  val modifiedTime: String? = null,
  val size: String? = null,
)

@Keep
data class DriveFilesListResponse(
  val files: List<DriveFileItem> = emptyList(),
)

sealed interface DriveAuthorizationOutcome {
  data class Authorized(val accessToken: String) : DriveAuthorizationOutcome
  data class NeedsConsent(val intentSender: IntentSender) : DriveAuthorizationOutcome
  data class Unavailable(val reason: String) : DriveAuthorizationOutcome
}

sealed interface DriveSyncOutcome {
  data class Success(val syncedAtMs: Long, val bytesUploaded: Long) : DriveSyncOutcome
  data class NeedsConsent(val intentSender: IntentSender) : DriveSyncOutcome
  data object Empty : DriveSyncOutcome
  data object NoInternet : DriveSyncOutcome
  data class Failed(val reason: String) : DriveSyncOutcome
}

sealed interface DriveRestoreOutcome {
  data class Downloaded(val archiveFile: File, val modifiedTime: String?) : DriveRestoreOutcome
  data class NeedsConsent(val intentSender: IntentSender) : DriveRestoreOutcome
  data object NotFound : DriveRestoreOutcome
  data object NoInternet : DriveRestoreOutcome
  data class Failed(val reason: String) : DriveRestoreOutcome
}

/**
 * Google Drive Backup Sync powered by Google Identity Services AuthorizationClient (`drive.file`).
 * Works via the user's signed-in Google/Gmail account even when the Google Drive app is NOT installed.
 */
object GoogleDriveBackupSyncManager {
  const val DRIVE_FILE_SCOPE = "https://www.googleapis.com/auth/drive.file"
  const val BACKUP_FOLDER_NAME = "Sankalan-t Backups"
  const val BACKUP_FILE_NAME = "sankalan_auto_backup.sankalan"

  private const val DRIVE_FILES_API = "https://www.googleapis.com/drive/v3/files"
  private const val DRIVE_UPLOAD_API = "https://www.googleapis.com/upload/drive/v3/files"
  private val DRIVE_ID_REGEX = Regex("^[A-Za-z0-9_-]{6,128}$")

  private val moshi = Moshi.Builder().addLast(KotlinJsonAdapterFactory()).build()
  private val filesListAdapter = moshi.adapter(DriveFilesListResponse::class.java)
  private val fileItemAdapter = moshi.adapter(DriveFileItem::class.java)

  fun isValidDriveId(id: String): Boolean = DRIVE_ID_REGEX.matches(id.trim())

  fun parseDriveFilesListJson(json: String): List<DriveFileItem> =
    runCatching { filesListAdapter.fromJson(json)?.files.orEmpty() }
      .getOrDefault(emptyList())
      .filter { isValidDriveId(it.id) }

  fun buildDriveFileMetadataJson(name: String, mimeType: String? = null, parentFolderId: String? = null): String {
    val map = linkedMapOf<String, Any>("name" to name)
    if (!mimeType.isNullOrBlank()) {
      map["mimeType"] = mimeType
    }
    if (!parentFolderId.isNullOrBlank() && isValidDriveId(parentFolderId)) {
      map["parents"] = listOf(parentFolderId)
    }
    @Suppress("UNCHECKED_CAST")
    return moshi.adapter<Map<String, Any>>(Map::class.java).toJson(map)
  }

  fun isOnline(context: Context): Boolean {
    val cm = context.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager ?: return false
    val network = cm.activeNetwork ?: return false
    val caps = cm.getNetworkCapabilities(network) ?: return false
    return caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
  }

  suspend fun authorizeDriveAccess(context: Context): DriveAuthorizationOutcome =
    withContext(Dispatchers.IO) {
      try {
        val request =
          AuthorizationRequest.builder()
            .setRequestedScopes(listOf(Scope(DRIVE_FILE_SCOPE)))
            .build()
        val result = Identity.getAuthorizationClient(context).authorize(request).await()
        if (result.hasResolution()) {
          val pendingIntent = result.pendingIntent
          if (pendingIntent != null) {
            DriveAuthorizationOutcome.NeedsConsent(pendingIntent.intentSender)
          } else {
            DriveAuthorizationOutcome.Unavailable("Missing consent intent")
          }
        } else {
          val token = result.accessToken
          if (!token.isNullOrBlank()) {
            DriveAuthorizationOutcome.Authorized(token)
          } else {
            DriveAuthorizationOutcome.Unavailable("Empty access token")
          }
        }
      } catch (t: Throwable) {
        DriveAuthorizationOutcome.Unavailable(t.message ?: "Google authorization unavailable")
      }
    }

  fun extractAccessTokenFromConsentResult(context: Context, intentData: Intent?): String? {
    if (intentData == null) return null
    return runCatching {
      Identity.getAuthorizationClient(context)
        .getAuthorizationResultFromIntent(intentData)
        .accessToken
        ?.takeIf { it.isNotBlank() }
    }.getOrNull()
  }

  suspend fun syncDiariesToDrive(
    context: Context,
    diaries: List<DiaryWithPages>,
    providedAccessToken: String? = null,
    passphrase: String? = null,
  ): DriveSyncOutcome =
    withContext(Dispatchers.IO) {
      if (diaries.isEmpty()) return@withContext DriveSyncOutcome.Empty
      if (!isOnline(context)) return@withContext DriveSyncOutcome.NoInternet

      val token =
        if (!providedAccessToken.isNullOrBlank()) {
          providedAccessToken
        } else {
          when (val auth = authorizeDriveAccess(context)) {
            is DriveAuthorizationOutcome.Authorized -> auth.accessToken
            is DriveAuthorizationOutcome.NeedsConsent -> return@withContext DriveSyncOutcome.NeedsConsent(auth.intentSender)
            is DriveAuthorizationOutcome.Unavailable -> return@withContext DriveSyncOutcome.Failed(auth.reason)
          }
        }

      val tempArchive = File(context.cacheDir, "drive_sync_${UUID.randomUUID()}.sankalan")
      try {
        FileOutputStream(tempArchive).use { out ->
          BackupArchiveManager.exportFullBackup(diaries, out, passphrase = passphrase)
        }
        val archiveLength = tempArchive.length()
        if (archiveLength <= 0L) {
          return@withContext DriveSyncOutcome.Failed("Generated empty archive")
        }

        val folderId =
          findOrCreateBackupFolder(token)
            ?: return@withContext DriveSyncOutcome.Failed("Unable to resolve Drive backup folder")

        val existingFile = findLatestBackupFile(token, folderId)
        val uploaded =
          if (existingFile != null && isValidDriveId(existingFile.id)) {
            uploadArchiveMultipart(
              token = token,
              existingFileId = existingFile.id,
              folderId = folderId,
              archiveFile = tempArchive,
            )
          } else {
            uploadArchiveMultipart(
              token = token,
              existingFileId = null,
              folderId = folderId,
              archiveFile = tempArchive,
            )
          }

        when (uploaded) {
          UploadStatus.Ok -> DriveSyncOutcome.Success(System.currentTimeMillis(), archiveLength)
          UploadStatus.Unauthorized -> {
            when (val reAuth = authorizeDriveAccess(context)) {
              is DriveAuthorizationOutcome.NeedsConsent -> DriveSyncOutcome.NeedsConsent(reAuth.intentSender)
              is DriveAuthorizationOutcome.Authorized -> {
                val retryOk =
                  uploadArchiveMultipart(
                    token = reAuth.accessToken,
                    existingFileId = existingFile?.id?.takeIf(::isValidDriveId),
                    folderId = folderId,
                    archiveFile = tempArchive,
                  )
                if (retryOk == UploadStatus.Ok) {
                  DriveSyncOutcome.Success(System.currentTimeMillis(), archiveLength)
                } else {
                  DriveSyncOutcome.Failed("Drive upload rejected")
                }
              }
              is DriveAuthorizationOutcome.Unavailable -> DriveSyncOutcome.Failed(reAuth.reason)
            }
          }
          UploadStatus.Error -> DriveSyncOutcome.Failed("Google Drive upload failed")
        }
      } catch (t: Throwable) {
        DriveSyncOutcome.Failed(t.message ?: "Drive sync failed")
      } finally {
        tempArchive.delete()
      }
    }

  suspend fun downloadLatestBackupFromDrive(
    context: Context,
    destFile: File,
    providedAccessToken: String? = null,
  ): DriveRestoreOutcome =
    withContext(Dispatchers.IO) {
      if (!isOnline(context)) return@withContext DriveRestoreOutcome.NoInternet

      val token =
        if (!providedAccessToken.isNullOrBlank()) {
          providedAccessToken
        } else {
          when (val auth = authorizeDriveAccess(context)) {
            is DriveAuthorizationOutcome.Authorized -> auth.accessToken
            is DriveAuthorizationOutcome.NeedsConsent -> return@withContext DriveRestoreOutcome.NeedsConsent(auth.intentSender)
            is DriveAuthorizationOutcome.Unavailable -> return@withContext DriveRestoreOutcome.Failed(auth.reason)
          }
        }

      try {
        val folderId = findBackupFolderId(token)
        val targetFile =
          (folderId?.let { findLatestBackupFile(token, it) } ?: findLatestBackupFileAnywhere(token))
            ?: return@withContext DriveRestoreOutcome.NotFound

        if (!isValidDriveId(targetFile.id)) {
          return@withContext DriveRestoreOutcome.Failed("Invalid Drive file ID")
        }

        val url = URL("$DRIVE_FILES_API/${targetFile.id}?alt=media")
        val conn =
          (url.openConnection() as HttpURLConnection).apply {
            requestMethod = "GET"
            connectTimeout = 15_000
            readTimeout = 30_000
            useCaches = false
            setRequestProperty("Authorization", "Bearer $token")
          }
        try {
          val code = conn.responseCode
          if (code == 401 || code == 403) {
            return@withContext when (val reAuth = authorizeDriveAccess(context)) {
              is DriveAuthorizationOutcome.NeedsConsent -> DriveRestoreOutcome.NeedsConsent(reAuth.intentSender)
              else -> DriveRestoreOutcome.Failed("Drive permission denied ($code)")
            }
          }
          if (code !in 200..299) {
            return@withContext DriveRestoreOutcome.Failed("HTTP $code")
          }
          conn.inputStream.use { input ->
            BackupArchiveManager.copyBoundedArchiveToTempFile(input, destFile)
          }
          DriveRestoreOutcome.Downloaded(destFile, targetFile.modifiedTime)
        } finally {
          runCatching { conn.disconnect() }
        }
      } catch (t: Throwable) {
        DriveRestoreOutcome.Failed(t.message ?: "Unable to download from Google Drive")
      }
    }

  private enum class UploadStatus { Ok, Unauthorized, Error }

  private fun findBackupFolderId(token: String): String? {
    val q = "name='$BACKUP_FOLDER_NAME' and mimeType='application/vnd.google-apps.folder' and trashed=false"
    val body = queryFilesJson(token, q) ?: return null
    return parseDriveFilesListJson(body).firstOrNull()?.id
  }

  private fun findOrCreateBackupFolder(token: String): String? {
    findBackupFolderId(token)?.let { return it }
    val url = URL("$DRIVE_FILES_API?fields=id")
    val conn =
      (url.openConnection() as HttpURLConnection).apply {
        requestMethod = "POST"
        doOutput = true
        connectTimeout = 12_000
        readTimeout = 15_000
        setRequestProperty("Authorization", "Bearer $token")
        setRequestProperty("Content-Type", "application/json; charset=UTF-8")
      }
    return try {
      val payload =
        buildDriveFileMetadataJson(
          name = BACKUP_FOLDER_NAME,
          mimeType = "application/vnd.google-apps.folder",
        ).toByteArray(Charsets.UTF_8)
      conn.outputStream.use { it.write(payload) }
      if (conn.responseCode in 200..299) {
        val resp = readBoundedText(conn)
        runCatching { fileItemAdapter.fromJson(resp)?.id }.getOrNull()?.takeIf(::isValidDriveId)
      } else {
        null
      }
    } finally {
      runCatching { conn.disconnect() }
    }
  }

  private fun findLatestBackupFile(token: String, folderId: String): DriveFileItem? {
    if (!isValidDriveId(folderId)) return null
    val q = "name='$BACKUP_FILE_NAME' and '$folderId' in parents and trashed=false"
    val body = queryFilesJson(token, q) ?: return null
    return parseDriveFilesListJson(body).firstOrNull()
  }

  private fun findLatestBackupFileAnywhere(token: String): DriveFileItem? {
    val q = "name='$BACKUP_FILE_NAME' and trashed=false"
    val body = queryFilesJson(token, q) ?: return null
    return parseDriveFilesListJson(body).firstOrNull()
  }

  private fun queryFilesJson(token: String, query: String): String? {
    val encodedQ = URLEncoder.encode(query, "UTF-8")
    val url = URL("$DRIVE_FILES_API?q=$encodedQ&spaces=drive&orderBy=modifiedTime%20desc&fields=files(id,name,modifiedTime,size)")
    val conn =
      (url.openConnection() as HttpURLConnection).apply {
        requestMethod = "GET"
        connectTimeout = 12_000
        readTimeout = 15_000
        useCaches = false
        setRequestProperty("Authorization", "Bearer $token")
      }
    return try {
      if (conn.responseCode in 200..299) readBoundedText(conn) else null
    } finally {
      runCatching { conn.disconnect() }
    }
  }

  private fun uploadArchiveMultipart(
    token: String,
    existingFileId: String?,
    folderId: String,
    archiveFile: File,
  ): UploadStatus {
    val boundary = "sankalan_drive_${UUID.randomUUID().toString().replace("-", "")}"
    val isUpdate = !existingFileId.isNullOrBlank() && isValidDriveId(existingFileId)
    val endpoint =
      if (isUpdate) {
        "$DRIVE_UPLOAD_API/$existingFileId?uploadType=multipart&fields=id,modifiedTime,size"
      } else {
        "$DRIVE_UPLOAD_API?uploadType=multipart&fields=id,modifiedTime,size"
      }

    val metadataJson =
      buildDriveFileMetadataJson(
        name = BACKUP_FILE_NAME,
        parentFolderId = if (isUpdate) null else folderId,
      )
    val prefix =
      buildString {
        append("--").append(boundary).append("\r\n")
        append("Content-Type: application/json; charset=UTF-8\r\n\r\n")
        append(metadataJson).append("\r\n")
        append("--").append(boundary).append("\r\n")
        append("Content-Type: application/octet-stream\r\n\r\n")
      }.toByteArray(Charsets.UTF_8)
    val suffix = "\r\n--$boundary--\r\n".toByteArray(Charsets.UTF_8)
    val totalLength = prefix.size.toLong() + archiveFile.length() + suffix.size.toLong()

    val conn =
      (URL(endpoint).openConnection() as HttpURLConnection).apply {
        requestMethod = if (isUpdate) "PATCH" else "POST"
        doOutput = true
        connectTimeout = 15_000
        readTimeout = 45_000
        setFixedLengthStreamingMode(totalLength)
        setRequestProperty("Authorization", "Bearer $token")
        setRequestProperty("Content-Type", "multipart/related; boundary=$boundary")
      }

    return try {
      conn.outputStream.use { out ->
        out.write(prefix)
        FileInputStream(archiveFile).use { input ->
          val buf = ByteArray(8192)
          while (true) {
            val read = input.read(buf)
            if (read <= 0) break
            out.write(buf, 0, read)
          }
        }
        out.write(suffix)
        out.flush()
      }
      val code = conn.responseCode
      when {
        code in 200..299 -> UploadStatus.Ok
        code == 401 || code == 403 -> UploadStatus.Unauthorized
        else -> UploadStatus.Error
      }
    } catch (_: Throwable) {
      UploadStatus.Error
    } finally {
      runCatching { conn.disconnect() }
    }
  }

  private fun readBoundedText(conn: HttpURLConnection, maxChars: Int = 524_288): String {
    return conn.inputStream.bufferedReader(Charsets.UTF_8).use { reader ->
      val buf = CharArray(8192)
      val sb = StringBuilder()
      while (sb.length < maxChars) {
        val n = reader.read(buf)
        if (n <= 0) break
        sb.appendRange(buf, 0, n)
      }
      sb.toString()
    }
  }
}

object DriveSyncNotifier {
  const val EXTRA_DRIVE_SYNC_PROMPT = "extra_drive_sync_prompt"
  private const val CHANNEL_ID = "sankalan_drive_sync"
  private const val NOTIFICATION_ID_PERMISSION = 2027

  fun hasNotificationPermission(context: Context): Boolean {
    return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
      ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS) ==
        PackageManager.PERMISSION_GRANTED
    } else {
      true
    }
  }

  private fun ensureChannel(context: Context) {
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
      val manager = context.getSystemService(Context.NOTIFICATION_SERVICE) as? NotificationManager ?: return
      if (manager.getNotificationChannel(CHANNEL_ID) == null) {
        val channel =
          NotificationChannel(
            CHANNEL_ID,
            "Sankalan-t Google Drive Sync",
            NotificationManager.IMPORTANCE_DEFAULT,
          ).apply {
            description = "Requests permission and confirms automatic Google Drive diary backups."
          }
        manager.createNotificationChannel(channel)
      }
    }
  }

  fun showPermissionNeededNotification(
    context: Context,
    isBangla: Boolean,
    isFirstTimeOffer: Boolean = false,
  ) {
    if (!hasNotificationPermission(context)) return
    ensureChannel(context)
    val manager = context.getSystemService(Context.NOTIFICATION_SERVICE) as? NotificationManager ?: return

    val targetIntent =
      Intent(context, MainActivity::class.java).apply {
        putExtra(EXTRA_DRIVE_SYNC_PROMPT, true)
        addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP)
      }
    val pendingIntent =
      PendingIntent.getActivity(
        context,
        NOTIFICATION_ID_PERMISSION,
        targetIntent,
        PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
      )

    val title =
      when {
        isFirstTimeOffer && isBangla -> "Google Drive-এ অটো-ব্যাকআপ চালু করুন"
        isFirstTimeOffer -> "Enable Google Drive Auto-Backup"
        isBangla -> "Google Drive ব্যাকআপের অনুমতি দিন"
        else -> "Google Drive Backup Permission Needed"
      }
    val body =
      when {
        isFirstTimeOffer && isBangla ->
          "ড্রাইভ অ্যাপ ছাড়াই আপনার Gmail অ্যাকাউন্ট দিয়ে ডায়েরি ব্যাকআপ অটো-সিঙ্ক করতে ট্যাপ করে অনুমতি দিন।"
        isFirstTimeOffer ->
          "Tap to grant permission and automatically sync your .sankalan diary backups to your Google account."
        isBangla ->
          "স্বয়ংক্রিয় ডায়েরি ব্যাকআপ Google Drive-এ সিঙ্ক করতে ট্যাপ করে অনুমতি দিন।"
        else ->
          "Tap to grant Google Drive permission so Sankalan-t can automatically sync your backup."
      }

    val notification =
      NotificationCompat.Builder(context, CHANNEL_ID)
        .setSmallIcon(R.mipmap.ic_launcher)
        .setContentTitle(title)
        .setContentText(body)
        .setStyle(NotificationCompat.BigTextStyle().bigText(body))
        .setPriority(NotificationCompat.PRIORITY_DEFAULT)
        .setContentIntent(pendingIntent)
        .setAutoCancel(true)
        .build()

    runCatching { manager.notify(NOTIFICATION_ID_PERMISSION, notification) }
  }

  fun cancelPermissionNotification(context: Context) {
    val manager = context.getSystemService(Context.NOTIFICATION_SERVICE) as? NotificationManager ?: return
    runCatching { manager.cancel(NOTIFICATION_ID_PERMISSION) }
  }
}

object DriveSyncScheduler {
  private const val DRIVE_SYNC_JOB_ID = 4108

  fun schedulePeriodicSync(context: Context) {
    runCatching {
      val scheduler = context.getSystemService(Context.JOB_SCHEDULER_SERVICE) as? JobScheduler ?: return
      if (scheduler.allPendingJobs.any { it.id == DRIVE_SYNC_JOB_ID }) return
      val component = ComponentName(context, DriveSyncJobService::class.java)
      val jobInfo =
        JobInfo.Builder(DRIVE_SYNC_JOB_ID, component)
          .setRequiredNetworkType(JobInfo.NETWORK_TYPE_ANY)
          .setPeriodic(6L * 60L * 60L * 1000L) // Periodic sync every 6 hours when online
          .setPersisted(false)
          .build()
      scheduler.schedule(jobInfo)
    }
  }

  fun cancelPeriodicSync(context: Context) {
    runCatching {
      val scheduler = context.getSystemService(Context.JOB_SCHEDULER_SERVICE) as? JobScheduler ?: return
      scheduler.cancel(DRIVE_SYNC_JOB_ID)
    }
  }
}

class DriveSyncJobService : JobService() {
  private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
  private var activeJob: Job? = null

  override fun onStartJob(params: JobParameters?): Boolean {
    activeJob =
      scope.launch {
        runCatching {
          val settingsRepo = SettingsRepository(applicationContext)
          val settings = settingsRepo.settingsFlow.first()
          if (settings.driveAutoSyncEnabled) {
            val diaries = DiaryRepository(applicationContext).getAllDiariesOnce()
            when (val res = GoogleDriveBackupSyncManager.syncDiariesToDrive(applicationContext, diaries)) {
              is DriveSyncOutcome.Success -> {
                settingsRepo.recordDriveSyncResult(res.syncedAtMs, "synced")
                DriveSyncNotifier.cancelPermissionNotification(applicationContext)
              }
              is DriveSyncOutcome.NeedsConsent -> {
                settingsRepo.recordDriveSyncResult(0L, "needs_permission")
                DriveSyncNotifier.showPermissionNeededNotification(
                  context = applicationContext,
                  isBangla = settings.language == AppLanguage.BN_BD,
                )
              }
              is DriveSyncOutcome.NoInternet -> Unit
              is DriveSyncOutcome.Empty -> Unit
              is DriveSyncOutcome.Failed -> {
                settingsRepo.recordDriveSyncResult(0L, "error")
              }
            }
          }
        }
        jobFinished(params, false)
      }
    return true
  }

  override fun onStopJob(params: JobParameters?): Boolean {
    activeJob?.cancel()
    return true
  }
}
