package com.zidarc.myfileshare

import android.content.Context
import android.content.Intent
import androidx.core.content.pm.ShortcutInfoCompat
import androidx.core.content.pm.ShortcutManagerCompat
import androidx.core.graphics.drawable.IconCompat
import com.zidarc.myfileshare.core.Computer

/** The same name as in res/xml/shortcuts.xml. */
private const val COMPUTER = "com.zidarc.myfileshare.COMPUTER"

/** Puts every laptop into Android's share menu, so sending is one tap on its name. */
fun Context.publishShortcuts(computers: List<Computer>) {
    ShortcutManagerCompat.setDynamicShortcuts(this, computers.take(4).map { computer ->
        ShortcutInfoCompat.Builder(this, computer.id).setShortLabel(computer.name.ifEmpty { "Laptop" }).setIcon(IconCompat.createWithResource(this, R.mipmap.ic_computer))
            .setCategories(setOf(COMPUTER)).setLongLived(true).setIntent(Intent(this, MainActivity::class.java).setAction(Intent.ACTION_VIEW)).build()
    })
}
