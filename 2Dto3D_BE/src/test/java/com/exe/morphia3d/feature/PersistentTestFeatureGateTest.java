package com.exe.morphia3d.feature;

import com.exe.morphia3d.config.FeatureGateConfiguration;
import org.junit.jupiter.api.Test;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;

import static org.assertj.core.api.Assertions.assertThat;

class PersistentTestFeatureGateTest {
    private final ApplicationContextRunner runner = new ApplicationContextRunner()
            .withUserConfiguration(FeatureGateConfiguration.class)
            .withInitializer(context -> context.getEnvironment().setActiveProfiles("persistent-test"));

    @Test
    void persistentTestAllowsOnlyTheAiFeatureGate() {
        runner.withPropertyValues("app.features.ai.enabled=true")
                .run(context -> {
                    assertThat(context).hasNotFailed();
                    assertThat(context.getBean(FeatureGate.class).isEnabled(FeatureFamily.AI)).isTrue();
                    assertThat(context.getBean(FeatureGate.class).isEnabled(FeatureFamily.PAYMENT)).isFalse();
                });
    }

    @Test
    void persistentTestRejectsCommerceFeatureGates() {
        runner.withPropertyValues("app.features.cart.enabled=true")
                .run(context -> {
                    assertThat(context).hasFailed();
                    assertThat(context.getStartupFailure())
                            .hasStackTraceContaining("Only the AI feature gate may be enabled in persistent-test");
                });
    }

    @Test
    void persistentTestRejectsMixedProfiles() {
        new ApplicationContextRunner()
                .withUserConfiguration(FeatureGateConfiguration.class)
                .withInitializer(context -> context.getEnvironment().setActiveProfiles("persistent-test", "local"))
                .run(context -> assertThat(context).hasFailed());
    }
}
