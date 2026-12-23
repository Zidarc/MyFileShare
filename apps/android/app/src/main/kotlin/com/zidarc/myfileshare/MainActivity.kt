package com.zidarc.myfileshare

import android.content.Intent
import android.content.Intent.FLAG_ACTIVITY_LAUNCHED_FROM_HISTORY
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import com.zidarc.myfileshare.core.Invitation
import com.zidarc.myfileshare.ui.Screens
import com.zidarc.myfileshare.ui.Theme

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        enableEdgeToEdge()
        super.onCreate(savedInstanceState)
        if (savedInstanceState == null && intent.flags and FLAG_ACTIVITY_LAUNCHED_FROM_HISTORY == 0) take(intent)
        setContent { Theme { Screens() } }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        take(intent)
    }

    /** The laptop's code, from the camera app or from the button on the website. */
    private fun take(intent: Intent) {
        intent.dataString?.let(Invitation::parse)?.let(app.engine::invited)
    }

    /** Somebody looks at the screen: make sure what it says is true. */
    override fun onStart() {
        super.onStart()
        app.engine.check()
    }
}
