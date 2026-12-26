package com.brandmauer.voxum

import android.Manifest
import android.app.Activity
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.content.res.Resources
import android.net.Uri
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.PowerManager
import android.provider.Settings

/** Индикатор через уведомление. На большинстве телефонов горит только при погашенном экране. */
object Led {
    const val RED = 0xFFFF0000.toInt()
    const val GREEN = 0xFF00FF00.toInt()
    const val YELLOW = 0xFFFFFF00.toInt()
    private val colors = listOf(RED, GREEN, YELLOW)
    private const val ID = 7
    private const val HOLD = 15_000L
    private val main = Handler(Looper.getMainLooper())
    private var clear: Runnable? = null

    private fun prefs(c: Context) = c.getSharedPreferences("ui", Context.MODE_PRIVATE)
    fun on(c: Context) = prefs(c).getBoolean("led", false)
    fun setOn(c: Context, value: Boolean) = prefs(c).edit().putBoolean("led", value).apply()

    fun hearing(c: Context) = prefs(c).getBoolean("hearing", false)
    fun setHearing(c: Context, value: Boolean) = prefs(c).edit().putBoolean("hearing", value).apply()

    private fun channelId(color: Int) = "led_$color"

    private fun channel(manager: NotificationManager, color: Int) {
        if (Build.VERSION.SDK_INT < 26) return
        val name = when (color) {
            RED -> "Индикатор: красный"
            GREEN -> "Индикатор: зелёный"
            else -> "Индикатор: жёлтый"
        }
        manager.createNotificationChannel(
            NotificationChannel(channelId(color), name, NotificationManager.IMPORTANCE_DEFAULT).apply {
                enableLights(true)
                lightColor = color
                enableVibration(false)
                setSound(null, null)
            })
    }

    fun show(c: Context, color: Int, force: Boolean = false, hold: Long = HOLD) {
        if (!force && !on(c)) return
        val app = c.applicationContext
        val manager = app.getSystemService(NotificationManager::class.java)
        clear?.let { main.removeCallbacks(it) }
        // у каждого цвета свой номер: отмена прежнего не гасит новый
        colors.indices.forEach { manager.cancel(ID + it) }
        channel(manager, color)
        val builder = if (Build.VERSION.SDK_INT >= 26) Notification.Builder(app, channelId(color))
        else @Suppress("DEPRECATION") Notification.Builder(app)
            .setLights(color, 500, 500)
            .setPriority(Notification.PRIORITY_HIGH)
        builder.setSmallIcon(R.drawable.ic_mic).setContentTitle("Voxum").setContentText("Индикатор")
        val id = ID + colors.indexOf(color).coerceAtLeast(0)
        manager.notify(id, builder.build())
        clear = Runnable { manager.cancel(id) }.also { main.postDelayed(it, hold) }
    }

    /** Красный, зелёный, жёлтый по очереди; за первые 5 секунд нужно погасить экран. */
    fun test(c: Context) {
        val app = c.applicationContext
        // без этого при погашенном экране процессор засыпает и уведомления не приходят
        app.getSystemService(PowerManager::class.java)
            .newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "voxum:led").acquire(35_000L)
        colors.forEachIndexed { i, color ->
            main.postDelayed({ show(app, color, true) }, 5000L + i * 7000L)
        }
    }

    fun permitted(c: Context) = Build.VERSION.SDK_INT < 33 ||
        c.checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) == PackageManager.PERMISSION_GRANTED

    fun request(a: Activity) {
        if (Build.VERSION.SDK_INT >= 33) a.requestPermissions(arrayOf(Manifest.permission.POST_NOTIFICATIONS), 9)
    }

    fun openSettings(a: Activity) {
        val pkg = a.packageName
        val notifications = Intent("android.settings.APP_NOTIFICATION_SETTINGS")
            .putExtra("android.provider.extra.APP_PACKAGE", pkg)
            .putExtra("app_package", pkg)
            .putExtra("app_uid", a.applicationInfo.uid)
        val details = Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:$pkg"))
        runCatching { a.startActivity(notifications) }
            .onFailure { runCatching { a.startActivity(details) } }
    }
}
