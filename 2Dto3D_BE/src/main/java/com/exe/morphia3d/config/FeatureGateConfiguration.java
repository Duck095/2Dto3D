package com.exe.morphia3d.config;

import com.exe.morphia3d.feature.FeatureGate;
import com.exe.morphia3d.feature.FeatureGateProperties;
import com.exe.morphia3d.config.PricingPolicyProperties;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.env.Environment;
import org.springframework.core.env.Profiles;
import java.util.Arrays;

@Configuration
@EnableConfigurationProperties({FeatureGateProperties.class, PricingPolicyProperties.class})
public class FeatureGateConfiguration {
    @Bean
    public FeatureGate featureGate(FeatureGateProperties properties, Environment environment) {
        if (environment.acceptsProfiles(Profiles.of("qa"))
                && (properties.anyEnabled() || properties.isAdminProductSnapshotUploadEnabled())) {
            throw new IllegalStateException("Restricted feature gates must remain disabled in the qa profile");
        }
        if (environment.acceptsProfiles(Profiles.of("persistent-test"))) {
            String[] active = environment.getActiveProfiles();
            if (active.length != 1 || !Arrays.asList(active).contains("persistent-test")) {
                throw new IllegalStateException("Persistent TEST requires the persistent-test profile to be active by itself");
            }
            boolean nonAiFeatureEnabled = properties.isEnabled(com.exe.morphia3d.feature.FeatureFamily.QUOTE)
                    || properties.isEnabled(com.exe.morphia3d.feature.FeatureFamily.CART)
                    || properties.isEnabled(com.exe.morphia3d.feature.FeatureFamily.ORDER)
                    || properties.isEnabled(com.exe.morphia3d.feature.FeatureFamily.CHECKOUT)
                    || properties.isEnabled(com.exe.morphia3d.feature.FeatureFamily.PAYMENT)
                    || properties.isAdminProductSnapshotUploadEnabled();
            if (nonAiFeatureEnabled) {
                throw new IllegalStateException("Only the AI feature gate may be enabled in persistent-test");
            }
        }
        return new FeatureGate(properties);
    }
}
