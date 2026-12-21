package com.netfusion.app.ui

import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.unit.LayoutDirection
import com.netfusion.app.cloudflare.SecretStore
import com.netfusion.app.data.Store

@Composable
fun NetFusionApp(store: Store, secrets: SecretStore) {
    var persian by remember { mutableStateOf(store.persian) }
    val direction = if (persian) LayoutDirection.Rtl else LayoutDirection.Ltr
    CompositionLocalProvider(LocalPersian provides persian, LocalLayoutDirection provides direction) {
        MaterialTheme(
            colorScheme = darkColorScheme(
                background = Bg, surface = Panel, primary = Green, onPrimary = Bg,
                secondary = Blue, onBackground = White, onSurface = White,
                surfaceVariant = Raised, onSurfaceVariant = Muted, outline = Outline, outlineVariant = Line,
                surfaceContainer = Panel, error = Red
            )
        ) {
            Scaffold(containerColor = Bg) { padding ->
                Box(Modifier.fillMaxSize().padding(padding).statusBarsPadding()) { SetupScreen(store, secrets, persian) { persian = it; store.persian = it } }
            }
        }
    }
}
