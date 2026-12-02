package com.exe.morphia3d.config;

import com.exe.morphia3d.security.JwtAuthFilter;
import com.exe.morphia3d.security.UserDetailsServiceImpl;
import com.exe.morphia3d.feature.FeatureGate;
import com.exe.morphia3d.feature.FeatureGateProperties;
import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockFilterChain;
import org.springframework.mock.env.MockEnvironment;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.web.filter.CorsFilter;
import org.springframework.web.cors.CorsConfiguration;

import java.io.IOException;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mock;

class SecurityConfigCorsTest {

    @Test
    void loopbackFrontendOriginIsLimitedToDevelopmentAndTestProfiles() {
        for (String profile : List.of("dev", "test")) {
            CorsConfiguration configuration = configurationFor(profile);
            assertThat(configuration.getAllowedOrigins()).contains("http://localhost:3000", "http://localhost:5173",
                    "http://127.0.0.1:3000");
        }

        CorsConfiguration production = configurationForWithAllowedOrigins("https://hosted.example.com");
        assertThat(production.getAllowedOrigins()).containsExactly("https://hosted.example.com")
                .doesNotContain("http://localhost:3000", "http://localhost:5173");
    }

    @Test
    void productionUsesOnlyExplicitHostedOrigins() {
        CorsConfiguration production = configurationForWithAllowedOrigins(
                "https://2dto3d.onrender.com,https://shop.example.com");

        assertThat(production.getAllowedOrigins())
                .containsExactly("https://2dto3d.onrender.com", "https://shop.example.com")
                .doesNotContain("http://localhost:3000", "http://localhost:5173");
    }

    @Test
    void productionRequiresValidExplicitOrigins() {
        assertThatThrownBy(() -> configurationFor("prod"))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("app.security.allowed-origins");
        assertThatThrownBy(() -> configurationForWithAllowedOrigins("https://example.com/path"))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> configurationForWithAllowedOrigins("http://example.com"))
                .isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void qaProfileAllowsTheLoopbackNginxOrigin() {
        CorsConfiguration qa = configurationFor("qa");

        assertThat(qa.getAllowedOrigins()).contains("http://127.0.0.1:8088");
    }

    @Test
    void persistentTestAllowsOnlyItsIsolatedFrontendOrigin() {
        String testFrontendOrigin = "http://127.0.0.1:3001";
        CorsConfiguration persistentTest = configurationFor("persistent-test");
        CorsConfiguration production = configurationForWithAllowedOrigins("https://hosted.example.com");

        assertThat(persistentTest.getAllowedOrigins()).contains(testFrontendOrigin);
        assertThat(production.getAllowedOrigins()).doesNotContain(testFrontendOrigin);
    }

    @Test
    void onlyTestProfileAddsAnExplicitEphemeralBrowserOrigin() {
        String ephemeralOrigin = "http://localhost:59352";

        assertThat(configurationFor("test", ephemeralOrigin).getAllowedOrigins()).contains(ephemeralOrigin);
        assertThat(configurationFor("prod", ephemeralOrigin).getAllowedOrigins()).doesNotContain(ephemeralOrigin);
        assertThat(configurationFor(new String[] {"prod", "test"}, ephemeralOrigin).getAllowedOrigins())
                .doesNotContain(ephemeralOrigin);
        assertThatThrownBy(() -> configurationFor("test", "https://example.com"))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> configurationFor("test", "http://localhost.evil:59352"))
                .isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void localAdmin3dDevAllowsItsAssignedFrontendOriginWithoutExpandingProductionCors() {
        String admin3dOrigin = "http://localhost:3002";

        assertThat(configurationFor("local", admin3dOrigin).getAllowedOrigins()).contains(admin3dOrigin);
        assertThat(configurationFor("prod", admin3dOrigin).getAllowedOrigins()).doesNotContain(admin3dOrigin);
        assertThat(configurationFor(new String[] {"prod", "local"}, admin3dOrigin).getAllowedOrigins())
                .doesNotContain(admin3dOrigin);
        assertThat(configurationFor(new String[] {"prod", "dev"}, admin3dOrigin).getAllowedOrigins())
                .doesNotContain(admin3dOrigin);
    }

    @Test
    void allowedOriginCanPreflightPostWithIdempotencyAndLegacyHeaders() throws Exception {
        String origin = "https://hosted.example.com";
        MockHttpServletResponse response = preflight("prod", origin, "POST",
                "Idempotency-Key, Authorization, Content-Type, X-Requested-With");

        assertThat(response.getHeader("Access-Control-Allow-Origin")).isEqualTo(origin);
        assertThat(response.getHeader("Access-Control-Allow-Credentials")).isEqualTo("true");
        assertThat(response.getHeader("Access-Control-Allow-Methods")).contains("POST");
        assertThat(response.getHeader("Access-Control-Allow-Headers"))
                .contains("Idempotency-Key", "Authorization", "Content-Type", "X-Requested-With")
                .doesNotContain("*");

        CorsConfiguration configuration = configurationForWithAllowedOrigins("https://hosted.example.com");
        assertThat(configuration.getAllowedMethods()).containsExactly("GET", "POST", "PUT", "PATCH", "DELETE", "OPTIONS");
        assertThat(configuration.getAllowedHeaders()).containsExactly(
                "Authorization", "Content-Type", "Range", "X-Requested-With", "Idempotency-Key").doesNotContain("*");
        assertThat(configuration.getExposedHeaders()).containsExactly("Accept-Ranges", "Content-Range", "Content-Length");
        assertThat(configuration.getAllowedOrigins()).doesNotContain("*");
    }

    @Test
    void preflightFromDisallowedOriginReceivesNoCorsGrant() throws Exception {
        MockHttpServletResponse response = preflight("prod", "https://unapproved.example", "POST", "Idempotency-Key");

        assertThat(response.getStatus()).isEqualTo(403);
        assertThat(response.getHeader("Access-Control-Allow-Origin")).isNull();
    }

    @Test
    void qaOriginIsGrantedOnlyByQaProfile() throws Exception {
        String qaOrigin = "http://127.0.0.1:8088";

        MockHttpServletResponse qaResponse = preflight("qa", qaOrigin, "POST", "Idempotency-Key");
        MockHttpServletResponse prodResponse = preflight("prod", qaOrigin, "POST", "Idempotency-Key");

        assertThat(qaResponse.getHeader("Access-Control-Allow-Origin")).isEqualTo(qaOrigin);
        assertThat(prodResponse.getHeader("Access-Control-Allow-Origin")).isNull();
    }

    @Test
    void developmentOnlyOriginIsNotGrantedByProductionProfile() throws Exception {
        String devOrigin = "http://127.0.0.1:3000";

        MockHttpServletResponse devResponse = preflight("dev", devOrigin, "POST", "Idempotency-Key");
        MockHttpServletResponse prodResponse = preflight("prod", devOrigin, "POST", "Idempotency-Key");

        assertThat(devResponse.getHeader("Access-Control-Allow-Origin")).isEqualTo(devOrigin);
        assertThat(prodResponse.getHeader("Access-Control-Allow-Origin")).isNull();
    }

    private CorsConfiguration configurationFor(String profile) {
        MockEnvironment environment = new MockEnvironment();
        environment.setActiveProfiles(profile);
        SecurityConfig config = new SecurityConfig(mock(UserDetailsServiceImpl.class), mock(JwtAuthFilter.class),
                environment, new FeatureGate(new FeatureGateProperties()));
        return config.corsConfigurationSource().getCorsConfiguration(new MockHttpServletRequest("GET", "/api/v1/me"));
    }

    private CorsConfiguration configurationFor(String profile, String testFrontendOrigin) {
        return configurationFor(new String[] {profile}, testFrontendOrigin);
    }

    private CorsConfiguration configurationFor(String[] profiles, String testFrontendOrigin) {
        MockEnvironment environment = new MockEnvironment()
                .withProperty("app.security.test-frontend-origin", testFrontendOrigin)
                .withProperty("app.security.allowed-origins", "https://hosted.example.com");
        environment.setActiveProfiles(profiles);
        SecurityConfig config = new SecurityConfig(mock(UserDetailsServiceImpl.class), mock(JwtAuthFilter.class),
                environment, new FeatureGate(new FeatureGateProperties()));
        return config.corsConfigurationSource().getCorsConfiguration(new MockHttpServletRequest("GET", "/api/v1/me"));
    }

    private CorsConfiguration configurationForWithAllowedOrigins(String allowedOrigins) {
        MockEnvironment environment = new MockEnvironment()
                .withProperty("app.security.allowed-origins", allowedOrigins);
        environment.setActiveProfiles("prod");
        SecurityConfig config = new SecurityConfig(mock(UserDetailsServiceImpl.class), mock(JwtAuthFilter.class),
                environment, new FeatureGate(new FeatureGateProperties()));
        return config.corsConfigurationSource().getCorsConfiguration(new MockHttpServletRequest("GET", "/api/v1/me"));
    }

    private MockHttpServletResponse preflight(String profile, String origin, String method, String headers)
            throws IOException, ServletException {
        MockEnvironment environment = new MockEnvironment()
                .withProperty("app.security.allowed-origins", "https://hosted.example.com");
        environment.setActiveProfiles(profile);
        SecurityConfig config = new SecurityConfig(mock(UserDetailsServiceImpl.class), mock(JwtAuthFilter.class),
                environment, new FeatureGate(new FeatureGateProperties()));

        MockHttpServletRequest request = new MockHttpServletRequest("OPTIONS", "/api/design/projects");
        request.addHeader("Origin", origin);
        request.addHeader("Access-Control-Request-Method", method);
        request.addHeader("Access-Control-Request-Headers", headers);
        MockHttpServletResponse response = new MockHttpServletResponse();
        FilterChain chain = new MockFilterChain();
        new CorsFilter(config.corsConfigurationSource()).doFilter(request, response, chain);
        return response;
    }
}
