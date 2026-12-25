# C11Privilege v0.9.0-rc.14（已装车）

- 大小：2,738,364 B / SHA-256 `f329d62bb20ba4e89166e519e1f1c13729518894501f1c30f94c2cc9c8d474ab`
- LinkDaemonManager 支持自定义追加清单 `/sdcard/.c/someip/events_custom.txt`：启动时与自带 events351.txt（已扩到 397 个事件）做 TreeSet 并集去重后写运行时 events351.txt，单 daemon 订阅；车友自定义 ID 不覆盖自带清单、不重复订阅；原文仍走 ActiveLink raw.someip.<evt>。
- 上机：base rc.14 正常；native 1004/1005（meditation_pub 36935/36936/group37168）注册+notify 成功；raw UDP 发 1004 无效；397 事件中 46 个电机候选在 40 分钟行驶（drive_capture5）仍未出现。
