package demo.order;

import java.net.URI;
import java.util.LinkedHashMap;
import java.util.Map;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/demo")
class FeatureFlagsConfigController {
  static final String DEFAULT_CHECKOUT_COUPON_FLAG_KEY = "checkout.auto_coupon";

  private final boolean enabled;
  private final String endpoint;
  private final String clientToken;
  private final String environment;
  private final String project;
  private final String applicationId;
  private final String checkoutCouponFlagKey;

  FeatureFlagsConfigController(
      @Value("${feature-flags.enabled:false}") boolean enabled,
      @Value("${feature-flags.web-endpoint:${feature-flags.endpoint:}}") String endpoint,
      @Value("${feature-flags.client-token:}") String clientToken,
      @Value("${feature-flags.environment:${DD_ENV:demo}}") String environment,
      @Value("${feature-flags.project:${demo.project:mall-demo}}") String project,
      @Value("${rum.application-id:}") String applicationId,
      @Value("${feature-flags.checkout-coupon-flag-key:checkout.auto_coupon}")
          String checkoutCouponFlagKey) {
    this.endpoint = normalizeHttpEndpoint(endpoint);
    this.clientToken = trimOrEmpty(clientToken);
    this.environment = defaultIfBlank(environment, "demo");
    this.project = defaultIfBlank(project, "mall-demo");
    this.applicationId = trimOrEmpty(applicationId);
    this.checkoutCouponFlagKey =
        defaultIfBlank(checkoutCouponFlagKey, DEFAULT_CHECKOUT_COUPON_FLAG_KEY);
    this.enabled = enabled && !this.endpoint.isEmpty() && !this.clientToken.isEmpty();
  }

  @GetMapping("/feature-flags-config")
  Map<String, Object> featureFlagsConfig() {
    Map<String, Object> response = new LinkedHashMap<>();
    response.put("enabled", enabled);
    response.put("environment", environment);
    response.put("project", project);
    response.put("mode", "remote_ofrep");
    response.put("flags", Map.of("checkoutAutoCoupon", checkoutCouponFlagKey));
    if (enabled) {
      response.put("endpoint", endpoint);
      response.put("clientToken", clientToken);
      if (!applicationId.isEmpty()) {
        response.put("applicationId", applicationId);
      }
    }
    return response;
  }

  private static String normalizeHttpEndpoint(String raw) {
    String trimmed = trimOrEmpty(raw);
    if (trimmed.isEmpty()) {
      return "";
    }
    try {
      URI uri = URI.create(trimmed.replaceFirst("/+$", ""));
      if ((!"http".equalsIgnoreCase(uri.getScheme()) && !"https".equalsIgnoreCase(uri.getScheme()))
          || uri.getHost() == null
          || uri.getHost().isBlank()
          || uri.getRawUserInfo() != null
          || uri.getRawQuery() != null
          || uri.getRawFragment() != null) {
        return "";
      }
      return uri.toString();
    } catch (IllegalArgumentException ignored) {
      return "";
    }
  }

  private static String trimOrEmpty(String value) {
    return value == null ? "" : value.trim();
  }

  private static String defaultIfBlank(String value, String fallback) {
    String trimmed = trimOrEmpty(value);
    return trimmed.isEmpty() ? fallback : trimmed;
  }
}
