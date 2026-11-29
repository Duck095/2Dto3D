package com.exe.morphia3d.feature;

import com.cloudinary.Cloudinary;
import com.exe.morphia3d.config.CloudinaryConfig;
import com.exe.morphia3d.config.CloudinaryIdentityProperties;
import com.exe.morphia3d.config.GlbAssetProviderConfiguration;
import com.exe.morphia3d.config.MediaStorageConfiguration;
import com.exe.morphia3d.config.QaMediaModeConfiguration;
import com.exe.morphia3d.service.GlbAssetProvider;
import com.exe.morphia3d.service.MediaLifecycleProperties;
import com.exe.morphia3d.service.MediaStorageProperties;
import com.exe.morphia3d.service.MediaStorageService;
import com.exe.morphia3d.service.MediaUploadProperties;
import com.exe.morphia3d.service.impl.CloudinaryGlbAssetProvider;
import com.exe.morphia3d.service.impl.QaDisabledMediaStorageService;
import com.exe.morphia3d.service.impl.UnavailableGlbAssetProvider;
import org.junit.jupiter.api.Test;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Import;
import org.springframework.web.server.ResponseStatusException;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class CloudinaryGlbProviderModeTest {
    @Test
    void qaDisabledModeUsesFailClosedProviderWithoutCloudinaryClient() {
        new ApplicationContextRunner()
                .withUserConfiguration(ProviderGraph.class)
                .withInitializer(context -> context.getEnvironment().setActiveProfiles("qa"))
                .withPropertyValues("cloudinary.cloud-name=qa-disabled")
                .run(context -> {
                    assertThat(context).hasNotFailed();
                    assertThat(context).hasSingleBean(GlbAssetProvider.class);
                    assertThat(context.getBean(GlbAssetProvider.class)).isInstanceOf(UnavailableGlbAssetProvider.class);
                    assertThat(context.getBean(MediaStorageService.class)).isInstanceOf(QaDisabledMediaStorageService.class);
                    assertThat(context).doesNotHaveBean(Cloudinary.class);
                    assertUnavailable(context.getBean(GlbAssetProvider.class));
                });
    }

    @Test
    void persistentTestModeUsesFailClosedProviderWithoutCloudinaryClient() {
        new ApplicationContextRunner()
                .withUserConfiguration(ProviderGraph.class)
                .withInitializer(context -> context.getEnvironment().setActiveProfiles("persistent-test"))
                .withPropertyValues("cloudinary.cloud-name=persistent-test-disabled")
                .run(context -> {
                    assertThat(context).hasNotFailed();
                    assertThat(context).hasSingleBean(GlbAssetProvider.class);
                    assertThat(context.getBean(GlbAssetProvider.class)).isInstanceOf(UnavailableGlbAssetProvider.class);
                    assertThat(context.getBean(MediaStorageService.class)).isInstanceOf(QaDisabledMediaStorageService.class);
                    assertThat(context).doesNotHaveBean(Cloudinary.class);
                    assertUnavailable(context.getBean(GlbAssetProvider.class));
                });
    }

    @Test
    void nonQaModeKeepsRealCloudinaryProviderRegistration() {
        new ApplicationContextRunner()
                .withUserConfiguration(ProviderGraph.class)
                .withPropertyValues("cloudinary.cloud-name=local-cloud", "cloudinary.api-key=123456789012",
                        "cloudinary.api-secret=nonfunctional-test-secret")
                .run(context -> {
                    assertThat(context).hasNotFailed();
                    assertThat(context.getBean(GlbAssetProvider.class)).isInstanceOf(CloudinaryGlbAssetProvider.class);
                    assertThat(context).hasSingleBean(Cloudinary.class);
                });
    }

    @Test
    void approvedQaLiveModeKeepsRealCloudinaryProviderRegistration() {
        new ApplicationContextRunner()
                .withUserConfiguration(ProviderGraph.class)
                .withInitializer(context -> context.getEnvironment().setActiveProfiles("qa"))
                .withPropertyValues("app.qa-media.live-enabled=true", "app.qa-media.live-approved=true",
                        "app.qa-media.cloud-name=isolated-qa-cloud", "app.qa-media.api-key=123456789012",
                        "app.qa-media.api-secret=nonfunctional-test-secret", "cloudinary.cloud-name=isolated-qa-cloud")
                .run(context -> {
                    assertThat(context).hasNotFailed();
                    assertThat(context.getBean(GlbAssetProvider.class)).isInstanceOf(CloudinaryGlbAssetProvider.class);
                    assertThat(context).hasSingleBean(Cloudinary.class);
                });
    }

    private void assertUnavailable(GlbAssetProvider provider) {
        assertThatThrownBy(() -> provider.open(null, "GET", null))
                .isInstanceOf(ResponseStatusException.class)
                .extracting(error -> ((ResponseStatusException) error).getStatusCode().value())
                .isEqualTo(503);
    }

    @Configuration(proxyBeanMethods = false)
    @EnableConfigurationProperties({CloudinaryIdentityProperties.class, MediaStorageProperties.class,
            MediaUploadProperties.class, MediaLifecycleProperties.class})
    @Import({QaMediaModeConfiguration.class, CloudinaryConfig.class, MediaStorageConfiguration.class,
            GlbAssetProviderConfiguration.class})
    static class ProviderGraph {
    }
}
