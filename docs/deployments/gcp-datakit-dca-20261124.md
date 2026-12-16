# GCP DataKit 与既有 DCA 接入记录

2026-11-24（Asia/Shanghai），在现有 GCP 演示主机安装 DataKit 2.19.2，接入「观测云演示Demo」及已部署的 DCA。

## 目标与生效配置

| 项目 | 实际值 |
|---|---|
| GCP 项目 / 区域 | `twt-gcp-integration` / `asia-east2-a` |
| 主机 | `mall-demo-kvm-emulator-poc`，Ubuntu 24.04.4，amd64 |
| IP | 公网 `35.241.68.75`；内网 `10.170.0.2` |
| 工作空间 | `观测云演示Demo` / `<workspace-id>` |
| DataKit | `2.19.2`，commit `18776eddc3`，systemd enabled / active / running |
| DataWay | `https://openway.guance.com`，复用主机已有该空间写入凭据 |
| DCA Web / WebSocket | `http://120.79.13.13:8000` / `ws://120.79.13.13:8000/ws` |
| HTTP API | `127.0.0.1:9529` |
| 资源限额 | 1 CPU 核、512 MB |
| APM 自动注入 | `disable` |
| 实际启用采集器 | `cpu,disk,diskio,mem,net,swap,system,hostobject` |

全局标签：`env=demo`、`project=guance-observability-demo`、`cloud_provider=gcp`、`gcp_project=twt-gcp-integration`、`region=asia-east2`、`zone=asia-east2-a`。

## DCA 接入机制

DataKit 需要显式配置 DCA 地址；配置后主动建立 WebSocket 连接，自动出现在对应工作空间的 DCA 列表中。它不会自动发现 DCA 服务地址。数据写入空间由 DataWay 凭据决定，DCA 地址负责管理连接，两者均需正确。

主配置 `/usr/local/datakit/conf.d/datakit.conf`：

```toml
[dca]
  enable = true
  websocket_server = "ws://120.79.13.13:8000/ws"
```

安装时对应环境变量为 `DK_DCA_ENABLE=on` 与 `DK_DCA_WEBSOCKET_SERVER=ws://120.79.13.13:8000/ws`。修改已有主配置后重启 `datakit.service`。

`hostobject.conf` 显式设置云厂商，避免启动时逐个探测其他云元数据服务：

```toml
[inputs.hostobject.tags]
  cloud_provider = "gcp"
```

参考：[官方 DCA 客户端配置](https://docs.guance.com/datakit/dca/)、[DataKit 主机安装](https://docs.guance.com/datakit/datakit-install/)。

## 安装与验证

- 通过已有 gcloud 登录和 SSH 用户 `cherry` 连接，使用 `sudo -n` 安装。
- 官方安装脚本来自 `https://static.guance.com/datakit-v2/install.sh`，本次固定版本 2.19.2；保留其签名、SHA256、大小与平台校验。
- 本次下载脚本 SHA256：`59b52d810b813e32088b42a8bb265dd53ba2cf83e18d71fa556d5061e21ee126`。
- 10:18:02 首次启动；10:19:33 设置 GCP 云厂商后重启 DataKit。未重启商城、车机的 emulator/gateway/video 服务，六项服务 PID 与启动时间和安装前一致。
- DCA 实际管理页面显示主机、版本 2.19.2、状态 running，并能读取采集器运行统计；重启后再次核实。
- 观测云查询确认 CPU 与内存最新数据约为 10:21:40，主机对象时间为 10:19:35，字段含 `cloud_provider=gcp`、`datakit_ver=2.19.2`。
- `ss` 核实 9529 仅监听 loopback；没有新增公网入站端口。
- 安装时额外传入的无效 `host_process` 默认项已从配置清除；实际启用的是表中八项采集器。清理不改变运行行为，原主配置备份保存在上述 root 私有目录。
- 仅安装主机采集；没有修改 APK、Web 镜像、Helm release、业务链路配置或发布 tag。

查询均通过 `owl.data.check_dql`，并读取 `owl.data.query` 返回文件，确认 `success=true`、`partial=false`、结果非空：

```text
O::HOST:(host, name, os, datakit_ver, cloud_provider) {host="mall-demo-kvm-emulator-poc"} LIMIT 5
M::cpu:(last(usage_total)) {host="mall-demo-kvm-emulator-poc"} BY host
M::mem:(last(used_percent)) {host="mall-demo-kvm-emulator-poc"} BY host
```

主机对象 measurement 是大写 `HOST`。小写 `host` 的空查询不能用来判断主机未上报。

原始查询、DCA 页面文字和服务器检查记录保存在本地忽略目录 `owl-reports/gcp-datakit-20261124/`。没有向记录或仓库写入 token；临时 Owl 配置在核验后删除，全局工作空间保持不变。

## 运维入口与回退

- [演示空间 DCA 入口](https://console.guance.com/integration/dca?lak=Integration&activeName=DCA&w=<workspace-id>)：点击「立即前往」，搜索 `mall-demo-kvm-emulator-poc`。
- 服务器私有安装日志与原 `hostobject.conf` 备份：`/root/datakit-install-20261124/`，仅 root 可读。日志可能含凭据，不应直接复制到聊天或仓库。
- 如需停止本次新增采集，在该主机执行 `sudo systemctl disable --now datakit.service`。保留配置便于恢复；本次没有执行回退或卸载。
