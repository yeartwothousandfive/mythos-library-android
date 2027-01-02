package com.mythos.library

import android.app.Application
import android.app.NotificationChannel
import android.app.NotificationManager
import android.os.Build
import androidx.hilt.work.HiltWorkerFactory
import androidx.work.Configuration
import coil3.EventListener
import coil3.ImageLoader
import coil3.PlatformContext
import coil3.SingletonImageLoader
import coil3.network.okhttp.OkHttpNetworkFetcherFactory
import coil3.request.ErrorResult
import coil3.request.ImageRequest
import com.mythos.library.core.common.shortMessage
import com.mythos.library.core.logging.AppLogger
import com.mythos.library.core.logging.LogRedactor
import com.mythos.library.core.network.ImageClient
import dagger.hilt.android.HiltAndroidApp
import okhttp3.OkHttpClient
import javax.inject.Inject

@HiltAndroidApp
class MythosApp :
    Application(),
    Configuration.Provider,
    SingletonImageLoader.Factory {
    @Inject
    lateinit var workerFactory: HiltWorkerFactory

    @Inject
    @ImageClient
    lateinit var imageClient: OkHttpClient

    @Inject
    lateinit var appLogger: AppLogger

    override val workManagerConfiguration: Configuration
        get() =
            Configuration
                .Builder()
                .setWorkerFactory(workerFactory)
                .build()

    override fun onCreate() {
        super.onCreate()
        appLogger.installCrashHandler()
        appLogger.i(
            "App",
            "Started Mythos Library v${BuildConfig.VERSION_NAME} (API ${Build.VERSION.SDK_INT}, ${Build.MANUFACTURER} ${Build.MODEL})",
        )
        createNotificationChannels()
    }

    override fun newImageLoader(context: PlatformContext): ImageLoader =
        ImageLoader
            .Builder(context)
            .components {
                add(OkHttpNetworkFetcherFactory(callFactory = { imageClient }))
            }.eventListener(
                object : EventListener() {
                    override fun onError(
                        request: ImageRequest,
                        result: ErrorResult,
                    ) {
                        val target = LogRedactor.sanitizeUrl(request.data.toString())
                        val err = result.throwable
                        appLogger.w(
                            "Covers",
                            "Image load failed ($target): ${err.shortMessage()}",
                        )
                    }
                },
            ).build()

    private fun createNotificationChannels() {
        val channel =
            NotificationChannel(
                CHANNEL_TRANSFERS,
                getString(R.string.notification_channel_transfers),
                NotificationManager.IMPORTANCE_LOW,
            ).apply {
                description = getString(R.string.notification_channel_transfers_desc)
            }
        val manager = getSystemService(NotificationManager::class.java)
        manager?.createNotificationChannel(channel)
    }

    companion object {
        const val CHANNEL_TRANSFERS = "mythos_transfers"
    }
}
