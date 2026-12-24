package com.netfusion.app.ui

import androidx.compose.foundation.layout.*
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Home
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material.icons.filled.Speed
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
    var installed by remember { mutableStateOf(store.install != null) }
    var tab by remember { mutableStateOf(0) }
    val direction = if (persian) LayoutDirection.Rtl else LayoutDirection.Ltr
    val language = { fa: Boolean -> persian = fa; store.persian = fa }
    CompositionLocalProvider(LocalPersian provides persian, LocalLayoutDirection provides direction) {
        MaterialTheme(
            colorScheme = darkColorScheme(
                background = Bg, surface = Panel, primary = Green, onPrimary = Bg,
                secondary = Blue, onBackground = White, onSurface = White,
                surfaceVariant = Raised, onSurfaceVariant = Muted, outline = Outline, outlineVariant = Line,
                surfaceContainer = Panel, error = Red
            )
        ) {
            val install = store.install
            Scaffold(
                containerColor = Bg,
                bottomBar = {
                    if (installed && install != null) NavigationBar(containerColor = Panel) {
                        listOf(
                            Triple(0, Icons.Default.Home, tr("Home", "خانه")),
                            Triple(1, Icons.Default.Speed, tr("Routes", "مسیرها")),
                            Triple(2, Icons.Default.Settings, tr("Settings", "تنظیمات"))
                        ).forEach { (index, icon, label) ->
                            NavigationBarItem(
                                selected = tab == index, onClick = { tab = index },
                                icon = { Icon(icon, contentDescription = label) }, label = { Text(label) },
                                colors = NavigationBarItemDefaults.colors(
                                    selectedIconColor = Bg, selectedTextColor = Green, indicatorColor = Green,
                                    unselectedIconColor = Muted, unselectedTextColor = Muted
                                )
                            )
                        }
                    }
                }
            ) { padding ->
                Box(Modifier.fillMaxSize().padding(padding).statusBarsPadding()) {
                    when {
                        !installed || install == null ->
                            SetupScreen(store, secrets, persian, language, onChanged = { installed = store.install != null; tab = 0 })
                        tab == 0 -> HomeScreen(install, store, goRoutes = { tab = 1 })
                        // "Routes" holds the Worker, the subscription and the radar.
                        tab == 1 -> SetupScreen(store, secrets, persian, language, onChanged = { installed = store.install != null; tab = 0 })
                        else -> SettingsScreen(store, persian, language)
                    }
                }
            }
        }
    }
}
