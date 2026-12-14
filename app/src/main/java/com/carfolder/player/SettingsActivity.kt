package com.carfolder.player

import android.app.Activity
import android.content.ActivityNotFoundException
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.os.PowerManager
import android.provider.Settings
import android.widget.Toast
import com.carfolder.player.databinding.ActivitySettingsBinding

class SettingsActivity : Activity() {

    private lateinit var binding: ActivitySettingsBinding
    private lateinit var prefs: PlayerPreferences

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        prefs = PlayerPreferences(this)
        binding = ActivitySettingsBinding.inflate(layoutInflater)
        setContentView(binding.root)

        binding.back.setOnClickListener { finish() }
        binding.rescan.setOnClickListener { returnToPlayer(MainActivity.ACTION_RESCAN) }
        binding.restart.setOnClickListener {
            // MainActivity is stopped and unbound here, so this really destroys the service.
            stopPlayback()
            returnToPlayer(MainActivity.ACTION_RESTARTED)
        }
        binding.exit.setOnClickListener {
            stopPlayback()
            finishAffinity()
        }
        binding.chooseRoot.setOnClickListener {
            launch(Intent(Intent.ACTION_OPEN_DOCUMENT_TREE), REQUEST_ROOT)
        }

        binding.autoPlay.isChecked = prefs.autoPlay
        binding.autoPlay.setOnCheckedChangeListener { _, on -> prefs.autoPlay = on }
        binding.longPress.isChecked = prefs.longPressFolders
        binding.longPress.setOnCheckedChangeListener { _, on -> prefs.longPressFolders = on }
        binding.autoAdvance.isChecked = prefs.autoAdvance
        binding.autoAdvance.setOnCheckedChangeListener { _, on -> prefs.autoAdvance = on }
        binding.remember.isChecked = prefs.rememberPosition
        binding.remember.setOnCheckedChangeListener { _, on -> prefs.rememberPosition = on }

        binding.delayMinus.setOnClickListener { stepDelay(-1) }
        binding.delayPlus.setOnClickListener { stepDelay(1) }
        binding.battery.setOnClickListener { requestBatteryExemption() }
    }

    override fun onResume() {
        super.onResume()
        render()
    }

    /** The service saves the track and position in onDestroy. */
    private fun stopPlayback() {
        stopService(Intent(this, PlaybackService::class.java))
    }

    private fun returnToPlayer(action: String) {
        val intent = Intent(this, MainActivity::class.java)
            .setAction(action)
            .addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP)
        startActivity(intent)
        finish()
    }

    private fun stepDelay(step: Int) {
        val index = DELAYS.indexOf(prefs.startupDelaySec).coerceAtLeast(0)
        prefs.startupDelaySec = DELAYS[(index + step).coerceIn(0, DELAYS.lastIndex)]
        render()
    }

    private fun render() {
        binding.rootPath.text = prefs.rootUri?.let { Uri.decode(it.lastPathSegment) }
            ?: getString(R.string.not_set)
        binding.delayValue.text = getString(R.string.seconds, prefs.startupDelaySec)
        val exempt = getSystemService(PowerManager::class.java).isIgnoringBatteryOptimizations(packageName)
        binding.battery.isEnabled = !exempt
        binding.battery.setText(if (exempt) R.string.battery_ok else R.string.battery_allow)
    }

    private fun requestBatteryExemption() {
        val intent = Intent(
            Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS,
            Uri.parse("package:$packageName"),
        )
        launch(intent, REQUEST_BATTERY)
    }

    private fun launch(intent: Intent, request: Int) {
        try {
            startActivityForResult(intent, request)
        } catch (e: ActivityNotFoundException) {
            Toast.makeText(this, R.string.no_picker, Toast.LENGTH_LONG).show()
        }
    }

    @Deprecated("Deprecated in Java")
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        val uri = data?.data
        if (requestCode != REQUEST_ROOT || resultCode != RESULT_OK || uri == null) return
        contentResolver.takePersistableUriPermission(uri, Intent.FLAG_GRANT_READ_URI_PERMISSION)
        // MainActivity notices the new root when it returns and reloads.
        prefs.rootUri = uri
        render()
    }

    private companion object {
        const val REQUEST_ROOT = 1
        const val REQUEST_BATTERY = 2
        val DELAYS = listOf(0, 3, 5, 8)
    }
}
