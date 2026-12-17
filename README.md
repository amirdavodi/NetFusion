# NetFusion

Android network monitoring app, built toward multi-path bonding.

## 0.2.0 Beta (Milestone 1)
- Real ping, jitter, probe failure rate and device throughput with live charts
- All networks Android exposes, measured per path; optional mobile data alongside Wi-Fi
- Speed test per path, or on all paths at the same time
- Mode-aware path recommendation, usage statistics, CSV export
- Persian (RTL) and English

## Not implemented yet
VPNService tunnel, failover, bonding server, accounts, subscriptions, admin panel,
background monitoring. Modes do not reroute traffic.

## Limits
- One app cannot normally use two Wi-Fi networks at once.
- Ping is TCP connect time, not ICMP or game-server latency.

## Build
GitHub Actions runs unit tests, builds a debug APK and publishes it under Releases.

See CHANGELOG.md and ROADMAP.md.
