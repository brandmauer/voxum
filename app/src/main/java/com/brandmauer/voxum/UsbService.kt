package com.brandmauer.voxum

import android.accessibilityservice.AccessibilityService
import android.app.KeyguardManager
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.os.BatteryManager
import android.os.SystemClock
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityNodeInfo
import android.widget.Toast

/** Включает режим «Передача файлов» при подключении к компьютеру. */
class UsbService : AccessibilityService() {
    private var waitUntil = 0L
    private var handled = false

    private val receiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            if (intent.action == Intent.ACTION_USER_PRESENT) {
                registerReceiver(null, IntentFilter(USB_STATE))?.let { check(it) }
            } else {
                check(intent)
            }
        }
    }

    override fun onServiceConnected() {
        val filter = IntentFilter(USB_STATE)
        filter.addAction(Intent.ACTION_USER_PRESENT)
        registerReceiver(receiver, filter)
    }

    private fun check(state: Intent) {
        if (!state.getBooleanExtra("connected", false)) {
            handled = false
            waitUntil = 0
            return
        }
        val battery = registerReceiver(null, IntentFilter(Intent.ACTION_BATTERY_CHANGED))
        val usb = battery?.getIntExtra(BatteryManager.EXTRA_PLUGGED, 0) ==
            BatteryManager.BATTERY_PLUGGED_USB
        val locked = (getSystemService(Context.KEYGUARD_SERVICE) as KeyguardManager).isKeyguardLocked
        if (handled || locked || !usb || state.getBooleanExtra("mtp", false)) return
        handled = true
        waitUntil = SystemClock.uptimeMillis() + 8000
        try {
            startActivity(
                Intent()
                    .setClassName(
                        "com.android.settings",
                        "com.android.settings.deviceinfo.UsbModeChooserActivity"
                    )
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            )
        } catch (e: Exception) {
            waitUntil = 0
            Toast.makeText(this, "Окно выбора режима USB не открылось", Toast.LENGTH_LONG).show()
        }
    }

    override fun onAccessibilityEvent(event: AccessibilityEvent?) {
        if (SystemClock.uptimeMillis() > waitUntil) return
        val root = rootInActiveWindow ?: return
        if (root.packageName?.toString() != "com.android.settings") return
        for (label in listOf("Передача файлов", "Перенос файлов", "File transfer", "MTP")) {
            var node: AccessibilityNodeInfo? =
                root.findAccessibilityNodeInfosByText(label).firstOrNull()
            while (node != null && !node.isClickable) node = node.parent
            if (node?.performAction(AccessibilityNodeInfo.ACTION_CLICK) == true) {
                waitUntil = 0
                performGlobalAction(GLOBAL_ACTION_BACK)
                return
            }
        }
    }

    override fun onInterrupt() {}

    override fun onUnbind(intent: Intent?): Boolean {
        runCatching { unregisterReceiver(receiver) }
        return super.onUnbind(intent)
    }

    private companion object {
        const val USB_STATE = "android.hardware.usb.action.USB_STATE"
    }
}
