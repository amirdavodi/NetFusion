package com.netfusion.app

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.enableEdgeToEdge
import androidx.activity.compose.setContent
import com.netfusion.app.ui.NetFusionApp

class MainActivity : ComponentActivity() {
    private val engine by lazy { Engine.get(this) }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge(
            statusBarStyle = SystemBarStyle.dark(0xFF080D12.toInt()),
            navigationBarStyle = SystemBarStyle.dark(0xFF111A22.toInt())
        )
        setContent { NetFusionApp(engine) }
    }

    override fun onStart() {
        super.onStart()
        engine.onVisible()
    }

    override fun onStop() {
        engine.onHidden()
        super.onStop()
    }
}
