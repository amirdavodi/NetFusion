package com.netfusion.app

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import com.netfusion.app.cloudflare.SecretStore
import com.netfusion.app.data.Store
import com.netfusion.app.ui.NetFusionApp

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge(
            statusBarStyle = SystemBarStyle.dark(0xFF080D12.toInt()),
            navigationBarStyle = SystemBarStyle.dark(0xFF111A22.toInt())
        )
        val store = Store(this)
        val secrets = SecretStore(this)
        setContent { NetFusionApp(store, secrets) }
    }
}
