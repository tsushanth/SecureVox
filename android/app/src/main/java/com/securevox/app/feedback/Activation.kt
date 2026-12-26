package com.securevox.app.feedback

import android.content.Context
import android.os.Build
import com.securevox.app.BuildConfig
import com.kreativekoala.usersignal.CounterEvent
import com.kreativekoala.usersignal.FormFamily
import com.kreativekoala.usersignal.LifecycleEvent
import com.kreativekoala.usersignal.Payload
import com.kreativekoala.usersignal.TransportResult
import com.kreativekoala.usersignal.Transports
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.TimeZone
import java.util.concurrent.Executors

/**
 * Does a new install reach the core action? Two id-free, once-per-install counters (owner Yes 2026-12-25, dashboard row 26):
 *  - `act_first_open`: the first open of a fresh install.
 *  - `act_core_done`: the first time the core action (a finished transcription) finished on that install.
 * Installs that existed before this tracking shipped send `act_first_open_upd` / `act_core_done_upd` instead, so the new-user
 * funnel is not mixed with old users. Each name is sent at most once per install, so a day's count is a number of installs.
 *
 * Same endpoint and key as [ExitFeedback] (Supabase app_lifecycle.prompt_counters, family pulse, event shown). The body holds
 * the counter name, the day and the device facts from WireExtras (device_model, sdk_int, installer, is_test_lab, prtest,
 * robot_suspect) for robot filtering: no install id, no version, no content. Debug builds send nothing; robots and non-Play
 * installs are tagged ".robot" on the trigger. A send that fails for a network reason stays pending and is retried on the next
 * app start, so offline first opens are not lost.
 */
object Activation {
    const val FIRST_OPEN = "act_first_open"
    const val CORE_DONE = "act_core_done"
    private const val PREFS = "activation_counters"

    /** Storage the [Tracker] needs: one string per key. */
    interface Store {
        fun get(key: String): String?
        fun put(key: String, value: String)
    }

    /** Pure once-per-install logic (unit tested). [send] returns true when the item is done (sent or refused for good). */
    class Tracker(private val store: Store, private val send: (String) -> Boolean) {
        /** Decides once whether this install is fresh (installed with this tracking) or an older install that updated. */
        fun start(freshInstall: Boolean) {
            if (store.get(KEY_FRESH) == null) store.put(KEY_FRESH, if (freshInstall) "1" else "0")
            mark(FIRST_OPEN)
            flush()
        }

        /** The core action finished. Only the first one counts. */
        fun coreDone() {
            if (store.get(KEY_FRESH) == null) store.put(KEY_FRESH, "0")
            mark(CORE_DONE)
            flush()
        }

        fun trigger(base: String): String = if (store.get(KEY_FRESH) == "1") base else base + "_upd"

        private fun mark(base: String) {
            if (store.get(base) == null) store.put(base, PENDING)
        }

        /** Sends every pending counter; ones that could not be sent stay pending. */
        fun flush() {
            for (base in listOf(FIRST_OPEN, CORE_DONE)) {
                if (store.get(base) == PENDING && send(trigger(base))) store.put(base, SENT)
            }
        }

        companion object {
            const val KEY_FRESH = "fresh"
            const val PENDING = "pending"
            const val SENT = "sent"
        }
    }

    private val io = Executors.newSingleThreadExecutor { r -> Thread(r, "activation-counters").apply { isDaemon = true } }
    @Volatile private var tracker: Tracker? = null

    /** Call once from app start (after the WireExtras supplier is set). Never throws, never blocks. */
    fun start(context: Context) {
        try {
            if (BuildConfig.DEBUG || Build.VERSION.SDK_INT < 26 || BuildConfig.EXIT_FEEDBACK_KEY.isBlank()) return
            val app = context.applicationContext
            val prefs = app.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            val store = object : Store {
                override fun get(key: String): String? = prefs.getString(key, null)
                override fun put(key: String, value: String) { prefs.edit().putString(key, value).apply() }
            }
            val robot = com.kreativekoala.ratingkit.RobotDevice.reason(app)
            val t = Tracker(store) { trigger -> deliver(com.kreativekoala.ratingkit.RobotDevice.tagTrigger(trigger, robot)) }
            tracker = t
            val fresh = try {
                val pi = app.packageManager.getPackageInfo(app.packageName, 0)
                pi.firstInstallTime == pi.lastUpdateTime
            } catch (_: Throwable) { false }
            io.execute { try { t.start(fresh) } catch (_: Throwable) {} }
        } catch (_: Throwable) {
        }
    }

    /** The core action finished. Safe from any thread; never throws. */
    fun coreDone() {
        val t = tracker ?: return
        try { io.execute { try { t.coreDone() } catch (_: Throwable) {} } } catch (_: Throwable) {}
    }

    private fun deliver(trigger: String): Boolean {
        val day = SimpleDateFormat("yyyy-MM-dd", Locale.US).apply { timeZone = TimeZone.getTimeZone("UTC") }.format(Date())
        val payload = Payload.CounterPayload(CounterEvent(ExitFeedback.APP_ID, day, FormFamily.PULSE, trigger, LifecycleEvent.SHOWN))
        return when (Transports.create(ExitFeedback.BASE_URL, BuildConfig.EXIT_FEEDBACK_KEY).send(payload)) {
            is TransportResult.Retry -> false
            else -> true
        }
    }
}
