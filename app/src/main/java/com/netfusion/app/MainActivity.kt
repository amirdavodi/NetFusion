package com.netfusion.app

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import com.netfusion.app.ui.NetFusionApp

class MainActivity : ComponentActivity() {
    private val engine by lazy { Engine.get(this) }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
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
