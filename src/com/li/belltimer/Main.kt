package com.li.belltimer

import android.Manifest
import android.app.Activity
import android.app.AlarmManager
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.BroadcastReceiver
import android.content.ClipData
import android.content.ClipboardManager
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.ServiceConnection
import android.content.pm.PackageManager
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.RectF
import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioTrack
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.PowerManager
import android.os.SystemClock
import android.provider.Settings
import android.text.InputType
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.Button
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.Toast
import android.widget.SeekBar
import android.widget.TextView
import kotlin.math.PI
import kotlin.math.exp
import kotlin.math.min
import kotlin.math.sin

val BG = Color.parseColor("#0E1116")
val CARD = Color.parseColor("#171C24")
val GOLD = Color.parseColor("#D8B36A")
val TEAL = Color.parseColor("#4FB3A9")
val TEXT = Color.parseColor("#EDF1F5")
val MUTED = Color.parseColor("#9AA6B2")

fun fmt(totalSec: Long): String {
    val s = totalSec.coerceAtLeast(0)
    val h = s / 3600; val m = (s % 3600) / 60; val sec = s % 60
    return if (h > 0) String.format("%d:%02d:%02d", h, m, sec)
    else String.format("%02d:%02d", m, sec)
}

object BellPlayer {
    @Volatile private var generation = 0

    fun stopAll() { generation++ }

    fun playStrikes(count: Int, volume: Float) {
        val gen = ++generation
        Thread {
            for (i in 0 until count) {
                if (gen != generation) return@Thread
                playTone(durationSec = 2.0, baseFreq = 740.0, volume = volume)
                if (i < count - 1) {
                    // 2 second silence gap between strikes
                    var slept = 0
                    while (slept < 2000 && gen == generation) { Thread.sleep(50); slept += 50 }
                }
            }
        }.start()
    }

    fun playLong(volume: Float, onDone: () -> Unit = {}) {
        val gen = ++generation
        Thread {
            playTone(durationSec = 5.0, baseFreq = 660.0, volume = volume, longRing = true)
            if (gen == generation) onDone()
        }.start()
    }

    fun playStrikesSync(count: Int, volume: Float) {
        for (i in 0 until count) {
            playTone(durationSec = 2.0, baseFreq = 740.0, volume = volume)
            if (i < count - 1) Thread.sleep(2000)
        }
    }

    fun playOneSync(volume: Float) {
        playTone(durationSec = 2.0, baseFreq = 740.0, volume = volume)
    }

    fun playLongSync(volume: Float) {
        playTone(durationSec = 5.0, baseFreq = 660.0, volume = volume, longRing = true)
    }

    fun preview(volume: Float) {
        val gen = ++generation
        Thread { if (gen == generation) playTone(2.0, 740.0, volume) }.start()
    }

    private fun playTone(durationSec: Double, baseFreq: Double, volume: Float, longRing: Boolean = false) {
        val sampleRate = 44100
        val frames = (sampleRate * durationSec).toInt()
        val pcm = ShortArray(frames)
        // Qing / singing-bowl like partials
        val ratios = doubleArrayOf(1.0, 2.02, 2.74, 3.76, 5.40, 7.10)
        val amps = doubleArrayOf(1.0, 0.55, 0.38, 0.22, 0.12, 0.06)
        val ampSum = amps.sum()
        val vol = (volume * volume).toDouble().coerceIn(0.0, 1.0)
        for (i in 0 until frames) {
            val t = i.toDouble() / sampleRate
            val attack = min(1.0, t / 0.08)
            val attackEnv = attack * attack * (3 - 2 * attack) // smoothstep fade-in
            var env: Double
            if (longRing) {
                // Sustained long ring: gentle decay to ~45% over the full
                // duration, then a 1s fade-out, so it stays clearly audible
                // for the whole 5 seconds instead of dying away early.
                val sustain = 1.0 - 0.55 * (t / durationSec)
                env = attackEnv * sustain
                val remain = durationSec - t
                if (remain < 1.0) env *= (remain / 1.0).coerceIn(0.0, 1.0)
            } else {
                env = attackEnv * exp(-1.9 * t)
                val remain = durationSec - t
                if (remain < 0.35) env *= (remain / 0.35).coerceIn(0.0, 1.0) // fade-out tail
            }
            var sample = 0.0
            for (p in ratios.indices) {
                val partialDecay = if (longRing) exp(-0.18 * p * t) else exp(-0.55 * p * t)
                sample += amps[p] * partialDecay * sin(2 * PI * baseFreq * ratios[p] * t)
            }
            sample = sample / ampSum * env * vol
            pcm[i] = (sample * 32767 * 0.92).toInt().coerceIn(-32768, 32767).toShort()
        }
        val track = AudioTrack.Builder()
            .setAudioAttributes(
                AudioAttributes.Builder()
                    .setUsage(AudioAttributes.USAGE_MEDIA)
                    .setContentType(AudioAttributes.CONTENT_TYPE_MUSIC)
                    .build()
            )
            .setAudioFormat(
                AudioFormat.Builder()
                    .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                    .setSampleRate(sampleRate)
                    .setChannelMask(AudioFormat.CHANNEL_OUT_MONO)
                    .build()
            )
            .setBufferSizeInBytes(pcm.size * 2)
            .setTransferMode(AudioTrack.MODE_STATIC)
            .build()
        try {
            track.write(pcm, 0, pcm.size)
            track.play()
            Thread.sleep((durationSec * 1000).toLong() + 80)
        } catch (_: Exception) {
        } finally {
            try { track.stop() } catch (_: Exception) {}
            track.release()
        }
    }
}

class RingView(context: Context) : View(context) {
    var progress: Float = 1f
        set(value) { field = value.coerceIn(0f, 1f); invalidate() }
    private val bgPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.parseColor("#232B36"); style = Paint.Style.STROKE; strokeWidth = 26f; strokeCap = Paint.Cap.ROUND
    }
    private val fgPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = GOLD; style = Paint.Style.STROKE; strokeWidth = 26f; strokeCap = Paint.Cap.ROUND
    }
    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val pad = 30f
        val rect = RectF(pad, pad, width - pad, height - pad)
        canvas.drawArc(rect, 0f, 360f, false, bgPaint)
        canvas.drawArc(rect, -90f, 360f * progress, false, fgPaint)
    }
}

object DiagLog {
    fun add(context: Context, msg: String) {
        val prefs = context.getSharedPreferences("runstate", Context.MODE_PRIVATE)
        val old = prefs.getString("log", "") ?: ""
        val ts = java.text.SimpleDateFormat("HH:mm:ss", java.util.Locale.CHINA)
            .format(java.util.Date())
        val lines = (old + "\n" + ts + " " + msg).trim().lines().takeLast(40)
        // commit(), not apply(): the process may be killed right after an
        // alarm fires, and the diagnostic log must survive that.
        prefs.edit().putString("log", lines.joinToString("\n")).commit()
    }
}

object AlarmScheduler {
    // code: -1 = finish, >=1000 = strike (point*100+strike+1000)
    fun pendingIntent(context: Context, code: Int): PendingIntent {
        val intent = Intent(context, AlarmReceiver::class.java).apply {
            action = "com.li.belltimer.ALARM_$code"
            putExtra("index", code)
        }
        return PendingIntent.getBroadcast(
            context, 5000 + code + 1, intent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
    }

    fun nextPendingIntent(context: Context, code: Int): PendingIntent {
        val intent = Intent(context, AlarmReceiver::class.java).apply {
            action = "com.li.belltimer.ALARM_NEXT"
            putExtra("index", code)
        }
        return PendingIntent.getBroadcast(
            context, 9999, intent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
    }

    fun scheduleAll(context: Context) {
        val prefs = context.getSharedPreferences("runstate", Context.MODE_PRIVATE)
        val endAtWall = prefs.getLong("endAtWall", 0L)
        val points = (prefs.getString("points", "") ?: "")
            .split(",").mapNotNull { it.trim().toLongOrNull() }
        val am = context.getSystemService(AlarmManager::class.java)
        val now = System.currentTimeMillis()
        for (i in points.indices) {
            val at = endAtWall - points[i] * 1000
            if (at > now) scheduleExact(context, am, at, pendingIntent(context, 1000 + i * 100))
        }
        if (endAtWall > now) scheduleExact(context, am, endAtWall, pendingIntent(context, -1))
        scheduleNextClock(context)
        DiagLog.add(context, "已注册闹钟 points=$points end=$endAtWall")
    }

    fun scheduleNextClock(context: Context) {
        val prefs = context.getSharedPreferences("runstate", Context.MODE_PRIVATE)
        if (!prefs.getBoolean("running", false)) return
        val endAtWall = prefs.getLong("endAtWall", 0L)
        val points = (prefs.getString("points", "") ?: "")
            .split(",").mapNotNull { it.trim().toLongOrNull() }
        val firedSaved = (prefs.getString("fired", "") ?: "").split(",")
        val now = System.currentTimeMillis()
        var bestAt = Long.MAX_VALUE; var bestCode = Int.MIN_VALUE
        for (i in points.indices) {
            val code = 1000 + i * 100
            val at = endAtWall - points[i] * 1000
            if (at > now && firedSaved.getOrNull(i) != "1" && at < bestAt) { bestAt = at; bestCode = code }
        }
        if (!prefs.getBoolean("finished", false) && endAtWall > now && endAtWall < bestAt) {
            bestAt = endAtWall; bestCode = -1
        }
        if (bestCode == Int.MIN_VALUE) return
        val am = context.getSystemService(AlarmManager::class.java)
        try {
            val show = PendingIntent.getActivity(
                context, 3000, Intent(context, MainActivity::class.java),
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
            )
            am.setAlarmClock(AlarmManager.AlarmClockInfo(bestAt, show), nextPendingIntent(context, bestCode))
            DiagLog.add(context, "下一闹钟 code=$bestCode at=$bestAt")
        } catch (e: Exception) {
            DiagLog.add(context, "setAlarmClock失败 ${e.message}")
        }
    }

    private fun scheduleExact(context: Context, am: AlarmManager, at: Long, pi: PendingIntent) {
        try {
            if (Build.VERSION.SDK_INT < 31 || am.canScheduleExactAlarms()) {
                am.setExactAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, at, pi)
            } else am.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, at, pi)
        } catch (e: Exception) {
            DiagLog.add(context, "精确闹钟失败 ${e.message}")
            try { am.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, at, pi) } catch (_: Exception) {}
        }
    }

    fun cancelAll(context: Context) {
        val am = context.getSystemService(AlarmManager::class.java)
        for (code in listOf(-1) + (0..9).flatMap { i -> (0..i).map { 1000 + i * 100 + it } }) {
            try { am.cancel(pendingIntent(context, code)) } catch (_: Exception) {}
        }
        try { am.cancel(nextPendingIntent(context, -1)) } catch (_: Exception) {}
    }
}

class AlarmReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val code = intent.getIntExtra("index", -2)
        val prefs = context.getSharedPreferences("runstate", Context.MODE_PRIVATE)
        DiagLog.add(context, "接收器触发 code=$code running=${prefs.getBoolean("running", false)}")
        if (!prefs.getBoolean("running", false)) return
        val volume = prefs.getFloat("volume", 0.7f)
        val done = (prefs.getString("strikeDone", "") ?: "")
            .split(",").filter { it.isNotBlank() }.toMutableSet()
        val already = when {
            code == -1 -> prefs.getBoolean("finished", false)
            code >= 1000 -> code.toString() in done
            else -> true
        }
        if (code == -1) {
            // Persist the finished display here too: when the screen is
            // off the activity listener is detached, and starting the
            // service below may be blocked, so onFinished() may never
            // reach the UI. The activity reads this flag on resume.
            prefs.edit().putBoolean("finished", true)
                .putBoolean("showFinished", true).commit()
        }
        if (!already) {
            if (code == -1) { /* finished flag already committed above */ }
            else {
                val pointIdx = (code - 1000) / 100
                for (strike in 0..pointIdx) done.add((1000 + pointIdx * 100 + strike).toString())
                val firedList = (prefs.getString("fired", "") ?: "").split(",").toMutableList()
                while (firedList.size <= pointIdx) firedList.add("0")
                firedList[pointIdx] = "1"
                prefs.edit().putString("strikeDone", done.joinToString(","))
                    .putString("fired", firedList.joinToString(",")).commit()
            }
        }
        // Synchronous playback in the receiver (2s strike / 5s final):
        // no thread, no service start dependency.
        AlarmScheduler.scheduleNextClock(context)
        val pendingResult = goAsync()
        Thread {
            val pm = context.getSystemService(PowerManager::class.java)
            val wl = pm.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "BellTimer:alarm")
            try {
                wl.setReferenceCounted(false); wl.acquire(180_000)
                if (!already) {
                    val count = if (code == -1) 0 else (code - 1000) / 100 + 1
                    DiagLog.add(context, "开始响铃 code=$code strikes=$count")
                    if (code == -1) BellPlayer.playLongSync(volume)
                    else BellPlayer.playStrikesSync(count, volume)
                    DiagLog.add(context, "响铃结束 code=$code")
                } else DiagLog.add(context, "跳过重复 code=$code")
            } catch (e: Exception) {
                DiagLog.add(context, "响铃异常 ${e.message}")
            } finally {
                try { wl.release() } catch (_: Exception) {}
                pendingResult.finish()
            }
        }.start()
        val svc = Intent(context, TimerService::class.java).apply {
            action = TimerService.ACTION_RING
            putExtra("index", if (code >= 1000) (code - 1000) / 100 else code)
            putExtra("alreadyPlayed", true)
        }
        try { context.startForegroundService(svc) } catch (e: Exception) {
            DiagLog.add(context, "服务启动失败 ${e.message}")
        }
    }
}

class TimerService : Service() {
    interface Listener {
        fun onTick(remainingMs: Long, totalMs: Long, nextPointSec: Long?, nextCount: Int?)
        fun onFinished()
        fun onStopped()
    }

    inner class LocalBinder : android.os.Binder() {
        fun service(): TimerService = this@TimerService
    }

    private val binder = LocalBinder()
    var listener: Listener? = null
    var running = false; private set
    var totalMs = 0L; private set
    private var endAtElapsed = 0L
    private var endAtWall = 0L
    private var pointsSec: LongArray = LongArray(0)
    private var fired = BooleanArray(0)
    private var volume = 0.7f
    private val handler = Handler(Looper.getMainLooper())
    private var wakeLock: PowerManager.WakeLock? = null
    private var lastNotifSec = -1L

    override fun onBind(intent: Intent?): IBinder {
        if (!running && restoreState()) {
            running = true
            acquireWakeLock((endAtWall - System.currentTimeMillis()).coerceAtLeast(60_000) + 120_000)
            try { startForeground(NOTIF_ID, buildNotification(remainingMs() / 1000)) } catch (_: Exception) {}
            handler.removeCallbacks(tickRunnable)
            handler.post(tickRunnable)
        }
        return binder
    }

    override fun onCreate() {
        super.onCreate()
        val nm = getSystemService(NotificationManager::class.java)
        nm.createNotificationChannel(
            NotificationChannel(CHANNEL, "倒计时", NotificationManager.IMPORTANCE_LOW)
        )
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_STOP -> { stopTimer(notifyListener = true); return START_NOT_STICKY }
            ACTION_START -> {
                totalMs = intent.getLongExtra("totalMs", 0L)
                pointsSec = intent.getLongArrayExtra("points") ?: LongArray(0)
                volume = intent.getFloatExtra("volume", 0.7f)
                startTimer()
            }
            ACTION_RING -> handleRing(
                intent.getIntExtra("index", -2),
                intent.getBooleanExtra("alreadyPlayed", false)
            )
            null -> restoreIfNeeded()
        }
        return START_STICKY
    }

    private fun startTimer() {
        fired = BooleanArray(pointsSec.size)
        endAtElapsed = SystemClock.elapsedRealtime() + totalMs
        endAtWall = System.currentTimeMillis() + totalMs
        running = true
        getSharedPreferences("runstate", MODE_PRIVATE).edit()
            .remove("finished").remove("showFinished").remove("lastEvent")
            .remove("strikeDone").remove("log").apply()
        persistState()
        acquireWakeLock(totalMs + 120_000)
        startForeground(NOTIF_ID, buildNotification(totalMs / 1000))
        scheduleAlarms()
        handler.removeCallbacks(tickRunnable)
        handler.post(tickRunnable)
    }

    private fun acquireWakeLock(timeoutMs: Long) {
        try { wakeLock?.release() } catch (_: Exception) {}
        val pm = getSystemService(PowerManager::class.java)
        wakeLock = pm.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "BellTimer:timer").apply {
            setReferenceCounted(false); acquire(timeoutMs.coerceAtLeast(60_000))
        }
    }

    private fun persistState() {
        getSharedPreferences("runstate", MODE_PRIVATE).edit()
            .putBoolean("running", running)
            .putLong("totalMs", totalMs)
            .putLong("endAtWall", endAtWall)
            .putString("points", pointsSec.joinToString(","))
            .putString("fired", fired.joinToString(",") { if (it) "1" else "0" })
            .putFloat("volume", volume)
            .apply()
    }

    private fun clearState() {
        // Preserve the diagnostic log: it is the evidence the user sends
        // back after a screen-off test, so finishing/stopping must not
        // erase it. Only the next startTimer() clears it.
        val prefs = getSharedPreferences("runstate", MODE_PRIVATE)
        val log = prefs.getString("log", "") ?: ""
        // Also preserve showFinished: the activity may only come back
        // after the screen-off finish, and must then display 00:00.
        // Manual stop clears it explicitly (see stopTimer).
        val showFinished = prefs.getBoolean("showFinished", false)
        prefs.edit().clear().putString("log", log)
            .putBoolean("showFinished", showFinished).commit()
    }

    private fun restoreState(): Boolean {
        val p = getSharedPreferences("runstate", MODE_PRIVATE)
        if (!p.getBoolean("running", false)) return false
        totalMs = p.getLong("totalMs", 0L)
        endAtWall = p.getLong("endAtWall", 0L)
        pointsSec = (p.getString("points", "") ?: "")
            .split(",").mapNotNull { it.trim().toLongOrNull() }.toLongArray()
        val f = (p.getString("fired", "") ?: "").split(",")
        fired = BooleanArray(pointsSec.size) { i -> f.getOrNull(i) == "1" }
        volume = p.getFloat("volume", 0.7f)
        val remainWall = endAtWall - System.currentTimeMillis()
        endAtElapsed = SystemClock.elapsedRealtime() + remainWall
        return totalMs > 0
    }

    private fun restoreIfNeeded() {
        if (running) return
        if (!restoreState()) { stopSelf(); return }
        running = true
        acquireWakeLock((endAtWall - System.currentTimeMillis()).coerceAtLeast(60_000) + 120_000)
        startForeground(NOTIF_ID, buildNotification(remainingMs() / 1000))
        handler.removeCallbacks(tickRunnable)
        handler.post(tickRunnable)
    }

    private fun scheduleAlarms() { AlarmScheduler.scheduleAll(this) }
    private fun cancelAlarms() { AlarmScheduler.cancelAll(this) }

    private fun handleRing(index: Int, alreadyPlayed: Boolean = false) {
        if (!running) {
            if (!restoreState()) { stopSelf(); return }
            running = true
            acquireWakeLock((endAtWall - System.currentTimeMillis()).coerceAtLeast(60_000) + 120_000)
            startForeground(NOTIF_ID, buildNotification(remainingMs() / 1000))
            handler.removeCallbacks(tickRunnable)
            handler.post(tickRunnable)
        }
        if (alreadyPlayed) {
            // Receiver already rang; just sync state/UI without replaying.
            restoreState()
            if (index == -1) {
                running = false
                handler.removeCallbacks(tickRunnable)
                cancelAlarms()
                getSharedPreferences("runstate", MODE_PRIVATE).edit()
                    .putBoolean("showFinished", true).commit()
                listener?.onFinished()
                clearState(); cleanup(); stopSelf()
            }
            return
        }
        if (index == -1) finishNow()
        else if (index in pointsSec.indices) firePoint(index)
    }

    private fun firePoint(i: Int) {
        if (i !in pointsSec.indices) return
        val prefs = getSharedPreferences("runstate", MODE_PRIVATE)
        if (prefs.getBoolean("finished", false)) return
        val done = (prefs.getString("strikeDone", "") ?: "")
            .split(",").filter { it.isNotBlank() }.toMutableSet()
        val pending = (0..i).filter { (1000 + i * 100 + it).toString() !in done }
        fired[i] = true
        persistState()
        if (pending.isEmpty()) {
            DiagLog.add(this, "服务跳过已响 point=$i")
            return
        }
        for (strike in pending) done.add((1000 + i * 100 + strike).toString())
        prefs.edit().putString("strikeDone", done.joinToString(",")).commit()
        DiagLog.add(this, "服务内响铃 point=$i strikes=${pending.size}")
        acquireWakeLock(120_000)
        BellPlayer.playStrikes(pending.size, volume)
    }

    private fun finishNow() {
        if (!running) return
        val prefs0 = getSharedPreferences("runstate", MODE_PRIVATE)
        if (prefs0.getBoolean("finished", false)) {
            running = false
            handler.removeCallbacks(tickRunnable)
            cancelAlarms()
            listener?.onFinished()
            clearState(); cleanup(); stopSelf()
            return
        }
        prefs0.edit().putBoolean("finished", true).commit()
        DiagLog.add(this, "服务结束长响")
        running = false
        handler.removeCallbacks(tickRunnable)
        cancelAlarms()
        getSharedPreferences("runstate", MODE_PRIVATE).edit()
            .putBoolean("showFinished", true).commit()
        acquireWakeLock(120_000)
        listener?.onTick(0, totalMs, null, null)
        updateNotification(0, finished = true)
        BellPlayer.playLong(volume) {
            handler.post {
                listener?.onFinished()
                clearState()
                cleanup()
                stopSelf()
            }
        }
    }

    private val tickRunnable = object : Runnable {
        override fun run() {
            if (!running) return
            val remainingMs = endAtElapsed - SystemClock.elapsedRealtime()
            val prefs = getSharedPreferences("runstate", MODE_PRIVATE)
            if (prefs.getBoolean("finished", false)) { finishNow(); return }
            val firedSaved = (prefs.getString("fired", "") ?: "").split(",")
            for (i in pointsSec.indices) if (firedSaved.getOrNull(i) == "1") fired[i] = true
            // Finish long ring is the receiver's job; service only falls
            // back if the receiver somehow never fired 15s past zero.
            if (remainingMs <= -15_000) { DiagLog.add(this@TimerService, "服务兜底结束"); finishNow(); return }
            if (remainingMs <= 0) {
                listener?.onTick(0, totalMs, null, null)
                handler.postDelayed(this, 500)
                return
            }
            // Points ring only via AlarmReceiver; tick only syncs UI state.
            // (Service-side playback here caused double/miscounted strikes.)
            var nextPoint: Long? = null; var nextCount: Int? = null
            for (i in pointsSec.indices) {
                if (!fired[i]) { nextPoint = pointsSec[i]; nextCount = i + 1; break }
            }
            listener?.onTick(remainingMs, totalMs, nextPoint, nextCount)
            val sec = (remainingMs + 999) / 1000
            if (sec != lastNotifSec) { lastNotifSec = sec; updateNotification(sec) }
            handler.postDelayed(this, 100)
        }
    }

    fun remainingMs(): Long =
        if (running) (endAtElapsed - SystemClock.elapsedRealtime()).coerceAtLeast(0) else 0

    fun stopTimer(notifyListener: Boolean) {
        if (!running && totalMs == 0L) { cleanup(); stopSelf(); return }
        running = false
        handler.removeCallbacks(tickRunnable)
        cancelAlarms()
        clearState()
        // Manual stop is not a finish: do not leave 00:00 behind.
        getSharedPreferences("runstate", MODE_PRIVATE).edit()
            .remove("showFinished").commit()
        BellPlayer.stopAll()
        cleanup()
        if (notifyListener) listener?.onStopped()
        stopSelf()
    }

    private fun cleanup() {
        try { wakeLock?.release() } catch (_: Exception) {}
        wakeLock = null
        stopForeground(STOP_FOREGROUND_REMOVE)
    }

    override fun onDestroy() {
        handler.removeCallbacks(tickRunnable)
        try { wakeLock?.release() } catch (_: Exception) {}
        super.onDestroy()
    }

    private fun buildNotification(remainingSec: Long, finished: Boolean = false): Notification {
        val openIntent = PendingIntent.getActivity(
            this, 0, Intent(this, MainActivity::class.java),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        val stopIntent = PendingIntent.getService(
            this, 1, Intent(this, TimerService::class.java).setAction(ACTION_STOP),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        return Notification.Builder(this, CHANNEL)
            .setSmallIcon(android.R.drawable.ic_lock_idle_alarm)
            .setContentTitle(if (finished) "倒计时结束" else "钟磬倒计时")
            .setContentText(if (finished) "长响结束" else "剩余 ${fmt(remainingSec)}")
            .setContentIntent(openIntent)
            .setOngoing(!finished)
            .addAction(Notification.Action.Builder(null, "停止", stopIntent).build())
            .build()
    }

    private fun updateNotification(remainingSec: Long, finished: Boolean = false) {
        val nm = getSystemService(NotificationManager::class.java)
        nm.notify(NOTIF_ID, buildNotification(remainingSec, finished))
    }

    companion object {
        const val CHANNEL = "bell_timer"
        const val NOTIF_ID = 1001
        const val ACTION_START = "com.li.belltimer.START"
        const val ACTION_STOP = "com.li.belltimer.STOP"
        const val ACTION_RING = "com.li.belltimer.RING"
    }
}

class MainActivity : Activity(), TimerService.Listener {
    private lateinit var ring: RingView
    private lateinit var timeText: TextView
    private lateinit var statusText: TextView
    private lateinit var startBtn: Button
    private lateinit var totalH: EditText
    private lateinit var totalM: EditText
    private lateinit var totalS: EditText
    private lateinit var pointsBox: LinearLayout
    private lateinit var addPointBtn: Button
    private lateinit var volumeBar: SeekBar
    private lateinit var volumeText: TextView
    private lateinit var warnBox: LinearLayout
    private lateinit var warnText: TextView
    private val pointRows = mutableListOf<Triple<LinearLayout, EditText, EditText>>()
    private var service: TimerService? = null
    private var bound = false
    private var running = false

    private val connection = object : ServiceConnection {
        override fun onServiceConnected(name: ComponentName?, binder: IBinder?) {
            service = (binder as TimerService.LocalBinder).service()
            service?.listener = this@MainActivity
            bound = true
            if (service?.running == true) {
                setRunningUi(true)
                val rem = service!!.remainingMs()
                onTick(rem, service!!.totalMs, null, null)
            } else if (isShowFinished()) {
                // Finished while the screen was off / activity detached.
                setRunningUi(false)
                showFinishedDisplay()
            }
        }
        override fun onServiceDisconnected(name: ComponentName?) { bound = false; service = null }
    }

    private fun dp(v: Int): Int = (v * resources.displayMetrics.density).toInt()

    private fun label(text: String, size: Float = 15f, color: Int = MUTED): TextView =
        TextView(this).apply { this.text = text; textSize = size; setTextColor(color) }

    private fun numInput(value: String, widthDp: Int = 64): EditText = EditText(this).apply {
        setText(value); inputType = InputType.TYPE_CLASS_NUMBER
        gravity = Gravity.CENTER; textSize = 20f; setTextColor(TEXT)
        setBackgroundColor(CARD); setPadding(dp(6), dp(8), dp(6), dp(8))
        layoutParams = LinearLayout.LayoutParams(dp(widthDp), ViewGroup.LayoutParams.WRAP_CONTENT)
        selectAll()
    }

    private fun styledButton(text: String, bg: Int, fg: Int): Button = Button(this).apply {
        this.text = text; textSize = 17f; setTextColor(fg); setBackgroundColor(bg)
        setPadding(dp(16), dp(12), dp(16), dp(12))
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        if (Build.VERSION.SDK_INT >= 33 &&
            checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
        ) requestPermissions(arrayOf(Manifest.permission.POST_NOTIFICATIONS), 1)

        val prefs = getSharedPreferences("settings", MODE_PRIVATE)
        val savedTotal = prefs.getLong("totalSec", 3600L)
        val savedPoints = prefs.getString("points", "1800,1200,600")!!
            .split(",").mapNotNull { it.trim().toLongOrNull() }
        val savedVolume = prefs.getInt("volume", 70)

        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL; setBackgroundColor(BG)
            setPadding(dp(20), dp(24), dp(20), dp(24))
        }

        root.addView(label("钟磬倒计时", 26f, TEXT).apply { gravity = Gravity.CENTER })
        root.addView(label("中途提示点到达时敲钟，第 N 个点敲 N 下", 13f).apply {
            gravity = Gravity.CENTER; setPadding(0, dp(4), 0, dp(8))
        })

        val ringBox = android.widget.FrameLayout(this)
        ring = RingView(this)
        ringBox.addView(ring, android.widget.FrameLayout.LayoutParams(dp(280), dp(280), Gravity.CENTER))
        timeText = label(fmt(savedTotal), 54f, TEXT).apply { gravity = Gravity.CENTER }
        ringBox.addView(timeText, android.widget.FrameLayout.LayoutParams(
            ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.CENTER))
        root.addView(ringBox, LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))

        statusText = label("", 14f, TEAL).apply {
            gravity = Gravity.CENTER; setPadding(0, dp(6), 0, dp(14))
        }
        root.addView(statusText)

        warnBox = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL; setBackgroundColor(Color.parseColor("#2A2118"))
            setPadding(dp(14), dp(12), dp(14), dp(12))
        }
        warnText = label("", 14f, Color.parseColor("#F0C987"))
        warnBox.addView(warnText)
        val batteryBtn = styledButton("允许后台运行（电池优化白名单）", GOLD, Color.parseColor("#1A1408")).apply { textSize = 15f }
        batteryBtn.setOnClickListener { requestBatteryExemption() }
        warnBox.addView(batteryBtn, LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { topMargin = dp(8) })
        val alarmBtn = styledButton("允许精确闹钟", CARD, GOLD).apply { textSize = 15f }
        alarmBtn.setOnClickListener { requestExactAlarm() }
        warnBox.addView(alarmBtn, LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { topMargin = dp(8) })
        root.addView(warnBox, LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
            bottomMargin = dp(14)
        })

        // total duration
        root.addView(label("总时长（时 : 分 : 秒，最长 5 小时）"))
        val totalRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL
            setPadding(0, dp(6), 0, dp(14))
        }
        totalH = numInput((savedTotal / 3600).toString(), 56)
        totalM = numInput(((savedTotal % 3600) / 60).toString(), 64)
        totalS = numInput((savedTotal % 60).toString(), 64)
        totalRow.addView(totalH); totalRow.addView(label(" : ", 20f, TEXT))
        totalRow.addView(totalM); totalRow.addView(label(" : ", 20f, TEXT))
        totalRow.addView(totalS)
        root.addView(totalRow)

        // points
        root.addView(label("中途提示点（剩余时间 分 : 秒，最多 10 个）"))
        pointsBox = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        root.addView(pointsBox)
        for (p in savedPoints) addPointRow(p)
        addPointBtn = styledButton("＋ 添加提示点", CARD, TEAL)
        addPointBtn.setOnClickListener {
            if (pointRows.size >= 10) toast("最多 10 个提示点") else { addPointRow(600); renumber() }
        }
        root.addView(addPointBtn, LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
            topMargin = dp(8); bottomMargin = dp(14)
        })

        // volume
        val volRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL
        }
        volumeText = label("音量 $savedVolume%", 15f, TEXT)
        volRow.addView(volumeText)
        val previewBtn = styledButton("试听", CARD, GOLD).apply { textSize = 14f }
        previewBtn.setOnClickListener { BellPlayer.preview(volumeBar.progress / 100f) }
        volRow.addView(previewBtn, LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
            leftMargin = dp(16)
        })
        root.addView(volRow)
        volumeBar = SeekBar(this).apply {
            max = 100; progress = savedVolume
            setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
                override fun onProgressChanged(sb: SeekBar?, p: Int, fromUser: Boolean) {
                    volumeText.text = "音量 $p%"
                    if (fromUser) saveSettings(silent = true)
                }
                override fun onStartTrackingTouch(sb: SeekBar?) {}
                override fun onStopTrackingTouch(sb: SeekBar?) {}
            })
        }
        root.addView(volumeBar, LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
            bottomMargin = dp(18)
        })

        startBtn = styledButton("开始", GOLD, Color.parseColor("#1A1408")).apply { textSize = 20f }
        startBtn.setOnClickListener { if (running) stopTimer() else startTimer() }
        root.addView(startBtn, LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, dp(60)))

        root.addView(label("熄屏后将继续倒计时并响铃；通知栏可停止。媒体音量调到静音时将听不到铃声。", 12f).apply {
            setPadding(0, dp(12), 0, 0)
        })

        setContentView(ScrollView(this).apply { setBackgroundColor(BG); addView(root) })
        renumber()
        updateIdleDisplay()
    }

    private fun addPointRow(pointSec: Long) {
        val row = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL
            setPadding(0, dp(4), 0, dp(4))
        }
        val idxLabel = label("", 15f, TEXT).apply {
            layoutParams = LinearLayout.LayoutParams(dp(86), ViewGroup.LayoutParams.WRAP_CONTENT)
        }
        val minInput = numInput((pointSec / 60).toString(), 76)
        val secInput = numInput((pointSec % 60).toString(), 64)
        val delBtn = styledButton("删除", CARD, Color.parseColor("#E08A8A")).apply { textSize = 14f }
        row.addView(idxLabel); row.addView(minInput)
        row.addView(label(" : ", 20f, TEXT)); row.addView(secInput)
        row.addView(delBtn, LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
            leftMargin = dp(12)
        })
        pointsBox.addView(row)
        val triple = Triple(row, minInput, secInput)
        pointRows.add(triple)
        delBtn.setOnClickListener {
            pointsBox.removeView(row); pointRows.remove(triple); renumber()
        }
        row.tag = idxLabel
    }

    private fun renumber() {
        pointRows.forEachIndexed { i, triple ->
            (triple.first.tag as TextView).text = "第 ${i + 1} 点敲 ${i + 1} 下"
        }
        addPointBtn.isEnabled = pointRows.size < 10 && !running
    }

    private fun parseLong(et: EditText): Long = et.text.toString().trim().toLongOrNull() ?: -1

    private fun readTotalSec(): Long {
        val h = parseLong(totalH); val m = parseLong(totalM); val s = parseLong(totalS)
        if (h < 0 || m < 0 || s < 0 || m > 59 || s > 59) return -1
        return h * 3600 + m * 60 + s
    }

    private fun readPoints(totalSec: Long): LongArray? {
        val pts = mutableListOf<Long>()
        for ((_, minEt, secEt) in pointRows) {
            val m = parseLong(minEt); val s = parseLong(secEt)
            if (m < 0 || s < 0 || s > 59) { toast("提示点时间填写不正确"); return null }
            val p = m * 60 + s
            if (p <= 0 || p >= totalSec) { toast("提示点必须大于 0 且小于总时长"); return null }
            pts.add(p)
        }
        if (pts.distinct().size != pts.size) { toast("提示点不能重复"); return null }
        return pts.sortedDescending().toLongArray()
    }

    private fun saveSettings(silent: Boolean = false): Boolean {
        val total = readTotalSec()
        if (total <= 0 || total > 5 * 3600) {
            if (!silent) toast("总时长须在 1 秒到 5 小时之间")
            return false
        }
        val pts = readPoints(total) ?: return false
        getSharedPreferences("settings", MODE_PRIVATE).edit()
            .putLong("totalSec", total)
            .putString("points", pts.joinToString(","))
            .putInt("volume", volumeBar.progress)
            .apply()
        return true
    }

    private fun startTimer() {
        if (!saveSettings()) return
        getSharedPreferences("runstate", MODE_PRIVATE).edit()
            .remove("showFinished").commit()
        val total = readTotalSec()
        val pts = readPoints(total) ?: return
        // reflect sorted order back into UI rows
        pointRows.forEachIndexed { i, triple ->
            if (i < pts.size) {
                triple.second.setText((pts[i] / 60).toString())
                triple.third.setText((pts[i] % 60).toString())
            }
        }
        val intent = Intent(this, TimerService::class.java).apply {
            action = TimerService.ACTION_START
            putExtra("totalMs", total * 1000)
            putExtra("points", pts)
            putExtra("volume", volumeBar.progress / 100f)
        }
        startForegroundService(intent)
        bindService(Intent(this, TimerService::class.java), connection, BIND_AUTO_CREATE)
        setRunningUi(true)
        statusText.text = "倒计时中…"
    }

    private fun stopTimer() {
        service?.stopTimer(notifyListener = false)
        getSharedPreferences("runstate", MODE_PRIVATE).edit()
            .remove("showFinished").commit()
        if (bound) { try { unbindService(connection) } catch (_: Exception) {}; bound = false }
        setRunningUi(false)
        updateIdleDisplay()
        statusText.text = "已停止"
    }

    private fun setRunningUi(isRunning: Boolean) {
        running = isRunning
        startBtn.text = if (isRunning) "停止 / 重置" else "开始"
        startBtn.setBackgroundColor(if (isRunning) Color.parseColor("#8A3B3B") else GOLD)
        startBtn.setTextColor(if (isRunning) TEXT else Color.parseColor("#1A1408"))
        val editable = !isRunning
        totalH.isEnabled = editable; totalM.isEnabled = editable; totalS.isEnabled = editable
        pointRows.forEach { it.second.isEnabled = editable; it.third.isEnabled = editable }
        renumber()
    }

    private fun isShowFinished(): Boolean =
        getSharedPreferences("runstate", MODE_PRIVATE)
            .getBoolean("showFinished", false)

    private fun showFinishedDisplay() {
        timeText.text = "00:00"
        ring.progress = 0f
        statusText.text = "倒计时结束"
    }

    private fun updateIdleDisplay() {
        if (isShowFinished()) { showFinishedDisplay(); return }
        val total = readTotalSec()
        timeText.text = if (total > 0) fmt(total) else "00:00"
        ring.progress = 1f
    }

    override fun onTick(remainingMs: Long, totalMs: Long, nextPointSec: Long?, nextCount: Int?) {
        val sec = (remainingMs + 999) / 1000
        timeText.text = fmt(sec)
        ring.progress = if (totalMs > 0) remainingMs.toFloat() / totalMs else 0f
        statusText.text = when {
            remainingMs <= 0 -> "长响结束…"
            nextPointSec != null -> "下一个提示点：剩余 ${fmt(nextPointSec)} 时敲 $nextCount 下"
            else -> "倒计时中，等待结束长响"
        }
    }

    override fun onFinished() {
        if (bound) { try { unbindService(connection) } catch (_: Exception) {}; bound = false }
        setRunningUi(false)
        showFinishedDisplay()
    }

    override fun onStopped() {
        setRunningUi(false)
        updateIdleDisplay()
        statusText.text = "已停止"
    }

    override fun onStart() {
        super.onStart()
        // rebind if service may be running (e.g. returning from notification)
        bindService(Intent(this, TimerService::class.java), connection, BIND_AUTO_CREATE)
    }

    override fun onStop() {
        service?.listener = null
        if (bound) { try { unbindService(connection) } catch (_: Exception) {}; bound = false }
        super.onStop()
    }

    override fun onPause() {
        super.onPause()
        if (!running) saveSettings(silent = true)
    }

    private fun refreshWarnings() {
        val pm = getSystemService(PowerManager::class.java)
        val batteryOk = pm.isIgnoringBatteryOptimizations(packageName)
        val am = getSystemService(AlarmManager::class.java)
        val alarmOk = Build.VERSION.SDK_INT < 31 || am.canScheduleExactAlarms()
        if (batteryOk && alarmOk) {
            warnBox.visibility = View.GONE
        } else {
            warnBox.visibility = View.VISIBLE
            val parts = mutableListOf<String>()
            if (!batteryOk) parts.add("应用未加入电池优化白名单，熄屏后可能被系统冻结，导致不响铃或倒计时停止。")
            if (!alarmOk) parts.add("未允许精确闹钟，提示点可能延迟。")
            parts.add("另外请在系统设置里允许本应用自启动/后台运行（国产 ROM 常见限制）。")
            warnText.text = parts.joinToString("\n")
        }
    }

    private fun requestBatteryExemption() {
        try {
            startActivity(Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS)
                .setData(Uri.parse("package:$packageName")))
        } catch (_: Exception) {
            try { startActivity(Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS)) }
            catch (_: Exception) { toast("请在系统设置-电池里把本应用设为不优化") }
        }
    }

    private fun requestExactAlarm() {
        if (Build.VERSION.SDK_INT >= 31) {
            try {
                startActivity(Intent(Settings.ACTION_REQUEST_SCHEDULE_EXACT_ALARM)
                    .setData(Uri.parse("package:$packageName")))
            } catch (_: Exception) { toast("请在系统设置里允许本应用的闹钟和提醒") }
        }
    }

    override fun onResume() {
        super.onResume()
        refreshWarnings()
        // Activity `running` may still be true if the finish happened
        // while detached; the persisted flag is the source of truth.
        if (isShowFinished() && service?.running != true) {
            setRunningUi(false)
            showFinishedDisplay()
        }
    }

    private fun toast(msg: String) = Toast.makeText(this, msg, Toast.LENGTH_SHORT).show()
}
