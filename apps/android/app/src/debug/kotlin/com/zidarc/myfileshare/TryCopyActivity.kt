package com.zidarc.myfileshare

import android.app.Activity
import android.content.ClipData
import android.content.ClipboardManager
import java.io.File

/**
 * Only in test builds: copies something the way another app does, without anybody tapping on the phone.
 * `adb shell am start -n com.zidarc.myfileshare.debug/com.zidarc.myfileshare.TryCopyActivity --es text hello` (or `--es picture <path>`)
 */
class TryCopyActivity : Activity() {
    override fun onWindowFocusChanged(focused: Boolean) {
        if (!focused || isFinishing) return
        val picture = intent.getStringExtra("picture")?.let { File(it).copyTo(newCopy(File(cacheDir, "copied"), "picture.png"), overwrite = true) }
        val clip = if (picture != null) ClipData.newUri(contentResolver, "test", shared(picture)) else ClipData.newPlainText("test", intent.getStringExtra("text"))
        getSystemService(ClipboardManager::class.java).setPrimaryClip(clip)
        window.decorView.postDelayed(::finish, 1500)
    }
}
