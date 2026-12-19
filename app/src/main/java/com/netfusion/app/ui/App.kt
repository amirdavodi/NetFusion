package com.netfusion.app.ui

import androidx.compose.foundation.layout.*
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.netfusion.app.Engine

@Composable
fun NetFusionApp(engine: Engine) {
    var tab by rememberSaveable { mutableIntStateOf(0) }
    var account by rememberSaveable { mutableStateOf(false) }
    val direction = if (engine.persian) LayoutDirection.Rtl else LayoutDirection.Ltr
    CompositionLocalProvider(LocalPersian provides engine.persian, LocalLayoutDirection provides direction) {
        MaterialTheme(
            colorScheme = darkColorScheme(
                background = Bg, surface = Panel, primary = Green, onPrimary = Bg,
                secondary = Blue, onBackground = White, onSurface = White,
                surfaceVariant = Raised, onSurfaceVariant = Muted, outline = Outline, outlineVariant = Line,
                surfaceContainer = Panel, error = Red
            )
        ) {
            val items = listOf(
                Triple(tr("Dashboard", "داشبورد"), Icons.Default.Dashboard, 0),
                Triple(tr("Connections", "اتصال‌ها"), Icons.Default.Wifi, 1),
                Triple(tr("Modes", "حالت‌ها"), Icons.Default.Tune, 2),
                Triple(tr("Statistics", "آمار"), Icons.Default.ShowChart, 3),
                Triple(tr("Settings", "تنظیمات"), Icons.Default.Settings, 4)
            )
            Scaffold(
                containerColor = Bg,
                bottomBar = {
                    NavigationBar(containerColor = Panel, tonalElevation = 0.dp) {
                        items.forEach { (label, icon, index) ->
                            NavigationBarItem(
                                selected = tab == index, onClick = { tab = index; account = false },
                                icon = { Icon(icon, contentDescription = label) },
                                label = { Text(label, fontSize = 10.sp, maxLines = 1) },
                                colors = NavigationBarItemDefaults.colors(
                                    selectedIconColor = Green, selectedTextColor = Green, indicatorColor = Green.copy(alpha = .16f),
                                    unselectedIconColor = Muted, unselectedTextColor = Muted
                                )
                            )
                        }
                    }
                }
            ) { padding ->
                Box(Modifier.fillMaxSize().padding(padding).statusBarsPadding()) {
                    if (account) AccountScreen { account = false } else when (tab) {
                        0 -> DashboardScreen(engine) { account = true }
                        1 -> ConnectionsScreen(engine)
                        2 -> ModesScreen(engine)
                        3 -> StatisticsScreen(engine)
                        else -> SettingsScreen(engine)
                    }
                }
            }
        }
    }
}
