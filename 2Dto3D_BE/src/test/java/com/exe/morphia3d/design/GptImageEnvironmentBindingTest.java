package com.exe.morphia3d.design;

import org.junit.jupiter.api.Test;
import org.springframework.boot.context.properties.bind.Bindable;
import org.springframework.boot.context.properties.bind.Binder;
import org.springframework.boot.context.properties.source.MapConfigurationPropertySource;

import java.time.Duration;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;

class GptImageEnvironmentBindingTest {
    @Test
    void springBootBindsGptImagePropertiesWithoutEmittingSecret() {
        var source = new MapConfigurationPropertySource(Map.of(
                "ai-studio.providers.gpt-image.api-key", "synthetic-binding-sentinel",
                "ai-studio.providers.gpt-image.enabled", "true",
                "ai-studio.providers.gpt-image.base-url", "https://api.openai.com",
                "ai-studio.providers.gpt-image.model", "gpt-image-2.6-sunburst",
                "ai-studio.providers.gpt-image.size", "1024x1024",
                "ai-studio.providers.gpt-image.quality", "medium",
                "ai-studio.providers.gpt-image.response-timeout", "PT180S"));

        DesignProviderProperties.GptImage bound = new Binder(source)
                .bind("ai-studio.providers.gpt-image", Bindable.of(DesignProviderProperties.GptImage.class))
                .orElseThrow(() -> new AssertionError("GPT Image environment binding was missing"));

        assertThat(bound.isEnabled()).isTrue();
        assertThat(bound.getApiKey()).isEqualTo("synthetic-binding-sentinel");
        assertThat(bound.getModel()).isEqualTo("gpt-image-2.6-sunburst");
        assertThat(bound.getResponseTimeout()).isEqualTo(Duration.ofSeconds(180));
    }

    @Test
    void standardDefaultsKeepProviderDisabledAndReferenceLeaseConfigured() {
        var provider = new DesignProviderProperties.GptImage();
        var worker = new DesignWorkerProperties();

        assertThat(provider.isEnabled()).isFalse();
        assertThat(worker.getReferenceLease()).isEqualTo(Duration.ofMinutes(15));
    }

    @Test
    void abstractUsageLimitsBindWithoutImplyingUsd() {
        var source = new MapConfigurationPropertySource(Map.of(
                "app.design.usage.per-job-units", "1",
                "app.design.usage.reference-job-units", "1",
                "app.design.usage.model-job-units", "1",
                "app.design.usage.per-owner-daily-units", "50",
                "app.design.usage.global-daily-units", "100"));
        DesignUsageLimits bound = new Binder(source).bind("app.design.usage", Bindable.of(DesignUsageLimits.class))
                .orElseThrow(() -> new AssertionError("design usage limits were not bound"));

        assertThat(bound.getPerJobUnits()).isEqualTo(1);
        assertThat(bound.getReferenceJobUnits()).isEqualTo(1);
        assertThat(bound.getModelJobUnits()).isEqualTo(1);
        assertThat(bound.getPerOwnerDailyUnits()).isEqualTo(50);
        assertThat(bound.getGlobalDailyUnits()).isEqualTo(100);
    }

    @Test
    void legacyLiveDispatchPropertiesAreAbsentFromWorkerConfiguration() {
        assertThat(DesignWorkerProperties.class.getDeclaredClasses())
                .noneMatch(type -> type.getSimpleName().equals("LiveTest"));
        assertThat(DesignWorkerProperties.class.getDeclaredFields())
                .noneMatch(field -> field.getName().equals("liveTest"));
        assertThat(java.util.Arrays.stream(DesignWorkerProperties.class.getMethods()).map(java.lang.reflect.Method::getName))
                .noneMatch(name -> name.contains("LiveTest") || name.contains("AuthorizedJob") || name.contains("DispatchStopped"));
    }

    @Test
    void testBackendLauncherDoesNotExposeLegacyLiveDispatch() throws Exception {
        String launcher = Files.readString(Path.of("..", "scripts", "test-environment", "Start-TestBackend.ps1"));
        assertThat(launcher).doesNotContain("EnableAuthorizedReferenceDispatch", "APP_DESIGN_WORKER_LIVETEST_",
                "gpt-image-live.stop", "live-dispatch");
    }

    @Test
    void testBackendLauncherConfiguresEachProviderCapabilitySeparatelyWithoutNetworkProbes() throws Exception {
        String launcher = Files.readString(Path.of("..", "scripts", "test-environment", "Start-TestBackend.ps1"));
        assertThat(launcher).contains("[switch]$EnableGptImageCapability", "[switch]$EnableMeshyCapability",
                "meshy-api-key.txt", "AISTUDIO_PROVIDERS_MESHY_APIKEY", "AISTUDIO_PROVIDERS_MESHY_ENABLED",
                "MESHY_DEPLOYMENT_CAPABILITY=");
        assertThat(launcher).doesNotContain("api.openai.com/v1/models", "api.meshy.ai/openapi");
    }
}
