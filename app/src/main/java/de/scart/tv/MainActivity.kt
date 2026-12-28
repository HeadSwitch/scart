package de.scart.tv

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.runtime.remember
import de.scart.tv.ui.ScartRoot

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        (application as ScartApp).useLanguage()
        (application as ScartApp).vpn.autoStart()
        setContent { ScartRoot(remember { (application as ScartApp).newUi() }) }
    }

    override fun onDestroy() {
        super.onDestroy()
        if (isFinishing) (application as ScartApp).vpn.stop()
    }
}
