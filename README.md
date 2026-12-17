# NetFusion Android Starter

This is the first Android Studio project scaffold for NetFusion.

## What is included
- Kotlin + Jetpack Compose
- Dark premium dashboard UI
- Mode selection: Smart Auto, Gaming, Download Boost, Stability
- Navigation placeholders for Connections, Modes, Statistics and Settings
- Basic Android network permissions

## Important current limitation
This is a UI starter, not a working bonding VPN. The displayed throughput, ping, jitter and packet-loss values are intentionally placeholders. No traffic is being combined yet.

Android generally does not let a normal app independently bind traffic to multiple Wi-Fi networks at once. A real product needs a tested multi-path design, likely involving a relay server and supported secondary interfaces (for example cellular + Wi-Fi, USB Ethernet, or a dedicated multi-WAN router). A VPNService implementation and server-side packet scheduler are later milestones.

## Open
1. Install Android Studio.
2. Open this folder as a project.
3. Let Gradle sync.
4. Run on an Android 8.0+ device or emulator.

Package: `com.netfusion.app`
Version: `0.1.0`
