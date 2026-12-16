package demo.payment;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import dev.openfeature.sdk.OpenFeatureAPI;
import io.gfeature.sdk.GFeatureConfig;
import io.gfeature.sdk.GFeatureProvider;
import io.gfeature.sdk.Snapshot;
import io.gfeature.sdk.TelemetryConfig;
import io.opentelemetry.api.metrics.MeterProvider;
import org.junit.jupiter.api.Test;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;

class PaymentRiskFlagTest {
  private static final String SNAPSHOT_JSON =
      """
      {
        "schemaVersion": 1,
        "evaluatorVersion": 1,
        "project": "mall-demo",
        "environment": "demo",
        "revision": 1,
        "flags": {
          "payment.risk_strategy": {
            "key": "payment.risk_strategy",
            "type": "string",
            "enabled": true,
            "offVariant": "legacy",
            "variants": {
              "legacy": "legacy",
              "fast_vip": "fast_vip",
              "strict_v2": "strict_v2",
              "strict_v2_reject": "strict_v2_reject"
            },
            "rules": [
              {
                "id": "vip-fast-lane",
                "conditions": [
                  {"attribute": "user_tier", "operator": "equals", "value": "vip"}
                ],
                "serve": {"variant": "fast_vip"}
              },
              {
                "id": "high-amount-strict-v2",
                "conditions": [
                  {"attribute": "amount_cent", "operator": "greater_or_equal", "value": 15000}
                ],
                "serve": {"variant": "strict_v2"}
              },
              {
                "id": "blocked-user",
                "conditions": [
                  {"attribute": "targetingKey", "operator": "equals", "value": "blocked-demo-user"}
                ],
                "serve": {"variant": "strict_v2_reject"}
              }
            ]
          }
        }
      }
      """;

  @Test
  void evaluatesVipFastLaneHighAmountStrictV2AndRejectViaGFeatureSnapshot() throws Exception {
    OpenFeatureAPI api = OpenFeatureAPI.createIsolated();
    Snapshot snapshot = Snapshot.fromJson(SNAPSHOT_JSON);
    GFeatureConfig config =
        GFeatureConfig.builder()
            .project("mall-demo")
            .environment("demo")
            .initialSnapshot(snapshot)
            .telemetry(new TelemetryConfig(false, null, MeterProvider.noop()))
            .build();
    api.setProviderAndWait(new GFeatureProvider(config));
    PaymentRiskFlagService service =
        PaymentRiskFlagService.forTesting(PaymentRiskFlagService.DEFAULT_FLAG_KEY, api);
    MockMvc mockMvc =
        MockMvcBuilders.standaloneSetup(new PaymentController(new FaultState(), service, 1800, 1500, 120))
            .build();

    try {
      // VIP user -> fast_vip
      mockMvc
          .perform(
              post("/api/payments/pay")
                  .contentType(MediaType.APPLICATION_JSON)
                  .header("X-Demo-User-Id", "demo-reader-003")
                  .header("X-Demo-User-Tier", "vip")
                  .content(
                      """
                      {"orderId":"ord-vip-1","amountCent":9900}
                      """))
          .andExpect(status().isOk())
          .andExpect(jsonPath("$.status").value("PAID"))
          .andExpect(jsonPath("$.riskStrategy").value("fast_vip"))
          .andExpect(jsonPath("$.riskFlagKey").value("payment.risk_strategy"))
          .andExpect(jsonPath("$.riskFlagVariant").value("fast_vip"))
          .andExpect(jsonPath("$.riskFlagReason").value("TARGETING_MATCH"));

      // High-amount standard user -> strict_v2 (runs PaymentRiskEngine)
      mockMvc
          .perform(
              post("/api/payments/pay")
                  .contentType(MediaType.APPLICATION_JSON)
                  .header("X-Demo-User-Id", "demo-reader-001")
                  .header("X-Demo-User-Tier", "standard")
                  .content(
                      """
                      {"orderId":"ord-big-1","amountCent":19800}
                      """))
          .andExpect(status().isOk())
          .andExpect(jsonPath("$.status").value("PAID"))
          .andExpect(jsonPath("$.riskStrategy").value("strict_v2"))
          .andExpect(jsonPath("$.riskFlagVariant").value("strict_v2"))
          .andExpect(jsonPath("$.latencyMs").value(org.hamcrest.Matchers.greaterThanOrEqualTo(100)));

      // Standard small order -> default legacy
      mockMvc
          .perform(
              post("/api/payments/pay")
                  .contentType(MediaType.APPLICATION_JSON)
                  .header("X-Demo-User-Id", "demo-reader-001")
                  .header("X-Demo-User-Tier", "standard")
                  .content(
                      """
                      {"orderId":"ord-std-1","amountCent":9900}
                      """))
          .andExpect(status().isOk())
          .andExpect(jsonPath("$.riskStrategy").value("legacy"))
          .andExpect(jsonPath("$.riskFlagVariant").value("legacy"));

      // Reject variant -> HTTP 422
      mockMvc
          .perform(
              post("/api/payments/pay")
                  .contentType(MediaType.APPLICATION_JSON)
                  .header("X-Demo-User-Id", "blocked-demo-user")
                  .header("X-Demo-User-Tier", "standard")
                  .content(
                      """
                      {"orderId":"ord-block-1","amountCent":9900}
                      """))
          .andExpect(status().isUnprocessableEntity());
    } finally {
      service.shutdown();
    }
  }

  @Test
  void disabledFlagServiceAlwaysReturnsLegacyWithoutFlagMetadata() throws Exception {
    PaymentRiskFlagService disabled = PaymentRiskFlagService.disabled();
    assertThat(disabled.isEnabled()).isFalse();

    MockMvc mockMvc =
        MockMvcBuilders.standaloneSetup(new PaymentController(new FaultState(), disabled, 1800, 1500, 120))
            .build();

    mockMvc
        .perform(
            post("/api/payments/pay")
                .contentType(MediaType.APPLICATION_JSON)
                .header("X-Demo-User-Id", "demo-reader-003")
                .header("X-Demo-User-Tier", "vip")
                .content(
                    """
                    {"orderId":"ord-disabled-1","amountCent":19800}
                    """))
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.riskStrategy").value("legacy"))
        .andExpect(jsonPath("$.riskFlagKey").doesNotExist());
  }
}
