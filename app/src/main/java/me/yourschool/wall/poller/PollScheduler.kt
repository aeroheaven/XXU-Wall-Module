package me.yourschool.wall.poller

import android.app.Application
import me.yourschool.wall.config.WallConfig
import me.yourschool.wall.inbox.InboxClient
import me.yourschool.wall.processor.ManualPublish
import me.yourschool.wall.util.Log
import java.util.concurrent.Executors
import java.util.concurrent.ScheduledFuture
import java.util.concurrent.TimeUnit
import kotlin.random.Random

/**
 * M6: In-process scheduler. No persistent Service; runs on a daemon thread
 * while QQ's main process is alive. If killed, restarts on next launch.
 *
 * Responsibilities:
 *   - Periodically pull pending submissions
 *   - Hand each to a SubmissionProcessor (publishing)
 *   - Apply randomized publish interval (40–120s default)
 *   - Apply daily quota
 *   - Backoff on failure
 *   - Detect p_skey expiry (PublishResult.CookieExpired) → pause + notify
 */
class PollScheduler(
    private val app: Application,
    private val processor: me.yourschool.wall.processor.SubmissionProcessor
) {

    private val executor = Executors.newScheduledThreadPool(2)
    @Volatile private var running = false
    private var pollTask: ScheduledFuture<*>? = null
    private var publishTask: ScheduledFuture<*>? = null

    @Volatile private var lastPublishTs = 0L
    @Volatile private var publishedToday = 0
    @Volatile private var lastResetDay = ""

    @Volatile private var pausedForCookie = false
    @Volatile private var backoffUntil = 0L

    fun start() {
        if (running) return
        running = true
        // 1) poll pending every 2 minutes
        // Poll loop: nothing to fetch (inbox is fed live by MsgIntake); just log depth.
        pollTask = executor.scheduleWithFixedDelay({ safe { pollTick() } }, 30, 60, TimeUnit.SECONDS)
        // 2) publish loop, randomized interval
        publishTask = executor.schedule({ safe { publishTick() } }, 5, TimeUnit.SECONDS)
        Log.i("[PollScheduler] Started")
    }

    fun stop() {
        running = false
        pollTask?.cancel(false); publishTask?.cancel(false)
        executor.shutdownNow()
        Log.i("[PollScheduler] Stopped")
    }

    private fun safe(block: () -> Unit) {
        runCatching(block).onFailure { Log.e("[PollScheduler] tick crash", it) }
    }

    private fun pollTick() {
        if (!running) return
        resetDayIfNeeded()
        // Inbox depth is now driven by MsgIntake (private chat); publishTick drains it.
        val depth = me.yourschool.wall.inbox.InboxClient.countPending(app)
        if (depth > 0) Log.d("[PollScheduler] inbox pending=$depth")
    }

    private fun publishTick() {
        if (!running) return
        resetDayIfNeeded()

        // Manual mode: don't auto-publish, but still honor explicit UI/chat requests.
        if (!WallConfig.autoPublish) {
            if (ManualPublish.hasPending() ||
                InboxClient.takePublishRequests(app).also { it.forEach { id -> ManualPublish.trigger(id) } }.isNotEmpty()) {
                // fall through to process
            } else {
                scheduleNext(30); return
            }
        }

        // Quota
        if (publishedToday >= WallConfig.dailyLimit) {
            Log.i("[PollScheduler] Daily limit ${WallConfig.dailyLimit} reached, sleeping until tomorrow")
            scheduleNext(60); return
        }

        // Rate limit
        val minS = WallConfig.publishIntervalMinSec
        val maxS = WallConfig.publishIntervalMaxSec
        val now = System.currentTimeMillis()
        val elapsedSec = (now - lastPublishTs) / 1000L
        if (lastPublishTs != 0L && elapsedSec < minS) {
            scheduleNext(minS - elapsedSec); return
        }

        val work = processor.processOne()
        when (work) {
            is me.yourschool.wall.processor.WorkOutcome.Published -> {
                publishedToday++
                lastPublishTs = System.currentTimeMillis()
                backoffUntil = 0L
                // random next interval
                val delay = Random.nextInt(minS, maxS + 1).toLong()
                scheduleNext(delay)
            }
            is me.yourschool.wall.processor.WorkOutcome.CookieExpired -> {
                pausedForCookie = true
                me.yourschool.wall.util.Toast.show(app,
                    "Wall: p_skey 过期，请打开 QQ 空间刷新后模块将自动恢复")
                scheduleNext(60)
            }
            is me.yourschool.wall.processor.WorkOutcome.Failed -> {
                val b = computeBackoff(work.attempts)
                backoffUntil = System.currentTimeMillis() + b
                Log.w("[PollScheduler] Failed attempt=${work.attempts}, backoff=${b/1000}s")
                scheduleNext(b / 1000)
            }
            me.yourschool.wall.processor.WorkOutcome.Nothing -> {
                if (pausedForCookie && processor.tryResumeIfCookieValid()) {
                    pausedForCookie = false
                    Log.i("[PollScheduler] Cookie back, resuming")
                }
                scheduleNext(20)
            }
        }
    }

    private fun scheduleNext(seconds: Long) {
        if (!running) return
        publishTask?.cancel(false)
        publishTask = executor.schedule({ safe { publishTick() } },
            seconds.coerceAtLeast(5), TimeUnit.SECONDS)
    }

    private fun resetDayIfNeeded() {
        val today = java.text.SimpleDateFormat("yyyyMMdd", java.util.Locale.US).format(java.util.Date())
        if (today != lastResetDay) { lastResetDay = today; publishedToday = 0 }
    }

    private fun computeBackoff(attempts: Int): Long {
        // exponential capped at 30 min
        val base = (1L shl attempts.coerceAtMost(6)) * 1000L
        return base.coerceAtMost(30L * 60_000L)
    }
}
