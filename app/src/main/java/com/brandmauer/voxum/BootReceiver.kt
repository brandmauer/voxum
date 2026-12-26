package com.brandmauer.voxum

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.os.Build

/** Включает голос после перезагрузки телефона и обновления приложения. */
class BootReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val action = intent.action
        if (action != Intent.ACTION_BOOT_COMPLETED && action != Intent.ACTION_MY_PACKAGE_REPLACED) return
        val prefs = context.getSharedPreferences("remote", Context.MODE_PRIVATE)
        if (prefs.getBoolean("voice_off", false)) return
        if (action == Intent.ACTION_BOOT_COMPLETED && !prefs.getBoolean("autostart", true)) return
        // Android 14+ не даёт включить микрофон при загрузке: остаётся позвать пользователя
        if (Build.VERSION.SDK_INT >= 34) return remind(context)
        val service = Intent(context, VoiceService::class.java)
        // новые Android запрещают микрофон из фона: тогда голос включится при открытии
        runCatching {
            if (Build.VERSION.SDK_INT >= 26) context.startForegroundService(service)
            else context.startService(service)
        }
    }

    private fun remind(context: Context) {
        if (Build.VERSION.SDK_INT < 26) return
        val manager = context.getSystemService(android.app.NotificationManager::class.java)
        manager.createNotificationChannel(android.app.NotificationChannel(
            "boot", "Запуск после включения", android.app.NotificationManager.IMPORTANCE_HIGH))
        val open = android.app.PendingIntent.getActivity(
            context, 0, Intent(context, RemoteActivity::class.java), android.app.PendingIntent.FLAG_IMMUTABLE)
        manager.notify(20, android.app.Notification.Builder(context, "boot")
            .setSmallIcon(R.drawable.ic_mic).setContentTitle("Voxum")
            .setContentText("Нажмите, чтобы включить голос")
            .setContentIntent(open).setAutoCancel(true).build())
    }
}
