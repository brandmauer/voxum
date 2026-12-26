package com.brandmauer.voxum

import android.app.AlarmManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.media.ToneGenerator
import android.os.Handler
import android.os.Looper
import android.widget.Toast

class TimerReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val config = Config.load(context)
        val speaker = Speaker(context.applicationContext)
        // приёмник живёт ограниченное время, поэтому не более 5 повторов
        val times = (config["TIMER_REPEAT"].toIntOrNull() ?: 1).coerceIn(1, 5)
        val pending = goAsync()
        val handler = Handler(Looper.getMainLooper())
        Toast.makeText(context, "Таймер сработал", Toast.LENGTH_LONG).show()
        var finished = false
        fun finish() {
            if (finished) return
            finished = true
            pending.finish()
        }
        // приёмник нужно отпустить вовремя, даже если синтез речи завис
        handler.postDelayed({ finish() }, 9500)
        fun play(left: Int) {
            val length = speaker.signal(
                "SND_TIMER", ToneGenerator.TONE_CDMA_ALERT_CALL_GUARD, config
            )
            val gap = (length + 500).coerceIn(1500L, 8000L / times.coerceAtLeast(1) + 1500L)
            handler.postDelayed({
                if (left > 1) play(left - 1) else {
                    speaker.close()
                    finish()
                }
            }, gap)
        }
        // сначала фраза голосом, затем сигнал; пустая фраза — сразу сигнал
        speaker.say(config["FB_TIMER"], config) { play(times) }
    }

    companion object {
        private fun intent(context: Context) = PendingIntent.getBroadcast(
            context, 7, Intent(context, TimerReceiver::class.java),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )

        private fun alarms(context: Context) =
            context.getSystemService(Context.ALARM_SERVICE) as AlarmManager

        fun start(context: Context, seconds: Long) = alarms(context).setExactAndAllowWhileIdle(
            AlarmManager.RTC_WAKEUP, System.currentTimeMillis() + seconds * 1000, intent(context)
        )

        fun cancel(context: Context) = alarms(context).cancel(intent(context))
    }
}
