# 商城 Android 视频通道与缓冲优化（2026-11-27）

本次已上线商城 latest-frame 视频分片修复，未扩容。较大的 UDP 视频包在当前链路大量丢失，导致首帧无法解码并回退到缓冲较高的原生视频；将 codec payload 上限从 aiortc 的 1300 字节降至 1000 字节后，最新帧通道可以持续工作。没有定位到具体丢包路由或测得精确路径 MTU，因此不将某个 VPN、运营商或 GCP MTU 值认定为已确认根因。

## 实测对比

同一 GCP VM、同一浏览器和播放器版本，修改发送端后重新连接。以下是有限测试窗口的结果，不代表所有客户端和网络。

| 项目 | 修改前 | 修改后 |
| --- | --- | --- |
| 首帧/通道 | ICE 已连接，但 decoded/received frames 为 0，约 5 秒后回退原生 | 3 次刷新重连均保持 latest-frame，分别解码 304 / 315 / 315 帧 |
| 启动丢包 | 一次约 4 秒样本：received 101、lost 377、NACK 232、PLI 18 | 3 次重连样本 lost 为 1 / 0 / 0 |
| 接收缓冲 | 原生通道 22 个有效间隔，中位数约 1038 ms、最大 1449 ms | 约 397 秒 latest-frame 窗口，中位数 0.856 ms、P95 7.247 ms、最大 146.609 ms |
| 解码帧率 | 原生静态画面可能为 0，不能单凭此判定卡死 | 中位数 29 FPS；保持 720×1600 |
| 网络 RTT | 原生样本约 166 ms | 长窗口中位数 117 ms、P95 153 ms；网络条件会波动 |
| UDP 载荷长度采样 | 常见大包 1412 / 1416 字节 | 修改后样本大包为 1118 / 1119 字节 |

长窗口接收 58294 个包、报告丢失 167 个包，约 0.29%；累计 13 次 freeze、约 5.009 秒。95% 的一秒统计间隔没有丢包，但仍有短时抖动，不能宣称零丢包或完全无卡顿。UDP 采样只记录长度，不保存包内容；抓包 timeout 退出是有意限定时长，内核抓包丢包为 0。

第三次重连后的另一段约 331 秒窗口包含启动和滚动复测，仍保持 latest-frame，累计解码 9533 帧。缓冲中位数 1.014 ms、P95 18.817 ms；接收 71762、丢失 398 个包（约 0.55%），26 次 freeze 累计 8.499 秒。该窗口说明改善可以持续，但网络抖动和设备绘制停顿仍有进一步优化空间。

点击图书、返回首页及列表拖动均观察到相应画面。两个有明确 APK ACK 的 warm 操作为 `open_book:observability-engineering`（342.8 ms）和 `detail_back`（352.1 ms）；ACK 包含轮询和网络时间，并非纯 App 处理耗时。它们的首个画面变化采样约 1 秒，修改前两个样本约 2.03 / 4.05 秒。测试浏览器 iframe 的独立 rAF/video callback 采样只有约 2 次/秒，且其他点击存在 ACK timeout，因此这些数据不能作为可靠的交互 P95，也不能由 29 FPS 推断显示帧率。多步骤自动拖动本身耗时约 12 秒，其首个画面变化不能用于点击延迟对比。

冷启动与空闲策略仍在：冷启动到商城首页约 7–9 秒，与视频缓冲是不同问题。测试过程中观察到空闲后返回 Android Home，未修改 30 秒返回 Home / 再 15 秒关闭、ANR 保留及前台重开保护规则。

## 变更和部署范围

- VM：`mall-demo-kvm-emulator-poc`，项目 `twt-gcp-integration`，区域 `asia-east2-a`；保持 8 vCPU / 16 GiB。
- `packetization.py` 对 aiortc 1.14.0 的 VP8/H264 packetizer 设置 1000 字节 codec payload 上限；版本不符时要求重新验证，作用仅限当前 Python 进程。
- `bridge.py` 启动时安装适配器，固定诊断接口增加 `rtpPayloadMax`。
- 线上桥接代码比仓库旧；同步 `bridge.py`、`frames.py`、`config.py` 和新增适配器，保留相同商城默认分辨率、帧率、端口、包名和 idle 设置。未覆盖线上 `idle.py`、`control.py`、`discovery.py`、`playout.py`。
- 没有修改共享 venv 的第三方包、播放器发布产物、APK、业务数据、Helm 或版本配置；车载使用独立源码目录。
- 2026-11-27 **11:18:14 CST** 仅重启 `mall-demo-latest-video.service`，新 PID `2537386`，后续检查 active、NRestarts=0。
- 商城 emulator/gateway PID `945000 / 1735792`、车载 emulator/gateway/video PID `945004 / 1735789 / 1735790` 及启动时间与部署前一致。

60 秒主机采样的 CPU 平均 25.46%、单秒峰值 79.17%，最低可用内存 2.435 GiB，视频采集错误为 0。该窗口包含 App 启动，不能直接与上一轮较空闲窗口比较 CPU 增幅；没有持续资源耗尽证据。

既有浏览器若已经回退原生通道，需要刷新商城 Android 页面重新协商，才会使用修复后的最新帧通道。

## 验证

- Python 编译检查通过。
- pinned venv 内 media/lifecycle 9 项全部通过，无 skip；包含 VP8/H264 分片重组、RTP/IPv6/SRTP 包预算和版本拒绝测试。
- config 3、discovery 5、control 2、idle 7、实际线上 gateway 源码 9 项通过；合计 Python 35 项，另有 Node 播放器 29 项通过。
- 固定上游 commit 的播放器构建通过，输出仅留在 `/tmp/gcp-video-player-validation-20261127`，未发布新播放器。
- 原生恢复测试：调用当前播放器已有 `recoverConnection()` 后转到 `/ws-jsep`，实际 `videoSource=emulator-native`、`mediaReadiness=ready`，有 720×1600 解码画面；随后恢复默认 latest-frame 并完成 3 次重连。
- 线上 4 个文件的 SHA-256 与本地完全一致；`git diff --check` 通过。
- 测试浏览器关闭后，服务保持 active、NRestarts=0、captureErrors=0；peers/tracks 均为 0、sourceCaptureMs=null，采集已释放。Android 位于 Home，商城包无运行 PID，空闲回收正常。

原始样本保存在本机忽略目录 `owl-reports/gcp-android-video-fix-20261127/`，包含 startup、长连接、重连、动作、包长、主机资源和服务状态；不提交带部署访问路径的诊断明细。

## 备份与回滚

部署前完整源码备份：`/opt/mall-demo-webrtc/backups/video-latency-20261127/latest-video/`，相邻 `services-before.txt` 记录旧进程信息。旧源码没有 `config.py`、`packetization.py`。在 VM 上回滚本次改动可执行：

```sh
sudo install -m 0644 /opt/mall-demo-webrtc/backups/video-latency-20261127/latest-video/bridge.py /opt/mall-demo-webrtc/latest-video/bridge.py
sudo install -m 0644 /opt/mall-demo-webrtc/backups/video-latency-20261127/latest-video/frames.py /opt/mall-demo-webrtc/latest-video/frames.py
sudo rm -f /opt/mall-demo-webrtc/latest-video/config.py /opt/mall-demo-webrtc/latest-video/packetization.py
sudo systemctl restart mall-demo-latest-video.service
sudo systemctl is-active mall-demo-latest-video.service
```

之后刷新播放器并核对首帧、输入和服务日志。回滚只针对本次部署，后续版本若新增依赖应先重新核对；无需重启模拟器、车载或修改共享 venv。

## 参考

[GCP VPC MTU 文档](https://docs.cloud.google.com/vpc/docs/mtu) 与 [Cloud VPN MTU 注意事项](https://docs.cloud.google.com/network-connectivity/docs/vpn/concepts/mtu-considerations) 说明 UDP 路径需要关注报文大小和封装开销。本次选择保守分片上限，保留已有最短 playout 提示与失败回退，没有延长超时来掩盖首帧丢失。
