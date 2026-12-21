package me.yourschool.wall

import android.app.Application
import me.yourschool.wall.config.WallConfig

/**
 * Module's own Application (runs in the me.yourschool.wall process only,
 * NOT inside the injected QQ process). Initializes MMKV so the Settings UI
 * and the ConfigProvider share one store.
 */
class App : Application() {
    override fun onCreate() {
        super.onCreate()
        WallConfig.init(this)
    }
}
