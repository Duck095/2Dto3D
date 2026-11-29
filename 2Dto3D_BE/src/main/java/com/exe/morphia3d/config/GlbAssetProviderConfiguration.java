package com.exe.morphia3d.config;

import com.cloudinary.Cloudinary;
import com.exe.morphia3d.service.GlbAssetProvider;
import com.exe.morphia3d.service.MediaStorageProperties;
import com.exe.morphia3d.service.MediaUploadProperties;
import com.exe.morphia3d.service.impl.CloudinaryGlbAssetProvider;
import com.exe.morphia3d.service.impl.UnavailableGlbAssetProvider;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Conditional;
import org.springframework.context.annotation.Configuration;

@Configuration(proxyBeanMethods = false)
public class GlbAssetProviderConfiguration {
    @Bean
    @Conditional(QaMediaModeCondition.CloudinaryEnabled.class)
    GlbAssetProvider cloudinaryGlbAssetProvider(Cloudinary cloudinary, CloudinaryIdentityProperties identity,
                                                MediaStorageProperties storage, MediaUploadProperties uploadLimits) {
        return new CloudinaryGlbAssetProvider(cloudinary, identity, storage, uploadLimits);
    }

    @Bean
    @Conditional(QaMediaModeCondition.QaDisabled.class)
    GlbAssetProvider qaDisabledGlbAssetProvider() {
        return new UnavailableGlbAssetProvider();
    }

    @Bean
    @Conditional(QaMediaModeCondition.PersistentTestDisabled.class)
    GlbAssetProvider persistentTestDisabledGlbAssetProvider() {
        return new UnavailableGlbAssetProvider();
    }
}
