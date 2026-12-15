package jp.solutus.skydiveremote.car

import android.content.Intent
import android.content.pm.ApplicationInfo
import androidx.car.app.CarAppService
import androidx.car.app.Screen
import androidx.car.app.Session
import androidx.car.app.validation.HostValidator
import jp.solutus.skydiveremote.R
import jp.solutus.skydiveremote.SkydiveApplication

/**
 * Android Auto / AARE [CarAppService] entry point for Skydive Remote.
 *
 * Accepts AARE (`net.prototux.aare`) and official Android Auto hosts in release builds
 * via [R.array.car_hosts_allowlist], and all hosts in debuggable builds.
 *
 * When the steering-wheel voice button is pressed in AARE, AARE dispatches
 * [Intent.ACTION_VOICE_COMMAND] to this service; [onCreateScreen] and [onNewIntent]
 * start or toggle car microphone streaming immediately.
 */
class SkydiveCarAppService : CarAppService() {

    override fun createHostValidator(): HostValidator {
        return if ((applicationInfo.flags and ApplicationInfo.FLAG_DEBUGGABLE) != 0) {
            HostValidator.ALLOW_ALL_HOSTS_VALIDATOR
        } else {
            HostValidator.Builder(applicationContext)
                .addAllowedHosts(R.array.car_hosts_allowlist)
                .build()
        }
    }

    override fun onCreateSession(): Session = object : Session() {
        private var mainScreen: SkydiveCarScreen? = null

        override fun onCreateScreen(intent: Intent): Screen {
            val repo = (application as SkydiveApplication).sessionRepository
            val triggeredByVoice = isVoiceTriggerIntent(intent)
            return SkydiveCarScreen(
                carContext = carContext,
                repository = repo,
                startListeningOnCreate = triggeredByVoice
            ).also { mainScreen = it }
        }

        override fun onNewIntent(intent: Intent) {
            if (isVoiceTriggerIntent(intent)) {
                mainScreen?.onVoiceButtonPressed()
            }
        }
    }

    private fun isVoiceTriggerIntent(intent: Intent?): Boolean {
        val action = intent?.action ?: return false
        return action == Intent.ACTION_VOICE_COMMAND || action == Intent.ACTION_ASSIST
    }
}
