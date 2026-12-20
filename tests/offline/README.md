# Offline JVM tests (no car, no Android instrumentation)

Run from repository root on Windows:

```powershell
powershell -NoProfile -ExecutionPolicy Bypass -File tests\offline\run.ps1
```

Requires JDK 17 (`javac`/`java` on PATH or `JAVA_HOME` set). The script compiles the production classes listed below against the small stubs in `stubs/`, then runs the test mains in `tests/`. It exits non-zero on any failure. No Gradle/Android SDK/network/car is required.

Production sources compiled: `ActiveLinkManager`, `MiniJson`, `VehicleSignalNormalizer`, `VehicleState`, `shared/ActiveLinkClient`, `BootAdbManager`.
Stubs are minimal test doubles only; they are not production implementations.

`AuditRegressionTest` covers: old SSE handler must not steal the new connection hello on re-attach; failed renew must not mutate subscriptions.
`BootAdbManagerTest` covers the BootAdb state machine (exit=2/empty-stdout car behavior, force diagnostics, bounds, finish consistency).
Note: WebServer/Wheel/DVR security fixes are not covered by these pure-JVM tests; they need Android/instrumentation or on-car validation.
