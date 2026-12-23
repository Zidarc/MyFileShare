// What the user can switch on so everything works by itself. The app asks for one thing at a time and says why.
package com.zidarc.myfileshare

import android.Manifest.permission.POST_NOTIFICATIONS
import android.annotation.SuppressLint
import android.app.StatusBarManager
import android.content.ActivityNotFoundException
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.graphics.drawable.Icon
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.PowerManager
import android.provider.Settings
import android.view.accessibility.AccessibilityManager
import android.accessibilityservice.AccessibilityServiceInfo.FEEDBACK_ALL_MASK
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.setValue
import androidx.core.app.NotificationManagerCompat

enum class Step(val title: String, val why: String, val button: String, val optional: Boolean = false) {
    NOTIFICATIONS("Show what arrives", "You get a notification when your laptop sends something. One tap opens it.", "Allow"),
    BATTERY("Stay connected while the screen is off", "Android puts apps to sleep to save battery. This one needs almost none, but it has to stay reachable.", "Allow"),
    AUTOSTART("Start again after a restart", "This phone lets apps start by themselves only if you allow it. Look for Autostart, or for MyFileShare in the list, and switch it on.", "Open"),
    COPYING("Copy here, paste on your laptop", "Android only lets an accessibility service notice that you copied something. Find MyFileShare in the list and switch it on. It can't read your screen.", "Open the list", optional = true),
    TILE("One tap to send what you copied", "Adds a button next to Wi-Fi and Bluetooth.", "Add it", optional = true),
}

/**
 * Makers whose phones block apps from starting by themselves, and the screens where the user allows it. If none of them opens (vivo's
 * newest system keeps its list to itself, seen on OriginOS 6), our own page in Android's settings has to do.
 */
private val AUTOSTART = mapOf(
    "vivo" to listOf("com.vivo.permissionmanager/.activity.BgStartUpManagerActivity", "com.iqoo.secure/.ui.phoneoptimize.BgStartUpManager", "com.iqoo.secure/.ui.phoneoptimize.AddWhiteListActivity"),
    "xiaomi" to listOf("com.miui.securitycenter/com.miui.permcenter.autostart.AutoStartManagementActivity"),
    "oppo" to listOf("com.coloros.safecenter/.permission.startup.StartupAppListActivity", "com.coloros.safecenter/.startupapp.StartupAppListActivity"),
    "huawei" to listOf("com.huawei.systemmanager/.startupmgr.ui.StartupNormalAppListActivity"),
).let { it + mapOf("iqoo" to it.getValue("vivo"), "redmi" to it.getValue("xiaomi"), "poco" to it.getValue("xiaomi"), "realme" to it.getValue("oppo"), "oneplus" to it.getValue("oppo"), "honor" to it.getValue("huawei")) }

private val maker = Build.BRAND.lowercase()

/** Which steps the user said "done" or "not now" to. Android can't tell us everything. */
private val Context.answers get() = getSharedPreferences("setup", Context.MODE_PRIVATE)

/** The "web" version of the app can't do it: see app/build.gradle.kts. */
val canCopyByItself get() = BuildConfig.FLAVOR == "full"

fun steps() = Step.entries.filter {
    when (it) {
        Step.NOTIFICATIONS -> Build.VERSION.SDK_INT >= 33
        Step.AUTOSTART -> maker in AUTOSTART
        Step.COPYING -> canCopyByItself
        Step.TILE -> Build.VERSION.SDK_INT >= 33
        Step.BATTERY -> true
    }
}

fun Context.isDone(step: Step) = when (step) {
    Step.NOTIFICATIONS -> NotificationManagerCompat.from(this).areNotificationsEnabled()
    Step.BATTERY -> getSystemService(PowerManager::class.java).isIgnoringBatteryOptimizations(packageName)
    Step.COPYING -> getSystemService(AccessibilityManager::class.java).getEnabledAccessibilityServiceList(FEEDBACK_ALL_MASK).any { it.resolveInfo.serviceInfo.packageName == packageName }
    Step.AUTOSTART, Step.TILE -> answers.getBoolean("$step done", false)
}

/** Counts the answers, so the screens notice them. */
var answered by mutableIntStateOf(0)
    private set

fun Context.setDone(step: Step, done: Boolean = true) = answer("$step done", done)
fun Context.skip(step: Step) = answer("$step skipped", true)
private fun Context.answer(what: String, yes: Boolean) {
    answers.edit().putBoolean(what, yes).apply()
    answered++
}

/** What the home screen should ask for next. */
fun Context.nextStep() = steps().firstOrNull { !isDone(it) && !(it.optional && answers.getBoolean("$it skipped", false)) }

/** Opens the screen for a step. Notifications are asked for by the activity, because the answer comes back to it. */
@SuppressLint("BatteryLife") // staying reachable is what this app is for
fun Context.open(step: Step) {
    val me = Uri.fromParts("package", packageName, null)
    when (step) {
        Step.NOTIFICATIONS -> tryScreens(Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS).putExtra(Settings.EXTRA_APP_PACKAGE, packageName))
        Step.BATTERY -> tryScreens(Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS, me), Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS))
        Step.AUTOSTART -> tryScreens(*AUTOSTART[maker].orEmpty().map { Intent().setComponent(ComponentName.unflattenFromString(it)) }.toTypedArray(), Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, me))
        Step.COPYING -> {
            val ours = ComponentName(packageName, "com.zidarc.myfileshare.CopyService").flattenToString() // it only exists in one version of the app
            // Not official, but most phones then scroll to our entry and point at it.
            tryScreens(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS).putExtra(":settings:fragment_args_key", ours).putExtra(":settings:show_fragment_args", Bundle().apply { putString(":settings:fragment_args_key", ours) }))
        }
        Step.TILE -> if (Build.VERSION.SDK_INT >= 33) {
            val icon = Icon.createWithResource(this, R.drawable.ic_notice)
            getSystemService(StatusBarManager::class.java).requestAddTileService(ComponentName(this, CopiedTile::class.java), "Send copied", icon, mainExecutor) {} // CopiedTile hears about it
        }
    }
}

/** Every maker and version hides these somewhere else, so the first one that opens wins. */
fun Context.tryScreens(vararg screens: Intent): Boolean = screens.any {
    try {
        startActivity(it)
        true
    } catch (_: ActivityNotFoundException) { false } catch (_: SecurityException) { false }
}
