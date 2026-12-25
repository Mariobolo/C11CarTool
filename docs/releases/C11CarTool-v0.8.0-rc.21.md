# C11CarTool v0.8.0-rc.21（离线构建，未装车）

- 大小：3121715 B
- SHA-256：c45a8c7553604fe7317487f247a4daf82a21a66b90bc9cfae6ba468b8dd0985b
- 变更：全屏仪表盘新增让位模式切换（SharedPreferences c11_cartool/dash_mode，默认 1005 安全）：
  - 1004 模式（carpark 同款，实验）：投屏自动只发 native SOME/IP 1004=1（meditation_pub 0x9047/0x9048，group 37168），成功后启动 overlay；停止/退出恢复 1004=0、1005=0；不再发 1005。
  - 1005 模式（稳定 fallback）：保持原 1004=0 → 1005=1 自动清空流程。
  - 页面新增模式切换按钮、当前模式说明、手动“仪表盘让位1004（实验）”按钮；运行中禁止切换模式。
- 依据：carpark carparksub.log 证实 pub1004 start → registered+notify（1004=1）、
otify 0（1004=0），助手由 DFX root 运行；旧 /sdcard/.c/pubinit.log 为 meditation_pub/svc=36935/inst=36936/grp=37168/evt=1004。
- 待实车验证：驻车原仪表状态发 native 1004=1 看是否冻结；若冻结，选 1004 模式投屏验证 overlay 是否直接可见；不行切回 1005。未装车。
