package demo.payment;

import dev.openfeature.sdk.Client;
import dev.openfeature.sdk.FlagEvaluationDetails;
import dev.openfeature.sdk.MutableContext;
import dev.openfeature.sdk.OpenFeatureAPI;
import io.gfeature.sdk.GFeatureConfig;
import io.gfeature.sdk.GFeatureProvider;
import io.gfeature.sdk.Mode;
import io.gfeature.sdk.TelemetryConfig;
import io.opentelemetry.api.metrics.MeterProvider;
import jakarta.annotation.PreDestroy;
import java.time.Duration;
import java.util.Locale;
import java.util.Set;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.slf4j.MDC;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

record PaymentRiskDecision(
    String flagKey,
    String strategy,
    String variant,
    String reason,
    boolean evaluated) {
  static final String DEFAULT_STRATEGY = "legacy";
  private static final Set<String> KNOWN_STRATEGIES =
      Set.of(DEFAULT_STRATEGY, "fast_vip", "strict_v2", "strict_v2_reject");

  static PaymentRiskDecision disabled(String flagKey) {
    return new PaymentRiskDecision(flagKey, DEFAULT_STRATEGY, null, "DISABLED", false);
  }

  static String normalizeStrategy(String raw) {
    if (raw == null || raw.isBlank()) {
      return DEFAULT_STRATEGY;
    }
    String normalized = raw.trim().toLowerCase(Locale.ROOT);
    return KNOWN_STRATEGIES.contains(normalized) ? normalized : DEFAULT_STRATEGY;
  }

  void applyCurrentSpanTags() {
    MDC.put("gfeature_flag_key", flagKey);
    MDC.put("payment_risk_strategy", strategy);
    if (variant != null && !variant.isBlank()) {
      MDC.put("gfeature_variant", variant);
    }
    if (reason != null && !reason.isBlank()) {
      MDC.put("gfeature_reason", reason);
    }
    try {
      Class<?> tracerClass =
          Class.forName("datadog.trace.bootstrap.instrumentation.api.AgentTracer");
      Object activeSpan = tracerClass.getMethod("activeSpan").invoke(null);
      applyToSpan(activeSpan);
    } catch (ReflectiveOperationException | LinkageError ignored) {
      // dd-java-agent is optional in local/unit test runs.
    }
  }

  private void applyToSpan(Object span) throws ReflectiveOperationException {
    if (span == null || !Boolean.TRUE.equals(span.getClass().getMethod("isValid").invoke(span))) {
      return;
    }
    setTags(span);
    Object localRoot = span.getClass().getMethod("getLocalRootSpan").invoke(span);
    if (localRoot != null
        && Boolean.TRUE.equals(localRoot.getClass().getMethod("isValid").invoke(localRoot))) {
      setTags(localRoot);
    }
  }

  private void setTags(Object span) throws ReflectiveOperationException {
    setTag(span, "gfeature.flag_key", flagKey);
    setTag(span, "payment.risk_strategy", strategy);
    setTag(span, "gfeature.variant", variant);
    setTag(span, "gfeature.reason", reason);
  }

  private static void setTag(Object span, String key, String value)
      throws ReflectiveOperationException {
    if (value != null && !value.isBlank()) {
      span.getClass().getMethod("setTag", String.class, String.class).invoke(span, key, value);
    }
  }
}

@Component
class PaymentRiskFlagService {
  static final String DEFAULT_FLAG_KEY = "payment.risk_strategy";
  private static final Logger log = LoggerFactory.getLogger(PaymentRiskFlagService.class);

  private final boolean enabled;
  private final String flagKey;
  private final OpenFeatureAPI api;
  private final Client client;

  @Autowired
  PaymentRiskFlagService(
      @Value("${feature-flags.enabled:false}") boolean enabled,
      @Value("${feature-flags.endpoint:}") String endpoint,
      @Value("${feature-flags.client-token:}") String clientToken,
      @Value("${feature-flags.environment:${DD_ENV:demo}}") String environment,
      @Value("${feature-flags.project:${demo.project:mall-demo}}") String project,
      @Value("${feature-flags.mode:local_snapshot}") String mode,
      @Value("${feature-flags.payment-risk-flag-key:payment.risk_strategy}") String flagKey,
      @Value("${feature-flags.refresh-interval-seconds:10}") int refreshIntervalSeconds,
      @Value("${feature-flags.timeout-ms:2000}") int timeoutMs) {
    this.flagKey = isBlank(flagKey) ? DEFAULT_FLAG_KEY : flagKey.trim();
    if (!enabled || isBlank(endpoint) || isBlank(clientToken)) {
      this.enabled = false;
      this.api = null;
      this.client = null;
      if (enabled) {
        log.warn(
            "Feature Flags enabled for payment-service but endpoint/client-token is missing; using fallback strategy={}",
            PaymentRiskDecision.DEFAULT_STRATEGY);
      }
      return;
    }

    OpenFeatureAPI isolatedApi = OpenFeatureAPI.createIsolated();
    Client resolvedClient = null;
    boolean active = false;
    try {
      GFeatureConfig config =
          GFeatureConfig.builder()
              .endpoint(endpoint.trim())
              .clientToken(clientToken.trim())
              .environment(isBlank(environment) ? "demo" : environment.trim())
              .project(isBlank(project) ? "mall-demo" : project.trim())
              .mode(parseMode(mode))
              .refreshInterval(Duration.ofSeconds(Math.max(2, refreshIntervalSeconds)))
              .timeout(Duration.ofMillis(Math.max(500, timeoutMs)))
              .telemetry(resolveTelemetryConfig())
              .build();
      GFeatureProvider provider = new GFeatureProvider(config);
      try {
        isolatedApi.setProviderAndWait(provider);
      } catch (RuntimeException initError) {
        log.warn(
            "GFeature provider initial sync did not complete immediately (will keep retrying in background): {}",
            initError.getMessage());
      }
      resolvedClient = isolatedApi.getClient("payment-service");
      active = true;
      log.info(
          "GFeature initialized for payment-service: flag_key={} environment={} mode={}",
          this.flagKey,
          config.environment(),
          config.mode().wireValue());
    } catch (RuntimeException error) {
      log.warn(
          "Failed to configure GFeature provider for payment-service; falling back to strategy={}: {}",
          PaymentRiskDecision.DEFAULT_STRATEGY,
          error.getMessage());
      try {
        isolatedApi.shutdown();
      } catch (RuntimeException ignored) {
        // Ignore cleanup failure when startup configuration failed.
      }
      isolatedApi = null;
    }

    this.enabled = active;
    this.api = isolatedApi;
    this.client = resolvedClient;
  }

  private PaymentRiskFlagService(String flagKey, OpenFeatureAPI api) {
    this.flagKey = isBlank(flagKey) ? DEFAULT_FLAG_KEY : flagKey.trim();
    this.enabled = api != null;
    this.api = api;
    this.client = api == null ? null : api.getClient("payment-service");
  }

  static PaymentRiskFlagService disabled() {
    return new PaymentRiskFlagService(DEFAULT_FLAG_KEY, null);
  }

  static PaymentRiskFlagService forTesting(String flagKey, OpenFeatureAPI api) {
    return new PaymentRiskFlagService(flagKey, api);
  }

  boolean isEnabled() {
    return enabled;
  }

  String flagKey() {
    return flagKey;
  }

  PaymentRiskDecision evaluate(PaymentRequest paymentRequest, RequestMetadata metadata) {
    if (!enabled || client == null) {
      return PaymentRiskDecision.disabled(flagKey);
    }

    String targetingKey = resolveTargetingKey(paymentRequest, metadata);
    MutableContext context = new MutableContext(targetingKey);
    context.add("user_tier", metadata.userTier() == null ? "anonymous" : metadata.userTier());
    context.add("amount_cent", paymentRequest.amountCent());
    context.add("auth_state", metadata.authState());

    try {
      FlagEvaluationDetails<String> details =
          client.getStringDetails(flagKey, PaymentRiskDecision.DEFAULT_STRATEGY, context);
      String strategy = PaymentRiskDecision.normalizeStrategy(details.getValue());
      String reason = details.getReason() == null ? "UNKNOWN" : details.getReason();
      if (details.getErrorCode() != null) {
        log.warn(
            "GFeature evaluation fallback: flag_key={} targeting_key={} error_code={} error_message={}",
            flagKey,
            targetingKey,
            details.getErrorCode(),
            details.getErrorMessage());
      }
      return new PaymentRiskDecision(flagKey, strategy, details.getVariant(), reason, true);
    } catch (RuntimeException error) {
      log.warn(
          "GFeature evaluation threw unexpectedly; using fallback strategy={}: {}",
          PaymentRiskDecision.DEFAULT_STRATEGY,
          error.getMessage());
      return new PaymentRiskDecision(
          flagKey, PaymentRiskDecision.DEFAULT_STRATEGY, null, "ERROR", true);
    }
  }

  @PreDestroy
  void shutdown() {
    if (api != null) {
      try {
        api.shutdown();
      } catch (RuntimeException ignored) {
        // Best-effort shutdown on JVM exit.
      }
    }
  }

  private static String resolveTargetingKey(PaymentRequest paymentRequest, RequestMetadata metadata) {
    if (metadata.userId() != null && !metadata.userId().isBlank()) {
      return metadata.userId();
    }
    if (metadata.visitorId() != null && !metadata.visitorId().isBlank()) {
      return metadata.visitorId();
    }
    return paymentRequest.orderId();
  }

  private static Mode parseMode(String mode) {
    if (isBlank(mode)) {
      return Mode.LOCAL_SNAPSHOT;
    }
    try {
      return Mode.parse(mode.trim());
    } catch (IllegalArgumentException ignored) {
      return Mode.LOCAL_SNAPSHOT;
    }
  }

  private static TelemetryConfig resolveTelemetryConfig() {
    String metricsExporter = System.getenv("GFEATURE_METRICS_EXPORTER");
    String datakitEndpoint = System.getenv("GFEATURE_DATAKIT_METRICS_ENDPOINT");
    if ("datakit".equalsIgnoreCase(metricsExporter) && !isBlank(datakitEndpoint)) {
      return TelemetryConfig.DEFAULT;
    }
    String otelExporter = System.getenv("OTEL_METRICS_EXPORTER");
    String otelEndpoint = System.getenv("OTEL_EXPORTER_OTLP_ENDPOINT");
    if (!isBlank(otelExporter) && !isBlank(otelEndpoint)) {
      return TelemetryConfig.DEFAULT;
    }
    // Keep provider operational in standalone/local runs without a metrics backend.
    return new TelemetryConfig(false, null, MeterProvider.noop());
  }

  private static boolean isBlank(String value) {
    return value == null || value.isBlank();
  }
}
