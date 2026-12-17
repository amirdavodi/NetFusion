package com.netfusion.app

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

private val Bg = Color(0xFF080D12)
private val Panel = Color(0xFF111A22)
private val Green = Color(0xFF39E6A3)
private val Blue = Color(0xFF48B8FF)
private val Muted = Color(0xFF91A2B1)
private val White = Color(0xFFF3F7FA)

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContent { NetFusionApp() }
    }
}

@Composable
fun NetFusionApp() {
    var selectedMode by remember { mutableStateOf("Smart Auto") }
    var connected by remember { mutableStateOf(false) }
    var selectedTab by remember { mutableIntStateOf(0) }

    MaterialTheme(
        colorScheme = darkColorScheme(
            background = Bg, surface = Panel, primary = Green,
            secondary = Blue, onBackground = White, onSurface = White
        )
    ) {
        Scaffold(
            containerColor = Bg,
            bottomBar = {
                NavigationBar(containerColor = Panel, contentColor = Muted) {
                    val items = listOf("Home", "Links", "Modes", "Stats", "Settings")
                    val icons = listOf(Icons.Default.Dashboard, Icons.Default.Wifi,
                        Icons.Default.Tune, Icons.Default.ShowChart, Icons.Default.Settings)
                    items.forEachIndexed { index, label ->
                        NavigationBarItem(
                            selected = selectedTab == index,
                            onClick = { selectedTab = index },
                            icon = { Icon(icons[index], contentDescription = label) },
                            label = { Text(label, fontSize = 10.sp) },
                            colors = NavigationBarItemDefaults.colors(
                                selectedIconColor = Green,
                                selectedTextColor = Green,
                                indicatorColor = Green.copy(alpha = 0.12f),
                                unselectedIconColor = Muted,
                                unselectedTextColor = Muted
                            )
                        )
                    }
                }
            }
        ) { padding ->
            when (selectedTab) {
                0 -> Dashboard(
                    modifier = Modifier.padding(padding),
                    selectedMode = selectedMode,
                    onMode = { selectedMode = it },
                    connected = connected,
                    onConnect = { connected = !connected }
                )
                else -> PlaceholderPage(
                    modifier = Modifier.padding(padding),
                    title = listOf("Home", "Connections", "Modes", "Statistics", "Settings")[selectedTab],
                    subtitle = "This section is planned for the next development milestone."
                )
            }
        }
    }
}

@Composable
private fun Dashboard(
    modifier: Modifier,
    selectedMode: String,
    onMode: (String) -> Unit,
    connected: Boolean,
    onConnect: () -> Unit
) {
    LazyColumn(
        modifier = modifier.fillMaxSize(),
        contentPadding = PaddingValues(18.dp),
        verticalArrangement = Arrangement.spacedBy(16.dp)
    ) {
        item {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text("NETFUSION", color = White, fontSize = 21.sp, fontWeight = FontWeight.Black, letterSpacing = 2.sp)
                    Text("MULTI-PATH NETWORK CONTROL", color = Muted, fontSize = 9.sp, letterSpacing = 1.5.sp)
                }
                Surface(color = Green.copy(alpha = .12f), shape = CircleShape) {
                    Text("BETA", color = Green, modifier = Modifier.padding(horizontal = 12.dp, vertical = 6.dp), fontSize = 10.sp, fontWeight = FontWeight.Bold)
                }
            }
        }
        item {
            Surface(color = Panel, shape = RoundedCornerShape(22.dp), modifier = Modifier.fillMaxWidth()) {
                Column(Modifier.padding(18.dp), horizontalAlignment = Alignment.CenterHorizontally) {
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                        Text("NETWORK STATUS", color = Muted, fontSize = 10.sp, letterSpacing = 1.2.sp)
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Box(Modifier.size(7.dp).background(if (connected) Green else Color(0xFFFFB74D), CircleShape))
                            Spacer(Modifier.width(6.dp))
                            Text(if (connected) "PROTECTED" else "DISCONNECTED", color = if (connected) Green else Color(0xFFFFB74D), fontSize = 10.sp, fontWeight = FontWeight.Bold)
                        }
                    }
                    Spacer(Modifier.height(20.dp))
                    Text("—", color = Green, fontSize = 48.sp, fontWeight = FontWeight.Light)
                    Text("Mbps", color = Muted, fontSize = 12.sp)
                    Spacer(Modifier.height(8.dp))
                    Text("LIVE THROUGHPUT", color = Muted, fontSize = 9.sp, letterSpacing = 1.5.sp)
                    Spacer(Modifier.height(18.dp))
                    Button(
                        onClick = onConnect,
                        colors = ButtonDefaults.buttonColors(containerColor = if (connected) Color(0xFF263541) else Green, contentColor = if (connected) White else Bg),
                        shape = RoundedCornerShape(14.dp),
                        modifier = Modifier.fillMaxWidth().height(48.dp)
                    ) {
                        Icon(if (connected) Icons.Default.Stop else Icons.Default.PlayArrow, contentDescription = null)
                        Spacer(Modifier.width(8.dp))
                        Text(if (connected) "DISCONNECT" else "START OPTIMIZATION", fontWeight = FontWeight.Bold)
                    }
                    Spacer(Modifier.height(9.dp))
                    Text("UI preview • live bonding engine not connected yet", color = Muted, fontSize = 10.sp)
                }
            }
        }
        item {
            Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                MetricCard("PING", "—", "ms", Modifier.weight(1f))
                MetricCard("JITTER", "—", "ms", Modifier.weight(1f))
                MetricCard("LOSS", "—", "%", Modifier.weight(1f))
            }
        }
        item {
            SectionTitle("PERFORMANCE MODE")
            Column(verticalArrangement = Arrangement.spacedBy(9.dp)) {
                ModeRow("Smart Auto", "Automatically choose the best routing policy", Icons.Default.AutoMode, selectedMode == "Smart Auto") { onMode("Smart Auto") }
                ModeRow("Gaming", "Prioritize latency, jitter and packet loss", Icons.Default.SportsEsports, selectedMode == "Gaming") { onMode("Gaming") }
                ModeRow("Download Boost", "Prioritize aggregate throughput", Icons.Default.Download, selectedMode == "Download Boost") { onMode("Download Boost") }
                ModeRow("Stability", "Prioritize continuity and failover", Icons.Default.Shield, selectedMode == "Stability") { onMode("Stability") }
            }
        }
        item {
            SectionTitle("CONNECTIONS")
            Surface(color = Panel, shape = RoundedCornerShape(16.dp), modifier = Modifier.fillMaxWidth()) {
                Column(Modifier.padding(15.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    ConnectionLine("Current network", "Android default route", "Standby")
                    HorizontalDivider(color = Color(0xFF263541))
                    ConnectionLine("Additional paths", "Device / OS dependent", "Not available")
                }
            }
        }
        item {
            Text("Important: Android usually exposes one default Wi‑Fi route to ordinary apps. Multi-Wi‑Fi bonding requires supported hardware or a relay/router architecture.", color = Muted, fontSize = 10.sp, lineHeight = 15.sp)
        }
    }
}

@Composable
private fun MetricCard(label: String, value: String, unit: String, modifier: Modifier) {
    Surface(color = Panel, shape = RoundedCornerShape(15.dp), modifier = modifier) {
        Column(Modifier.padding(13.dp)) {
            Text(label, color = Muted, fontSize = 9.sp, letterSpacing = 1.sp)
            Spacer(Modifier.height(8.dp))
            Row(verticalAlignment = Alignment.Bottom) {
                Text(value, color = White, fontSize = 22.sp, fontWeight = FontWeight.SemiBold)
                Spacer(Modifier.width(3.dp))
                Text(unit, color = Muted, fontSize = 10.sp, modifier = Modifier.padding(bottom = 3.dp))
            }
        }
    }
}

@Composable
private fun SectionTitle(title: String) {
    Text(title, color = White, fontSize = 12.sp, fontWeight = FontWeight.Bold, letterSpacing = 1.2.sp)
}

@Composable
private fun ModeRow(title: String, description: String, icon: androidx.compose.ui.graphics.vector.ImageVector, selected: Boolean, onClick: () -> Unit) {
    Surface(
        onClick = onClick,
        color = if (selected) Green.copy(alpha = .10f) else Panel,
        shape = RoundedCornerShape(15.dp),
        border = androidx.compose.foundation.BorderStroke(1.dp, if (selected) Green.copy(alpha = .65f) else Color(0xFF1E2A34)),
        modifier = Modifier.fillMaxWidth()
    ) {
        Row(Modifier.padding(13.dp), verticalAlignment = Alignment.CenterVertically) {
            Surface(color = if (selected) Green.copy(alpha = .15f) else Color(0xFF1B2933), shape = RoundedCornerShape(11.dp)) {
                Icon(icon, contentDescription = null, tint = if (selected) Green else Blue, modifier = Modifier.padding(10.dp).size(20.dp))
            }
            Spacer(Modifier.width(12.dp))
            Column(Modifier.weight(1f)) {
                Text(title, color = White, fontWeight = FontWeight.SemiBold, fontSize = 13.sp)
                Text(description, color = Muted, fontSize = 10.sp)
            }
            RadioButton(selected = selected, onClick = onClick, colors = RadioButtonDefaults.colors(selectedColor = Green, unselectedColor = Muted))
        }
    }
}

@Composable
private fun ConnectionLine(name: String, detail: String, status: String) {
    Row(verticalAlignment = Alignment.CenterVertically) {
        Icon(Icons.Default.Router, contentDescription = null, tint = Blue, modifier = Modifier.size(20.dp))
        Spacer(Modifier.width(10.dp))
        Column(Modifier.weight(1f)) {
            Text(name, color = White, fontSize = 12.sp, fontWeight = FontWeight.Medium)
            Text(detail, color = Muted, fontSize = 10.sp)
        }
        Text(status, color = Muted, fontSize = 10.sp)
    }
}

@Composable
private fun PlaceholderPage(modifier: Modifier, title: String, subtitle: String) {
    Column(modifier.fillMaxSize().padding(24.dp), verticalArrangement = Arrangement.Center, horizontalAlignment = Alignment.CenterHorizontally) {
        Icon(Icons.Default.Construction, contentDescription = null, tint = Green, modifier = Modifier.size(42.dp))
        Spacer(Modifier.height(14.dp))
        Text(title, color = White, fontSize = 22.sp, fontWeight = FontWeight.Bold)
        Spacer(Modifier.height(6.dp))
        Text(subtitle, color = Muted, fontSize = 12.sp)
    }
}
