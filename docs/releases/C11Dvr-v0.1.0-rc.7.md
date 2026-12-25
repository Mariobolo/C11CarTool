# C11Dvr v0.1.0-rc.7（离线构建，未装车）

- 大小：741002 B
- SHA-256：dc56e009913dfa6294aee32ea45d4211777f7c9cae1a2b13f35673e9b940a2cc
- S0 SentrySession 自研哨兵状态机（纯 Java，尚未接入 RecordService，默认关闭）：
  - 状态 OFF/IDLE/ARMED/ACTIVE/FAULT；用户开关默认 false；未知/缺失输入 fail-closed（不布防/立即撤防）；
  - 驻车条件：locked && P/N && speed 0–0.5 && !ACC；连续满足 3s 防抖才 ARMED；
  - 移动/震动 score≥0.35 → ACTIVE，事件保持 30s 冷却回 ARMED；解锁/ACC ON/非驻车立即撤防；
  - 存储不可用 → FAULT（不降级写内部），恢复且条件满足回 IDLE 重新防抖；
  - 设计规格：docs/planning/SentrySession_Design.md。
- 版本 ersionCode 8 / ersionName 0.1.0-rc.7；离线构建成功；未接入服务/未装车。
