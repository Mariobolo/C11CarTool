# Offline JVM tests (no car, no Android instrumentation)

Run from repository root on Windows:

```powershell
powershell -NoProfile -ExecutionPolicy Bypass -File tests\offline\run.ps1
```

Requires JDK 17 (`javac`/`java` on PATH or `JAVA_HOME` set). The script compiles the production classes listed below against the small stubs in `stubs/`, then runs the test mains in `tests/`. It exits non-zero on any failure. No Gradle/Android SDK/network/car is required.

Production sources compiled: `ActiveLinkManager`, `MiniJson`, `VehicleSignalNormalizer`, `VehicleState`, `shared/ActiveLinkClient`, `BootAdbManager`, `PumpBudget`, `ChannelFallback`.
Stubs are minimal test doubles only; they are not production implementations.

`AuditRegressionTest` covers: old SSE handler must not steal the new connection hello on re-attach; failed renew must not mutate subscriptions.
`BootAdbManagerTest` covers the BootAdb state machine (exit=2/empty-stdout car behavior, force diagnostics, bounds, finish consistency).
`PumpBudgetTest` covers the pump single-run budget clamp (positive timeout clamped to [30s, 60s]; default 15s raised to 30s floor; >60s truncated; <=0 uses 60s) — added 2026-12-21 because the first N-14 cut declared the 30s floor without applying it.
`ChannelFallbackTest` covers the channel-failure fallback policy: pump results (busy / budget-exhausted timeout / exec error) never auto-fallback to a weaker channel; non-pump channelFailed behavior is unchanged.
Note: WebServer/Wheel/DVR security fixes are not covered by these pure-JVM tests; they need Android/instrumentation or on-car validation.
