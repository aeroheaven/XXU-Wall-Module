package me.yourschool.wall.hook

import android.app.Application
import me.yourschool.wall.util.Log
import me.yourschool.wall.util.Toast

/**
 * Base class for all functional managers.
 * Pattern borrowed from XAutoDaily's BaseFunction:
 * - init() performs reflection/class lookup
 * - If init fails, isInit=false → all calls gracefully skip
 * - User is notified via Toast + logcat, no crash.
 */
abstract class BaseFunction(protected val app: Application) {

    var isInit: Boolean = false
        private set

    abstract val name: String

    init {
        runCatching {
            init()
            isInit = true
            Log.i("[$name] initialized successfully")
        }.onFailure { e ->
            isInit = false
            Log.e("[$name] init FAILED", e)
            Toast.show(app, "Wall: $name 初始化失败\n${e.message}")
        }
    }

    /**
     * Override to perform reflection, class lookup, service binding.
     * Throw exception to signal failure → graceful degradation.
     */
    protected abstract fun init()
}
