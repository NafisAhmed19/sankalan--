package com.example.features.update

import android.Manifest
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.job.JobInfo
import android.app.job.JobParameters
import android.app.job.JobScheduler
import android.app.job.JobService
import android.content.ClipData
import android.content.ClipboardManager
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.util.Base64
import androidx.annotation.Keep
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.OpenInNew
import androidx.compose.material.icons.outlined.CheckCircleOutline
import androidx.compose.material.icons.outlined.ContentCopy
import androidx.compose.material.icons.outlined.ExpandLess
import androidx.compose.material.icons.outlined.ExpandMore
import androidx.compose.material.icons.outlined.NewReleases
import androidx.compose.material.icons.outlined.Shield
import androidx.compose.material.icons.outlined.VerifiedUser
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.minimumInteractiveComponentSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import com.example.BuildConfig
import com.example.MainActivity
import com.example.R
import com.example.core.data.SettingsRepository
import com.example.core.i18n.LocalStrings
import com.example.core.model.AppLanguage
import com.example.ui.theme.LocalSankalanPalette
import com.example.ui.theme.SankalanSpacing
import com.example.ui.theme.SankalanTokens
import com.squareup.moshi.Moshi
import com.squareup.moshi.kotlin.reflect.KotlinJsonAdapterFactory
import java.net.HttpURLConnection
import java.net.URI
import java.net.URL
import java.security.KeyFactory
import java.security.Signature
import java.security.spec.X509EncodedKeySpec
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

@Keep
data class UpdateReleaseManifest(
  val versionCode: Int,
  val versionName: String,
  val changelogEn: String = "",
  val changelogBn: String = "",
  val downloadUrl: String = "",
  val apkSha256: String = "",
  val signingCertSha256: String = "",
  val minSupportedVersionCode: Int = 0,
  val signature: String = "",
)

sealed interface UpdateCheckResult {
  data class UpdateAvailable(val release: UpdateReleaseManifest) : UpdateCheckResult
  data class UpToDate(val currentVersionName: String) : UpdateCheckResult
  data class Failed(val reason: String) : UpdateCheckResult
}

/**
 * Stage 3 Hardened GitHub Releases Update Checker & Auto-Notifier (Option A — Play-Policy compliant):
 * - Pins official repositories & trusted GitHub HTTPS hosts/redirects.
 * - Requires explicit user confirmation before background checks accept custom non-official repos.
 * - Verifies optional/pinned ECDSA P-256 (`SHA256withECDSA`, API 24+ native) manifest signatures
 *   and validates `apkSha256` / `signingCertSha256` metadata without adding `REQUEST_INSTALL_PACKAGES`.
 */
object AppUpdateChecker {
  private val moshi = Moshi.Builder().addLast(KotlinJsonAdapterFactory()).build()
  private val adapter = moshi.adapter(UpdateReleaseManifest::class.java)

  const val TRUSTED_DEFAULT_REPO = "NafisAhmed19/sankalan-releases-"
  val OFFICIAL_REPOS = setOf("NafisAhmed19/sankalan-releases-", "NafisAhmed19/sankalan--")
  val TRUSTED_GITHUB_HOSTS =
    setOf(
      "github.com",
      "objects.githubusercontent.com",
      "release-assets.githubusercontent.com",
      "github-releases.githubusercontent.com",
    )

  /**
   * Optional Base64 X.509 SPKI P-256 public key. When populated alongside CI `MANIFEST_EC_PRIVATE_KEY_PEM`,
   * all release manifests must carry a valid `SHA256withECDSA` signature. While blank, existing unsigned
   * official manifests continue working seamlessly with host pinning and SHA-256 integrity display.
   */
  const val TRUSTED_MANIFEST_PUBLIC_KEY_B64 = ""

  private val GITHUB_SLUG_REGEX = Regex("^[A-Za-z0-9_.-]+/[A-Za-z0-9_.-]+$")
  private val SHA256_HEX_REGEX = Regex("^[A-Fa-f0-9]{64}$")

  fun isSafeHttpsUrl(rawUrl: String): Boolean {
    val clean = rawUrl.trim()
    if (!clean.startsWith("https://", ignoreCase = true)) return false
    return runCatching {
      val uri = URI(clean)
      uri.scheme.equals("https", ignoreCase = true) &&
        !uri.host.isNullOrBlank() &&
        uri.userInfo == null &&
        !uri.rawAuthority.orEmpty().contains('@')
    }.getOrDefault(false)
  }

  fun isTrustedGithubUrl(rawUrl: String): Boolean {
    if (!isSafeHttpsUrl(rawUrl)) return false
    val host = runCatching { URI(rawUrl.trim()).host?.lowercase() }.getOrNull() ?: return false
    return host in TRUSTED_GITHUB_HOSTS || host.endsWith(".githubusercontent.com")
  }

  private fun extractGithubRepoSlugOrNull(clean: String): String? {
    if (!isSafeHttpsUrl(clean)) return null
    val uri = runCatching { URI(clean) }.getOrNull() ?: return null
    if (!uri.host.equals("github.com", ignoreCase = true)) return null
    val path =
      (uri.path ?: "")
        .trim('/')
        .removeSuffix(".git")
    val segments = path.split('/').filter { it.isNotBlank() }
    if (segments.size < 2) return null
    val candidate = "${segments[0]}/${segments[1]}"
    return candidate.takeIf { GITHUB_SLUG_REGEX.matches(it) }
  }

  fun isOfficialRepo(repoOrUrl: String): Boolean {
    val clean = repoOrUrl.trim()
    if (clean.isEmpty()) return true
    val extractedSlug = extractGithubRepoSlugOrNull(clean)
    if (extractedSlug != null) {
      return OFFICIAL_REPOS.any { it.equals(extractedSlug, ignoreCase = true) }
    }
    val slug = clean.trim('/')
    return OFFICIAL_REPOS.any { it.equals(slug, ignoreCase = true) }
  }

  fun resolveEffectiveAutoUpdateRepo(repoOrUrl: String, isCustomConfirmed: Boolean): String {
    return if (isOfficialRepo(repoOrUrl) || isCustomConfirmed) {
      repoOrUrl.trim().ifEmpty { TRUSTED_DEFAULT_REPO }
    } else {
      TRUSTED_DEFAULT_REPO
    }
  }

  fun resolveManifestUrl(repoOrUrl: String): String {
    val clean = repoOrUrl.trim()
    val pastedGithubSlug = extractGithubRepoSlugOrNull(clean)
    val cleanSlug = clean.trim('/')
    return when {
      pastedGithubSlug != null && !clean.contains("/releases/") ->
        "https://github.com/$pastedGithubSlug/releases/latest/download/version.json"
      isSafeHttpsUrl(clean) -> clean
      GITHUB_SLUG_REGEX.matches(cleanSlug) ->
        "https://github.com/$cleanSlug/releases/latest/download/version.json"
      else -> "https://github.com/$TRUSTED_DEFAULT_REPO/releases/latest/download/version.json"
    }
  }

  /**
   * Permanent fixed share URL that always points to the latest GitHub Release page for friends.
   */
  fun resolveFixedReleaseUrl(repoOrUrl: String): String {
    val clean = repoOrUrl.trim()
    val pastedGithubSlug = extractGithubRepoSlugOrNull(clean)
    val cleanSlug = clean.trim('/')
    return when {
      pastedGithubSlug != null && !clean.contains("/releases/") ->
        "https://github.com/$pastedGithubSlug/releases/latest"
      isSafeHttpsUrl(clean) -> {
        if (clean.contains("/releases/latest/download/")) {
          clean.substringBefore("/releases/latest/download/") + "/releases/latest"
        } else {
          clean
        }
      }
      GITHUB_SLUG_REGEX.matches(cleanSlug) -> "https://github.com/$cleanSlug/releases/latest"
      else -> "https://github.com/$TRUSTED_DEFAULT_REPO/releases/latest"
    }
  }

  fun buildSampleManifestJson(
    repoOrUrl: String,
    nextVersionCode: Int,
    nextVersionName: String,
  ): String {
    val releaseBase = resolveFixedReleaseUrl(repoOrUrl)
    return """
      {
        "versionCode": $nextVersionCode,
        "versionName": "$nextVersionName",
        "changelogEn": "New features and improvements in Sankalan-t.",
        "changelogBn": "সংকলন-ৎ এর নতুন ফিচার ও উন্নতি যুক্ত হয়েছে।",
        "downloadUrl": "$releaseBase/download/sankalan-t.apk",
        "apkSha256": "",
        "signingCertSha256": ""
      }
    """.trimIndent()
  }

  fun canonicalSigningPayload(manifest: UpdateReleaseManifest): String {
    val normalizedApk = normalizeSha256OrBlank(manifest.apkSha256)
    val normalizedCert = normalizeSha256OrBlank(manifest.signingCertSha256)
    return "${manifest.versionCode}|${manifest.versionName.trim()}|${manifest.downloadUrl.trim()}|$normalizedApk|$normalizedCert|${manifest.minSupportedVersionCode}"
  }

  fun normalizeSha256OrBlank(raw: String): String =
    raw.trim().replace(":", "").lowercase()

  fun isValidSha256HexOrBlank(raw: String): Boolean {
    val clean = normalizeSha256OrBlank(raw)
    return clean.isEmpty() || SHA256_HEX_REGEX.matches(clean)
  }

  fun verifyManifestSignature(
    manifest: UpdateReleaseManifest,
    publicKeySpkiBase64: String,
  ): Boolean {
    val cleanSig = manifest.signature.trim()
    val cleanKey = publicKeySpkiBase64.trim()
    if (cleanSig.isEmpty() || cleanKey.isEmpty()) return false
    return runCatching {
      val keyBytes = decodeBase64Flexible(cleanKey) ?: return false
      val sigBytes = decodeBase64Flexible(cleanSig) ?: return false
      val pubKey = KeyFactory.getInstance("EC").generatePublic(X509EncodedKeySpec(keyBytes))
      val verifier = Signature.getInstance("SHA256withECDSA")
      verifier.initVerify(pubKey)
      verifier.update(canonicalSigningPayload(manifest).toByteArray(Charsets.UTF_8))
      verifier.verify(sigBytes)
    }.getOrDefault(false)
  }

  private fun decodeBase64Flexible(b64: String): ByteArray? =
    runCatching {
      try {
        Base64.decode(b64, Base64.DEFAULT)
      } catch (_: Throwable) {
        java.util.Base64.getDecoder().decode(b64)
      }
    }.getOrNull()

  fun parseUpdateManifest(
    json: String,
    currentVersionCode: Int,
    currentVersionName: String,
    requireTrustedGithubHost: Boolean = false,
    pinnedPublicKeyB64: String = TRUSTED_MANIFEST_PUBLIC_KEY_B64,
  ): UpdateCheckResult {
    val parsed =
      runCatching { adapter.fromJson(json) }.getOrNull()
        ?: return UpdateCheckResult.Failed("Invalid JSON manifest")
    if (parsed.downloadUrl.isBlank()) {
      return UpdateCheckResult.Failed("Missing downloadUrl")
    }
    if (!isSafeHttpsUrl(parsed.downloadUrl)) {
      return UpdateCheckResult.Failed("Untrusted non-HTTPS downloadUrl")
    }
    if (requireTrustedGithubHost && !isTrustedGithubUrl(parsed.downloadUrl)) {
      return UpdateCheckResult.Failed("Untrusted release download host")
    }
    if (!isValidSha256HexOrBlank(parsed.apkSha256) || !isValidSha256HexOrBlank(parsed.signingCertSha256)) {
      return UpdateCheckResult.Failed("Malformed SHA-256 digest in manifest")
    }
    if (pinnedPublicKeyB64.isNotBlank() && !verifyManifestSignature(parsed, pinnedPublicKeyB64)) {
      return UpdateCheckResult.Failed("Invalid manifest signature")
    }
    return if (parsed.versionCode > currentVersionCode) {
      UpdateCheckResult.UpdateAvailable(parsed)
    } else {
      UpdateCheckResult.UpToDate(currentVersionName)
    }
  }

  suspend fun checkForUpdates(
    repoOrUrl: String,
    currentVersionCode: Int,
    currentVersionName: String,
    allowCustomUnpinnedHost: Boolean = false,
    pinnedPublicKeyB64: String = TRUSTED_MANIFEST_PUBLIC_KEY_B64,
  ): UpdateCheckResult =
    withContext(Dispatchers.IO) {
      var conn: HttpURLConnection? = null
      try {
        val official = isOfficialRepo(repoOrUrl)
        if (!official && !allowCustomUnpinnedHost) {
          return@withContext UpdateCheckResult.Failed("Custom update repo requires explicit confirmation")
        }
        val manifestUrl = resolveManifestUrl(repoOrUrl)
        val requireTrustedHost = official || !allowCustomUnpinnedHost
        if (!isSafeHttpsUrl(manifestUrl)) {
          return@withContext UpdateCheckResult.Failed("HTTPS required")
        }
        if (requireTrustedHost && !isTrustedGithubUrl(manifestUrl)) {
          return@withContext UpdateCheckResult.Failed("Untrusted GitHub update host")
        }
        val url = URL(manifestUrl)
        conn =
          (url.openConnection() as HttpURLConnection).apply {
            requestMethod = "GET"
            connectTimeout = 7000
            readTimeout = 7000
            useCaches = false
            setRequestProperty("Accept", "application/json")
          }
        val code = conn.responseCode
        if (code !in 200..299) {
          return@withContext UpdateCheckResult.Failed("HTTP $code")
        }
        val finalUrl = conn.url.toString()
        if (!isSafeHttpsUrl(finalUrl)) {
          return@withContext UpdateCheckResult.Failed("HTTPS redirect required")
        }
        if (requireTrustedHost && !isTrustedGithubUrl(finalUrl)) {
          return@withContext UpdateCheckResult.Failed("Untrusted redirect target")
        }
        val body =
          conn.inputStream.bufferedReader(Charsets.UTF_8).use { reader ->
            val buf = CharArray(8192)
            val sb = StringBuilder()
            while (sb.length < 262_144) {
              val n = reader.read(buf)
              if (n <= 0) break
              sb.appendRange(buf, 0, n)
            }
            sb.toString()
          }
        parseUpdateManifest(
          json = body,
          currentVersionCode = currentVersionCode,
          currentVersionName = currentVersionName,
          requireTrustedGithubHost = requireTrustedHost,
          pinnedPublicKeyB64 = pinnedPublicKeyB64,
        )
      } catch (t: Throwable) {
        UpdateCheckResult.Failed(t.message ?: "Network error")
      } finally {
        runCatching { conn?.disconnect() }
      }
    }

  fun openReleasePage(context: Context, url: String, allowCustomHost: Boolean = false) {
    val clean = url.trim()
    val allowed = if (allowCustomHost) isSafeHttpsUrl(clean) else isTrustedGithubUrl(clean)
    if (!allowed) return
    val intent = Intent(Intent.ACTION_VIEW, Uri.parse(clean)).apply {
      addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
    }
    runCatching { context.startActivity(intent) }
  }
}

object AppUpdateNotifier {
  private const val CHANNEL_ID = "sankalan_app_updates"
  private const val PREFS_NAME = "sankalan_update_prefs"
  private const val KEY_LAST_NOTIFIED_VERSION = "last_notified_version_code"
  private const val NOTIFICATION_ID = 2026

  fun hasNotificationPermission(context: Context): Boolean {
    return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
      ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS) == PackageManager.PERMISSION_GRANTED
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
            "Sankalan-t App Updates",
            NotificationManager.IMPORTANCE_HIGH,
          ).apply {
            description = "Automatic alerts when a new version of Sankalan-t is published."
          }
        manager.createNotificationChannel(channel)
      }
    }
  }

  fun showUpdateNotificationIfNeeded(
    context: Context,
    release: UpdateReleaseManifest,
    isBangla: Boolean,
    forceNotify: Boolean = false,
    allowCustomHost: Boolean = false,
  ) {
    if (!hasNotificationPermission(context)) return
    val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
    val lastNotified = prefs.getInt(KEY_LAST_NOTIFIED_VERSION, -1)
    if (!forceNotify && release.versionCode <= lastNotified) return

    ensureChannel(context)
    val manager = context.getSystemService(Context.NOTIFICATION_SERVICE) as? NotificationManager ?: return

    val urlAllowed =
      if (allowCustomHost) AppUpdateChecker.isSafeHttpsUrl(release.downloadUrl)
      else AppUpdateChecker.isTrustedGithubUrl(release.downloadUrl)
    val targetIntent =
      if (urlAllowed) {
        Intent(Intent.ACTION_VIEW, Uri.parse(release.downloadUrl.trim())).apply {
          addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
      } else {
        Intent(context, MainActivity::class.java).apply {
          addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP)
        }
      }
    val pendingIntent =
      PendingIntent.getActivity(
        context,
        NOTIFICATION_ID,
        targetIntent,
        PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
      )

    val title =
      if (isBangla) "সংকলন-ৎ নতুন ভার্সন v${release.versionName} এসেছে!"
      else "Sankalan-t v${release.versionName} Update Available"
    val body =
      if (isBangla) {
        release.changelogBn.ifBlank { release.changelogEn }.ifBlank { "নতুন ফিচার পেতে ট্যাপ করে আপডেট করে নিন।" }
      } else {
        release.changelogEn.ifBlank { release.changelogBn }.ifBlank { "Tap to download and install the latest version." }
      }

    val notification =
      androidx.core.app.NotificationCompat.Builder(context, CHANNEL_ID)
        .setSmallIcon(R.mipmap.ic_launcher)
        .setContentTitle(title)
        .setContentText(body)
        .setStyle(androidx.core.app.NotificationCompat.BigTextStyle().bigText(body))
        .setPriority(androidx.core.app.NotificationCompat.PRIORITY_HIGH)
        .setContentIntent(pendingIntent)
        .setAutoCancel(true)
        .build()

    runCatching {
      manager.notify(NOTIFICATION_ID, notification)
      prefs.edit().putInt(KEY_LAST_NOTIFIED_VERSION, release.versionCode).apply()
    }
  }

  fun clearIfUpToDate(context: Context, currentVersionCode: Int) {
    runCatching {
      val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
      val lastNotified = prefs.getInt(KEY_LAST_NOTIFIED_VERSION, -1)
      if (lastNotified > 0 && currentVersionCode >= lastNotified) {
        val manager = context.getSystemService(Context.NOTIFICATION_SERVICE) as? NotificationManager
        manager?.cancel(NOTIFICATION_ID)
      }
    }
  }
}

object AppUpdateScheduler {
  private const val UPDATE_JOB_ID = 4107

  fun schedulePeriodicCheck(context: Context) {
    runCatching {
      val scheduler = context.getSystemService(Context.JOB_SCHEDULER_SERVICE) as? JobScheduler ?: return
      if (scheduler.allPendingJobs.any { it.id == UPDATE_JOB_ID }) return
      val component = ComponentName(context, AppUpdateJobService::class.java)
      val jobInfo =
        JobInfo.Builder(UPDATE_JOB_ID, component)
          .setRequiredNetworkType(JobInfo.NETWORK_TYPE_ANY)
          .setPeriodic(12L * 60L * 60L * 1000L) // Check automatically every 12h when online
          .setPersisted(false)
          .build()
      scheduler.schedule(jobInfo)
    }
  }
}

class AppUpdateJobService : JobService() {
  private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
  private var activeJob: Job? = null

  override fun onStartJob(params: JobParameters?): Boolean {
    activeJob =
      scope.launch {
        runCatching {
          val settings = SettingsRepository(applicationContext).settingsFlow.first()
          val effectiveRepo =
            AppUpdateChecker.resolveEffectiveAutoUpdateRepo(
              repoOrUrl = settings.githubUpdateRepo,
              isCustomConfirmed = settings.isCustomUpdateRepoConfirmed,
            )
          val allowCustom =
            settings.isCustomUpdateRepoConfirmed && !AppUpdateChecker.isOfficialRepo(effectiveRepo)
          val res =
            AppUpdateChecker.checkForUpdates(
              repoOrUrl = effectiveRepo,
              currentVersionCode = BuildConfig.VERSION_CODE,
              currentVersionName = BuildConfig.VERSION_NAME,
              allowCustomUnpinnedHost = allowCustom,
            )
          if (res is UpdateCheckResult.UpdateAvailable) {
            AppUpdateNotifier.showUpdateNotificationIfNeeded(
              context = applicationContext,
              release = res.release,
              isBangla = settings.language == AppLanguage.BN_BD,
              allowCustomHost = allowCustom,
            )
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

@Composable
fun UpdateAvailableDialog(
  release: UpdateReleaseManifest,
  language: AppLanguage,
  allowCustomHost: Boolean = false,
  onDismiss: () -> Unit,
) {
  val strings = LocalStrings.current
  val palette = LocalSankalanPalette.current
  val context = LocalContext.current
  var copiedDigest by remember { mutableStateOf(false) }
  var showVerifyDetails by remember { mutableStateOf(false) }
  val notes =
    if (language == AppLanguage.BN_BD) {
      release.changelogBn.ifBlank { release.changelogEn }
    } else {
      release.changelogEn.ifBlank { release.changelogBn }
    }
  val isTrustedHost = AppUpdateChecker.isTrustedGithubUrl(release.downloadUrl)
  val normalizedSha = AppUpdateChecker.normalizeSha256OrBlank(release.apkSha256)

  AlertDialog(
    onDismissRequest = onDismiss,
    containerColor = palette.cardSurface,
    titleContentColor = palette.textPrimary,
    textContentColor = palette.textSecondary,
    icon = { Icon(Icons.Outlined.NewReleases, contentDescription = null, tint = palette.goldAccent) },
    title = { Text("${strings.updateAvailableTitle} (v${release.versionName})") },
    text = {
      Column(verticalArrangement = Arrangement.spacedBy(SankalanSpacing.sm)) {
        if (isTrustedHost) {
          Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(6.dp),
          ) {
            Icon(
              imageVector = Icons.Outlined.VerifiedUser,
              contentDescription = null,
              tint = palette.goldAccent,
              modifier = Modifier.size(16.dp),
            )
            Text(
              text = strings.updateOfficialSourceBadge,
              style = MaterialTheme.typography.labelSmall,
              color = palette.goldAccent,
            )
          }
        }
        Surface(
          shape = MaterialTheme.shapes.small,
          color = palette.shelfSurface.copy(alpha = 0.85f),
          border = BorderStroke(1.dp, palette.borderGold.copy(alpha = 0.55f)),
          modifier = Modifier.fillMaxWidth().testTag("update_in_place_badge"),
        ) {
          Row(
            modifier = Modifier.padding(horizontal = 10.dp, vertical = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
          ) {
            Icon(
              imageVector = Icons.Outlined.Shield,
              contentDescription = null,
              tint = palette.goldAccent,
              modifier = Modifier.size(16.dp),
            )
            Text(
              text = strings.updateInPlaceSafeBadge,
              style = MaterialTheme.typography.labelSmall,
              color = palette.textPrimary,
            )
          }
        }
        if (notes.isNotBlank()) {
          Text(notes, style = MaterialTheme.typography.bodyMedium, color = palette.textPrimary)
        }
        if (normalizedSha.isNotEmpty()) {
          Row(
            modifier =
              Modifier
                .fillMaxWidth()
                .minimumInteractiveComponentSize()
                .clickable { showVerifyDetails = !showVerifyDetails }
                .padding(vertical = 2.dp)
                .testTag("update_verify_details_toggle"),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween,
          ) {
            Text(
              text = strings.updateVerifyDetailsToggle,
              style = MaterialTheme.typography.labelSmall,
              color = palette.textSecondary,
            )
            Icon(
              imageVector = if (showVerifyDetails) Icons.Outlined.ExpandLess else Icons.Outlined.ExpandMore,
              contentDescription = strings.updateVerifyDetailsToggle,
              tint = palette.goldAccent,
              modifier = Modifier.size(18.dp),
            )
          }
          AnimatedVisibility(visible = showVerifyDetails) {
            Surface(
              shape = MaterialTheme.shapes.small,
              color = palette.shelfSurface,
              border = BorderStroke(1.dp, palette.borderSubtle),
              modifier = Modifier.fillMaxWidth(),
            ) {
              Column(
                modifier = Modifier.padding(SankalanSpacing.sm),
                verticalArrangement = Arrangement.spacedBy(6.dp),
              ) {
                Text(
                  text = strings.updateApkSha256Label,
                  style = MaterialTheme.typography.labelSmall,
                  color = palette.goldAccent,
                )
                Text(
                  text = normalizedSha,
                  style = MaterialTheme.typography.labelSmall,
                  color = palette.textSecondary,
                  maxLines = 2,
                  overflow = TextOverflow.Ellipsis,
                )
                OutlinedButton(
                  onClick = {
                    val cm = context.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager
                    cm?.setPrimaryClip(ClipData.newPlainText("APK SHA-256", normalizedSha))
                    copiedDigest = true
                  },
                  border = BorderStroke(1.dp, palette.borderSubtle),
                  shape = MaterialTheme.shapes.small,
                  modifier = Modifier.minimumInteractiveComponentSize().testTag("update_copy_sha256_btn"),
                ) {
                  Icon(
                    imageVector = if (copiedDigest) Icons.Outlined.CheckCircleOutline else Icons.Outlined.ContentCopy,
                    contentDescription = null,
                    tint = palette.goldAccent,
                    modifier = Modifier.size(14.dp),
                  )
                  Spacer(modifier = Modifier.width(6.dp))
                  Text(
                    text = if (copiedDigest) strings.updateSha256CopiedMsg else strings.updateCopySha256Btn,
                    style = MaterialTheme.typography.labelSmall,
                    color = palette.textPrimary,
                  )
                }
              }
            }
          }
        }
      }
    },
    confirmButton = {
      Button(
        onClick = {
          AppUpdateChecker.openReleasePage(context, release.downloadUrl, allowCustomHost = allowCustomHost)
          onDismiss()
        },
        colors =
          ButtonDefaults.buttonColors(
            containerColor = palette.goldAccent,
            contentColor = SankalanTokens.Walnut900,
          ),
        modifier = Modifier.testTag("update_download_open_btn"),
      ) {
        Icon(Icons.AutoMirrored.Outlined.OpenInNew, contentDescription = null, modifier = Modifier.size(16.dp))
        Spacer(modifier = Modifier.width(6.dp))
        Text(strings.updateDownloadButton)
      }
    },
    dismissButton = {
      TextButton(onClick = onDismiss) { Text(strings.closeLabel, color = palette.textSecondary) }
    },
  )
}
