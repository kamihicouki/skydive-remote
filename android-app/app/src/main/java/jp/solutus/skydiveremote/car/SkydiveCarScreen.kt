package jp.solutus.skydiveremote.car

import android.os.Handler
import android.os.Looper
import androidx.car.app.AppManager
import androidx.car.app.CarContext
import androidx.car.app.CarToast
import androidx.car.app.Screen
import androidx.car.app.model.Action
import androidx.car.app.model.ActionStrip
import androidx.car.app.model.CarColor
import androidx.car.app.model.CarIcon
import androidx.car.app.model.Template
import androidx.car.app.navigation.model.NavigationTemplate
import androidx.core.graphics.drawable.IconCompat
import androidx.lifecycle.DefaultLifecycleObserver
import androidx.lifecycle.LifecycleOwner
import jp.solutus.skydiveremote.R
import jp.solutus.skydiveremote.SkydiveSessionRepository
import jp.solutus.skydiveremote.network.ConnectionStatus
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.launch

/**
 * Main Android Auto / AARE screen for Skydive Remote.
 *
 * Uses [NavigationTemplate] backed by [SkydiveSurfaceRenderer] so the full car screen shows the
 * live MacBook display while a compact [ActionStrip] exposes mic toggle, follow-mode switching,
 * and reconnect controls. Pressing the steering-wheel voice button invokes [onVoiceButtonPressed]
 * to start/stop car microphone transmission to MacBook.
 */
class SkydiveCarScreen(
    carContext: CarContext,
    private val repository: SkydiveSessionRepository,
    startListeningOnCreate: Boolean = false
) : Screen(carContext) {

    private val mainHandler = Handler(Looper.getMainLooper())
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val surfaceRenderer = SkydiveSurfaceRenderer(repository)
    private val audioUploader = CarAudioUploader(carContext, repository) { active, statusText ->
        mainHandler.post {
            if (!statusText.isNullOrBlank()) {
                CarToast.makeText(carContext, statusText, CarToast.LENGTH_SHORT).show()
            }
            surfaceRenderer.renderFrame()
            invalidate()
        }
    }

    private var pendingVoiceStart = startListeningOnCreate

    init {
        lifecycle.addObserver(object : DefaultLifecycleObserver {
            override fun onCreate(owner: LifecycleOwner) {
                carContext.getCarService(AppManager::class.java).setSurfaceCallback(surfaceRenderer)
                repository.onCarSessionStarted()
                observeState()
            }

            override fun onStart(owner: LifecycleOwner) {
                repository.connectIfNeeded()
                if (pendingVoiceStart) {
                    pendingVoiceStart = false
                    mainHandler.post { startListening() }
                }
            }

            override fun onStop(owner: LifecycleOwner) {
                audioUploader.stop()
            }

            override fun onDestroy(owner: LifecycleOwner) {
                audioUploader.destroy()
                runCatching {
                    carContext.getCarService(AppManager::class.java).setSurfaceCallback(null)
                }
                surfaceRenderer.destroy()
                repository.onCarSessionStopped()
                scope.cancel()
            }
        })
    }

    private fun observeState() {
        scope.launch {
            repository.connectionStatus.collectLatest {
                invalidate()
            }
        }
        scope.launch {
            repository.followMode.collectLatest {
                surfaceRenderer.renderFrame()
                invalidate()
            }
        }
        scope.launch {
            repository.isPttHeld.collectLatest {
                surfaceRenderer.renderFrame()
                invalidate()
            }
        }
        scope.launch {
            repository.selectedVoiceTarget.collectLatest {
                surfaceRenderer.renderFrame()
                invalidate()
            }
        }
        scope.launch {
            repository.micTriggerMode.collectLatest {
                surfaceRenderer.renderFrame()
                invalidate()
            }
        }
        scope.launch {
            repository.macActiveTarget.collectLatest {
                surfaceRenderer.renderFrame()
            }
        }
    }

    fun onVoiceButtonPressed() {
        mainHandler.post {
            if (audioUploader.isActive) {
                audioUploader.stop()
            } else {
                startListening()
            }
        }
    }

    private fun startListening() {
        repository.connectIfNeeded()
        audioUploader.start()
        invalidate()
    }

    override fun onGetTemplate(): Template {
        val isRecording = audioUploader.isActive
        val status = repository.connectionStatus.value

        val micIconBuilder = CarIcon.Builder(
            IconCompat.createWithResource(
                carContext,
                if (isRecording) R.drawable.ic_car_mic_stop else R.drawable.ic_car_mic
            )
        )
        if (isRecording) {
            micIconBuilder.setTint(CarColor.RED)
        }

        val micAction = Action.Builder()
            .setTitle(if (isRecording) "送信停止" else "話す")
            .setIcon(micIconBuilder.build())
            .setOnClickListener {
                onVoiceButtonPressed()
            }
            .build()

        val followAction = Action.Builder()
            .setIcon(
                CarIcon.Builder(
                    IconCompat.createWithResource(carContext, R.drawable.ic_car_follow)
                ).build()
            )
            .setOnClickListener {
                val next = repository.cycleFollowMode()
                CarToast.makeText(carContext, next.buttonLabel, CarToast.LENGTH_SHORT).show()
                surfaceRenderer.renderFrame()
                invalidate()
            }
            .build()

        val actionStripBuilder = ActionStrip.Builder()
            .addAction(micAction)
            .addAction(followAction)

        if (status != ConnectionStatus.CONNECTED) {
            val reconnectAction = Action.Builder()
                .setTitle("再接続")
                .setIcon(
                    CarIcon.Builder(
                        IconCompat.createWithResource(carContext, R.drawable.ic_car_refresh)
                    ).build()
                )
                .setOnClickListener {
                    repository.connect()
                    CarToast.makeText(carContext, "MacBookへ再接続します", CarToast.LENGTH_SHORT).show()
                }
                .build()
            actionStripBuilder.addAction(reconnectAction)
        } else {
            val skydiveAction = Action.Builder()
                .setTitle("⌃Space")
                .setOnClickListener {
                    repository.triggerToggleSkydive()
                    CarToast.makeText(carContext, "⌃Space を送信", CarToast.LENGTH_SHORT).show()
                }
                .build()
            actionStripBuilder.addAction(skydiveAction)
        }

        return NavigationTemplate.Builder()
            .setActionStrip(actionStripBuilder.build())
            .build()
    }
}
