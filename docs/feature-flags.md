# Feature Flags 端到端演示指南（客户端 + 服务端）

本 Demo 已内置两个基于观测云 **Feature Flags（GFeature / OpenFeature SDK）** 的低侵入演示场景，默认关闭（`FEATURE_FLAGS_ENABLED=false`），开启后可在单 `demo` 环境下完整串联定向灰度、RUM/APM 指标拆解、一键强制覆盖止损、版本回滚和 A/B 转化追踪。

---

## 一、接入的两个场景

| 场景 | Flag Key | 类型 | SDK 渠道 | 接入位置 | 核心行为 |
| --- | --- | --- | --- | --- | --- |
| **场景 1：购物车智能自动选券** | `checkout.auto_coupon` | `Boolean` | 客户端（Web） | `shop.html` + `assets/gfeature-web.min.js` | `false`：原有常规结算；<br>`true`（1 本书）：自动立减 ¥15 并正常下单；<br>`true`（≥ 2 种书）：模拟“满减券 + 折扣券叠加冲突”，抛出 `AutoCouponStackingError` 上报 RUM Error 且阻止支付发出；同时上报曝光 `gfeature_flag_exposure` 与转化 `checkout_submit` / `checkout_success` |
| **场景 2：支付风控策略路由** | `payment.risk_strategy` | `String` | 服务端（Java） | `payment-service` (`PaymentRiskFlagService` / `PaymentController`) | `legacy`：常规 80~180ms 支付；<br>`fast_vip`：VIP 极速通道（20~50ms，命中 EdgeFlow VIP 100% 保留）；<br>`strict_v2`：运行新版 CPU 风控引擎（约 1200ms，跨过 EdgeFlow 1s 慢链路阈值 100% 保留，直观体现在 APM 耗时与 CPU Profile）；<br>`strict_v2_reject`：拦截支付返回 HTTP 422 |

两个场景均直接复用 Demo 已有登录身份（无需建新账号）：

- `demo-reader-001`（Demo Reader A，`user_tier=standard`）
- `demo-reader-002`（Demo Reader B，`user_tier=pro`）
- `demo-reader-003`（Demo Reader C，`user_tier=vip`）

未登录时自动回退到持久化匿名访客 `visitorId` 作为 `targetingKey`。

---

## 二、观测云控制台配置步骤

### 1. 在 `Feature Flags > 设置` 准备基础目录

1. **环境**：确认存在环境 Key 为 `demo` 的环境（与 `GFEATURE_ENVIRONMENT` 保持一致）。
2. **定向属性**：
   - `user_tier`：类型 `String`，SDK 渠道 `客户端与服务端`（取值 `standard` / `pro` / `vip` / `anonymous`）
   - `amount_cent`：类型 `Number`，SDK 渠道 `服务端`（订单金额，单位分，如 `9900`、`19800`）
3. **保存的过滤条件**：
   - 新建 **Saved List**，如 `beta_users`，填入 `demo-reader-003`（用于白名单试点）。

### 2. 创建并发布两个 Flag

#### Flag 1：`checkout.auto_coupon`
- 类型：`Boolean`，SDK 渠道：**仅客户端**，绑定商城 Web RUM 应用（与 `RUM_APPLICATION_ID` 一致）。
- 默认分支：`false`，关闭值：`false`。
- 建议定向规则（按演示阶段调整）：
  - **阶段 A（名单试用）**：引用 Saved List `beta_users` → 返回 `true`。
  - **阶段 B（灰度放量）**：匹配所有主体，设置 `5% → 30% → 100%` 灰度阶段或 50/50 权重。
- 在 `demo` 环境点击 **发布变更** 并 **启用**。

#### Flag 2：`payment.risk_strategy`
- 类型：`String`，SDK 渠道：**仅服务端**。
- 变体定义：
  - `legacy` = `legacy`（默认分支 & 关闭值）
  - `fast_vip` = `fast_vip`
  - `strict_v2` = `strict_v2`
  - `strict_v2_reject` = `strict_v2_reject`
- 建议定向规则：
  - 规则 1：`user_tier` 等于 `vip` → 返回 `fast_vip`
  - 规则 2：`amount_cent` 大于等于 `15000` → 返回 `strict_v2`
- 在 `demo` 环境点击 **发布变更** 并 **启用**。

---

## 三、启动 Demo 配置

### Docker Compose

在 `.env` 中启用（保留已有 `RUM_ENABLED=true` 和 `RUM_APPLICATION_ID`）：

```dotenv
FEATURE_FLAGS_ENABLED=true
GFEATURE_ENDPOINT=https://openway.guance.com
# 如浏览器访问的 DataWay 地址与容器内不同，可单独指定 GFEATURE_WEB_ENDPOINT
GFEATURE_WEB_ENDPOINT=https://openway.guance.com
GFEATURE_CLIENT_TOKEN=<工作空间 Client Token>
GFEATURE_ENVIRONMENT=demo
GFEATURE_MODE=local_snapshot
GFEATURE_METRICS_EXPORTER=datakit
```

重新启动：

```bash
docker compose -f compose.yaml -f compose.datakit.yaml up -d --build order-service payment-service gateway-service
```

### Helm（Kubernetes）

推荐将 `Client Token` 放入 Kubernetes Secret，不写入明文 values：

```bash
kubectl -n observability-demo create secret generic demo-gfeature \
  --from-literal=client-token="<工作空间 Client Token>"

helm upgrade --install demo charts/observability-demo \
  --namespace observability-demo \
  --set featureFlags.enabled=true \
  --set-string featureFlags.endpoint="https://openway.guance.com" \
  --set-string featureFlags.existingSecret="demo-gfeature" \
  --set-string featureFlags.environment="demo"
```

---

## 四、串联演示脚本（5 分钟走完所有亮点）

1. **白名单定向 & 多身份对比**：
   - 打开商城 `shop.html`，切到 `demo-reader-001`（Standard）打开购物车 → 普通结算，无自动选券；
   - 切到 `demo-reader-003`（VIP，在 `beta_users` 名单中）打开购物车 → 立刻出现「智能自动选券」徽章和 `-￥15.00` 抵扣。
2. **复现客户端叠加 Bug & RUM 按变体归因**：
   - 保持 `demo-reader-003`，往购物车加入 **2 本不同图书**并点击「去结算」→ 前端抛出 `AutoCouponStackingError`（支付请求未发出）；
   - 打开观测云 **RUM 查看器**：筛选 `gfeature_flag_evaluation` / `gfeature_flag_exposure` 和 Error，按 `gfeature_flag_auto_coupon_variant` 分组，可清晰看到错误全部集中在自动选券组。
3. **一键「强制覆盖」止损（无需发版/重启）**：
   - 在控制台打开 `checkout.auto_coupon` 的 `demo` 环境，点击 **强制覆盖 → `false`**；
   - 回到商城重新进入购物车（或刷新）→ 自动选券立即退回手动结算，2 本书顺利完成下单；同时控制台保留原有规则和灰度阶段，随时可「解除覆盖」。
4. **服务端动态风控 & APM / 指标联动**：
   - 用 `demo-reader-003`（VIP）下单 → 响应与 DDTrace Span Tag 显示 `payment.risk_strategy=fast_vip`（约 20~50ms）；
   - 用 `demo-reader-001`（Standard）加购金额 ≥ ¥150（`amount_cent >= 15000`）下单 → 命中 `strict_v2`，APM 耗时明显升至 ~1200ms（自动跨过 EdgeFlow 1s 尾采样阈值 100% 保留）且 CPU Profile 可见 `PaymentRiskEngine` 热点；
   - 在 `payment.risk_strategy` 详情页 **指标与影响** 查看服务端 `gfeature.evaluations` 变体分布，并用 **强制覆盖 → `legacy`** 或 **版本历史回滚** 让支付延迟瞬间回落。
5. **A/B 权重转化追踪**：
   - 将 `checkout.auto_coupon` 改为 50% / 50% 权重（单本下单），在 RUM Action 中对比 `gfeature_flag_exposure` 与 `gfeature_tracking`（`gfeature_event_name=checkout_success`）按 `gfeature_flag_auto_coupon_variant` 分组的转化表现。
