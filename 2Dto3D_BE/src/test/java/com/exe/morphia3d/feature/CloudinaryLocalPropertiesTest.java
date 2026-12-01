package com.exe.morphia3d.feature;

import org.junit.jupiter.api.Test;

import java.io.InputStream;
import java.util.Properties;

import static org.assertj.core.api.Assertions.assertThat;

class CloudinaryLocalPropertiesTest {

    @Test
    void localProfileUsesPersistentLocalDevMediaWithItsOwnStorageIdentity() throws Exception {
        Properties properties = new Properties();
        try (InputStream input = getClass().getClassLoader().getResourceAsStream("application-local.properties")) {
            assertThat(input).as("application-local.properties resource").isNotNull();
            properties.load(input);
        }

        assertThat(properties.getProperty("media.storage.provider")).isEqualTo("${MEDIA_STORAGE_PROVIDER:local-dev}");
        assertThat(properties.getProperty("media.storage.mixed-mode-enabled"))
                .isEqualTo("${MEDIA_STORAGE_MIXED_MODE_ENABLED:false}");
        assertThat(properties.getProperty("media.storage.local-namespace")).isEqualTo("admin3d-dev-local");
        assertThat(properties.getProperty("media.storage.local-root"))
                .isEqualTo("${ADMIN3D_DEV_MEDIA_ROOT:${user.home}/.2dto3d/admin3d-dev/media}");
        assertThat(properties.getProperty("cloudinary.cloud-name")).isEqualTo("${CLOUD_NAME:}");
    }
}
