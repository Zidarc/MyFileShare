package com.zidarc.myfileshare

import android.app.Activity
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Intent
import java.io.File

/**
 * Only in test builds: copies something the way another app does, without anybody tapping on the phone. In `adb shell`:
 * `am start -n com.zidarc.myfileshare.debug/com.zidarc.myfileshare.TryCopyActivity --es text hello`, or `--es file <a path of ours>`.
 * With `--ez send true` it then does what the tile and the notification's button do.
 */
class TryCopyActivity : Activity() {
    private var copied = false

    override fun onWindowFocusChanged(focused: Boolean) {
        if (!focused || copied) return
        copied = true
        val file = intent.getStringExtra("file")?.let(::File)?.let { it.copyTo(newCopy(File(cacheDir, "copied"), it.name), overwrite = true) }
        val clip = if (file != null) ClipData.newUri(contentResolver, "test", shared(file)) else ClipData.newPlainText("test", intent.getStringExtra("text"))
        getSystemService(ClipboardManager::class.java).setPrimaryClip(clip)
        if (intent.getBooleanExtra("send", false)) startActivity(Intent(this, SendCopiedActivity::class.java))
        window.decorView.postDelayed(::finish, 1500)
    }
}
