package demo.order;

import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import org.junit.jupiter.api.Test;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;

class FeatureFlagsConfigControllerTest {

  @Test
  void returnsDisabledConfigByDefaultWithoutExposingToken() throws Exception {
    FeatureFlagsConfigController controller =
        new FeatureFlagsConfigController(false, "", "", "demo", "mall-demo", "rum-app-1", "");
    MockMvc mockMvc = MockMvcBuilders.standaloneSetup(controller).build();

    mockMvc
        .perform(get("/api/demo/feature-flags-config"))
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.enabled").value(false))
        .andExpect(jsonPath("$.environment").value("demo"))
        .andExpect(jsonPath("$.project").value("mall-demo"))
        .andExpect(jsonPath("$.flags.checkoutAutoCoupon").value("checkout.auto_coupon"))
        .andExpect(jsonPath("$.clientToken").doesNotExist())
        .andExpect(jsonPath("$.endpoint").doesNotExist());
  }

  @Test
  void returnsNormalizedConfigWhenEnabledWithValidEndpointAndToken() throws Exception {
    FeatureFlagsConfigController controller =
        new FeatureFlagsConfigController(
            true,
            "https://openway.guance.com///",
            "demo-public-client-token",
            "demo",
            "mall-demo",
            "rum-app-1",
            "checkout.auto_coupon");
    MockMvc mockMvc = MockMvcBuilders.standaloneSetup(controller).build();

    mockMvc
        .perform(get("/api/demo/feature-flags-config"))
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.enabled").value(true))
        .andExpect(jsonPath("$.endpoint").value("https://openway.guance.com"))
        .andExpect(jsonPath("$.clientToken").value("demo-public-client-token"))
        .andExpect(jsonPath("$.applicationId").value("rum-app-1"))
        .andExpect(jsonPath("$.mode").value("remote_ofrep"))
        .andExpect(jsonPath("$.flags.checkoutAutoCoupon").value("checkout.auto_coupon"));
  }

  @Test
  void disablesConfigWhenEndpointIsInvalid() throws Exception {
    FeatureFlagsConfigController controller =
        new FeatureFlagsConfigController(
            true,
            "https://user:pass@openway.guance.com",
            "demo-public-client-token",
            "demo",
            "mall-demo",
            "rum-app-1",
            "checkout.auto_coupon");
    MockMvc mockMvc = MockMvcBuilders.standaloneSetup(controller).build();

    mockMvc
        .perform(get("/api/demo/feature-flags-config"))
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.enabled").value(false))
        .andExpect(jsonPath("$.clientToken").doesNotExist());
  }
}
