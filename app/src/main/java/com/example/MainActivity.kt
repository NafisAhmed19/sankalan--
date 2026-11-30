package com.example

import android.content.Intent
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.runtime.mutableIntStateOf
import com.example.app.SankalanApp
import com.example.features.backup.DriveSyncNotifier

class MainActivity : ComponentActivity() {
  private val driveSyncPromptCount = mutableIntStateOf(0)

  override fun onCreate(savedInstanceState: Bundle?) {
    super.onCreate(savedInstanceState)
    handleIntent(intent)
    enableEdgeToEdge()
    setContent {
      SankalanApp(
        driveSyncPromptTrigger = driveSyncPromptCount.intValue,
        onConsumeDriveSyncPrompt = { driveSyncPromptCount.intValue = 0 },
      )
    }
  }

  override fun onNewIntent(intent: Intent) {
    super.onNewIntent(intent)
    setIntent(intent)
    handleIntent(intent)
  }

  private fun handleIntent(intent: Intent?) {
    if (intent?.getBooleanExtra(DriveSyncNotifier.EXTRA_DRIVE_SYNC_PROMPT, false) == true) {
      driveSyncPromptCount.intValue += 1
      intent.removeExtra(DriveSyncNotifier.EXTRA_DRIVE_SYNC_PROMPT)
    }
  }
}
