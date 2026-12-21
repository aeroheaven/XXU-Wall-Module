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
 *
 * NOTE: the base constructor runs BEFORE the subclass's `val name` is assigned,
 * so init is kicked off by the subclass via startInit() after name exists —
 * otherwise $name would be "null" in the toast.
 */
abstract class BaseFunction(protected val app: Application) {

    var isInit: Boolean = false
        private set

    private var initStarted: Boolean = false

    abstract val name: String

    /**
     * Called from the subclass AFTER its `name` field is initialized (the base
     * constructor runs before subclass fields exist, so an init-block here would
     * see name == null).
     */
    protected fun startInit() {
        if (initStarted) return
        initStarted = true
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
