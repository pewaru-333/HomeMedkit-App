package ru.application.homemedkit

import android.app.Application
import coil3.ImageLoader
import coil3.PlatformContext
import coil3.SingletonImageLoader
import coil3.request.allowRgb565
import coil3.request.crossfade
import me.zhanghai.compose.preference.isDefaultPreferenceFlowAndroidLongSupportEnabled
import ru.application.homemedkit.R.string.*
import ru.application.homemedkit.utils.CHANNEL_ID_EXP
import ru.application.homemedkit.utils.CHANNEL_ID_INTAKES
import ru.application.homemedkit.utils.CHANNEL_ID_PRE
import ru.application.homemedkit.utils.coil.IconMapper
import ru.application.homemedkit.utils.di.AppModule
import ru.application.homemedkit.utils.di.AppModuleInitializer
import ru.application.homemedkit.utils.extensions.createNotificationChannel


class HomeMeds : Application(), SingletonImageLoader.Factory {

    companion object {
        lateinit var app: AppModule
            private set
    }

    override fun onCreate() {
        super.onCreate()
        app = AppModuleInitializer(applicationContext)
        isDefaultPreferenceFlowAndroidLongSupportEnabled = true

        mapOf(
            CHANNEL_ID_INTAKES to channel_intakes_desc,
            CHANNEL_ID_PRE to channel_pre_desc,
            CHANNEL_ID_EXP to channel_exp_desc
        ).forEach { [id, name] -> createNotificationChannel(id, name) }
    }

    override fun newImageLoader(context: PlatformContext) = ImageLoader.Builder(context)
        .components { add(IconMapper(context)) }
        .crossfade(true)
        .diskCache(null)
        .allowRgb565(true)
        .build()
}