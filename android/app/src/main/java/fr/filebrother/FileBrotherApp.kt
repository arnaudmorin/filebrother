package fr.filebrother

import android.app.Application
import android.app.NotificationChannel
import android.app.NotificationManager
import coil3.ImageLoader
import coil3.PlatformContext
import coil3.SingletonImageLoader
import coil3.disk.DiskCache
import coil3.disk.directory
import coil3.memory.MemoryCache
import coil3.network.okhttp.OkHttpNetworkFetcherFactory
import coil3.request.crossfade
import fr.filebrother.data.AppState
import fr.filebrother.data.Prefs
import fr.filebrother.data.Session
import okhttp3.Call
import okhttp3.OkHttpClient
import java.io.IOException

class FileBrotherApp : Application(), SingletonImageLoader.Factory {
    lateinit var prefs: Prefs
        private set
    lateinit var session: Session
    lateinit var lock: fr.filebrother.security.AppLock
        private set

    override fun onCreate() {
        super.onCreate()
        instance = this
        prefs = Prefs(this)
        session = Session(prefs)
        lock = fr.filebrother.security.AppLock(this)
        val nm = getSystemService(NotificationManager::class.java)
        nm.createNotificationChannel(
            NotificationChannel(CHANNEL_TRANSFERS, "Transfers", NotificationManager.IMPORTANCE_LOW)
                .apply { description = "Upload and download progress" }
        )
        nm.createNotificationChannel(
            NotificationChannel(CHANNEL_DONE, "Finished transfers", NotificationManager.IMPORTANCE_DEFAULT)
        )
    }

    override fun newImageLoader(context: PlatformContext): ImageLoader {
        // Images go through whichever pinned, authenticated client is current.
        val delegating = Call.Factory { request ->
            val client: OkHttpClient = (session.state.value as? AppState.Ready)?.api?.client
                ?: throw IOException("Not connected")
            client.newCall(request)
        }
        return ImageLoader.Builder(context)
            .components { add(OkHttpNetworkFetcherFactory(callFactory = { delegating })) }
            .memoryCache { MemoryCache.Builder().maxSizePercent(context, 0.25).build() }
            .diskCache {
                DiskCache.Builder()
                    .directory(context.cacheDir.resolve("thumbs"))
                    .maxSizeBytes(200L * 1024 * 1024)
                    .build()
            }
            .crossfade(true)
            .build()
    }

    companion object {
        const val CHANNEL_TRANSFERS = "transfers"
        const val CHANNEL_DONE = "transfers_done"
        lateinit var instance: FileBrotherApp
            private set
    }
}
