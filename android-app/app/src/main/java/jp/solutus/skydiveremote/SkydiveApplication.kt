package jp.solutus.skydiveremote

import android.app.Application

class SkydiveApplication : Application() {
    val sessionRepository: SkydiveSessionRepository by lazy {
        SkydiveSessionRepository(this)
    }
}
