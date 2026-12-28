package ru.rubirds.app

import android.app.Application
import ru.rubirds.app.data.local.RuBirdsDatabase
import ru.rubirds.app.data.remote.NetworkModule
import ru.rubirds.app.data.remote.RuBirdsApi
import ru.rubirds.app.data.repository.RuBirdsRepository
import ru.rubirds.app.map.OfflineMapDownloader
import ru.rubirds.app.security.PrefsStore
import ru.rubirds.app.security.SessionStore

class AppContainer(app: Application) {
    val sessionStore = SessionStore(app)
    val prefsStore = PrefsStore(app)
    val db = RuBirdsDatabase.getInstance(app)
    val okHttp = NetworkModule.createOkHttp(sessionStore)
    val api: RuBirdsApi = NetworkModule.createApi(okHttp)
    val repository = RuBirdsRepository(app, db, api, sessionStore, prefsStore)
    val mapDownloader = OfflineMapDownloader(app, db.offlineMapDao())
}

class RuBirdsApp : Application() {
    lateinit var container: AppContainer
        private set

    override fun onCreate() {
        super.onCreate()
        ru.rubirds.app.voice.VoiceDiag.init(this)
        container = AppContainer(this)
        container.mapDownloader.configureOsmDroid()
        container.mapDownloader.resetStaleDownloads()
    }
}
