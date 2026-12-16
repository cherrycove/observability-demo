# Android detail View 回放标记修复

2026-11-27，观测云演示Demo，`mall_app_android`。SDK 故障定位及发布验证，
云端查询范围为北京时间 12:44–13:10；不是 Session 聚合周期优化。

## 根因与修复

官方 `ft-sdk:1.7.5` 的 `FTDBManager.updateViewExtraAttr` 查询 `rum_view`
时使用默认投影，第一列是 TEXT `id`，却以 `cursor.getInt(0)>0` 判断记录存在。
Android SQLite 将字母开头的 UUID 转为 0，因而跳过属性更新；部分零前缀和
整数溢出 ID 也受影响。这是 SDK 本地持久化错误，发生在上传之前。

Replay 回调先把内存中 active View 标为有回放，再异步更新 SQLite。
Error 使用内存上下文，View 汇总从数据库读取，所以同一 detail 的 Error
和 Replay 都存在，View 却可能缺少 `session_has_replay`。
控制台顶部按钮使用当前 View 的标记，故置灰；Session 入口判断另一条记录。

使用实际官方 AAR 和 Android SQLite 的独立进程测试复现了原截图两个 ID：
home `15fb54ed46644f4b80c21a103c6c927e` 更新成功，detail
`babbb5ae1b43454ea03f3a2a11e1c1bb` 更新失败。测试没有上传模拟 RUM。

本地补丁改用 `moveToFirst()` 判断记录存在，try-with-resources 关闭游标。
发布依赖为 `ft-sdk:1.7.5-replayflag01`，包含之前的永久 ID 遍历修复；
Replay 保持 `0.1.9-alpha03-jankfix01`。官方基础产物 SHA 被固定，只有清单
列出的类被替换。SDK 自报版本仍是 1.7.5，以 APK 和产物哈希识别本地修复。

## 发布与自动验证

- APK `2.3.33` / code `26` / Android 7.0+，保留包名和应用数据覆盖安装。
  本地、GCP 安装文件、设备实际 base.apk 和公网下载 SHA256 全部为
  `28d180d10e7c7e7cecade730169c30f9f08d7ea5e2821ae0100ccc3644a44a58`。
- GCP 下载及 Compose APK 元数据已同步，仅重建 order-service 容器，保留
  既有镜像。模拟器、商城与车机 gateway/video 的服务 PID/启动时间不变。
- 正式 K8s 使用线上 revision 44 的原 Chart/values，只更新 APK 元数据。
  服务端 dry-run 对象比较确认唯一差异是 order-service 的 APK version；
  生效 revision `45`，Chart/App/Java 镜像仍 `2.4.9`。业务 Secret、Service
  和其余 Deployment spec 保持不变。公开 `/api/demo/config` 返回 APK 2.3.33。
- 114 项应用测试、typecheck、lint 通过；11,178 项遍历断言及 10 组压缩
  回归通过。实际 Android 原版缺陷回归 9 项、补丁回归 19 项通过，覆盖
  字母/数字/零/溢出 ID、精确参数匹配、重复更新、空/不存在 ID 和异常清理。
- 最终 APK 验证了回放版本、ABI、压缩、遍历和数据库补丁；四个 ABI 的
  native crash 开关与符号 Build ID 匹配。同次构建的 R8/Hermes/native
  符号保存在 `mobile-app/build/releases/2.3.33/`，未上传平台。

## 真实故障与回放验收

通过 App 正常操作触发“请求成功但持续加载”，为覆盖字母开头 ID 做了有限
次数导航。ADB 操作期间使用限时 240 秒 activity 心跳，随后自动结束；未修改
空闲策略配置。验证后恢复故障，应用按原策略回到 Android Home 并停止。

最终样本：

| 字段 | 值 |
| --- | --- |
| fault_run_id | `fault-mwyic1bn-kdsp8jao` |
| session_id | `759a304b4bdb4763a6cf8ddbfcc14032` |
| detail view_id | `f67b0d128425490d95a71adc089544d9` |
| View 开始 | 12:54:49.594 CST |
| ContentNotReady | 12:54:53.440 CST |
| View/错误文档 create_time | 12:55:13.288 CST |

只读查询设备 SQLite，确认该字母开头的 detail **未关闭时**，
`extra_attr.session_has_replay=true`；原始出站 HTTP 报文解压后也为 true，
云端 View 和 ContentNotReady Error 均为 1。当前 View 对应的 Replay
索引及完整快照存在。文档 create_time 不等同于首次可查询时间。

打开原版控制台该 detail，顶部“会话重放”按钮 `disabled=false`。
直接点击按钮打开播放器，实际播放到 02:20–02:21，显示详情的加载遮罩和
对应 ContentNotReady 事件；未修改浏览器按钮、播放逻辑或遥测字段。

[已验收回放](https://console.guance.com/rum/sessionReplay?app_id=mall_app_android&view_id=f67b0d128425490d95a71adc089544d9&session_id=759a304b4bdb4763a6cf8ddbfcc14032&ts=1795755293440&w=<workspace-id>)

详细查询、只读 DB 结果、出站字段摘要、按钮和播放截图位于
`owl-reports/android-replay-flag-fix-20261127/`。查询均校验 DQL，最终证据
success=true、partial=false、has_more=false；没有将短暂空查询当作丢失。

## 边界与恢复

修复只影响新采集记录，不回填历史漏标。没有录到画面的短启动/后台 View
仍可合法缺少标记；Session 汇总批处理仍独立存在。本轮未扩容、未改采样率、
未改视频服务，也未提交订单或进行 C++ 崩溃重测。

GCP 备份：`/home/cherry/mall-demo-web/releases/android-replay-flag-2333-20261127/backup/`。
正式 K8s 备份及 dry-run：`/root/apk-metadata-2.3.33/`，含私有配置，不提交仓库。
APK 回退应从旧行为重建更高 versionCode，不能卸载清数据绕过降级限制。
GCP 可恢复备份 APK 下载文件和旧 Compose overlay，仅重建 order-service；
K8s 元数据可在确认没有后续部署后回退到 revision 44。恢复后重新核对下载
SHA、安装版本、公开配置和业务健康。
