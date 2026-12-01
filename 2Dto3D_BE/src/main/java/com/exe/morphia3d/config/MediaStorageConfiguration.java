package com.exe.morphia3d.config;

import com.cloudinary.Cloudinary;
import com.exe.morphia3d.service.MediaStorageService;
import com.exe.morphia3d.service.MediaStorageProperties;
import com.exe.morphia3d.service.MediaUploadProperties;
import com.exe.morphia3d.service.impl.CloudinaryMediaStorageService;
import com.exe.morphia3d.service.impl.LocalDevMediaStorageService;
import com.exe.morphia3d.service.impl.MixedMediaStorageService;
import com.exe.morphia3d.service.impl.QaDisabledMediaStorageService;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.beans.factory.SmartInitializingSingleton;
import org.springframework.context.ApplicationContext;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Conditional;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Profile;
import org.springframework.context.annotation.Primary;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.core.env.Environment;

import java.nio.file.Path;

@Configuration(proxyBeanMethods = false)
public class MediaStorageConfiguration {
    @Bean
    @Profile("!test")
    public SmartInitializingSingleton mediaStorageBeanInvariant(ApplicationContext context,
                                                                 QaMediaActivation activation,
                                                                 Environment environment) {
        return () -> {
            MediaStorageService[] storage = context.getBeansOfType(MediaStorageService.class)
                    .values().toArray(MediaStorageService[]::new);
            Cloudinary[] clients = context.getBeansOfType(Cloudinary.class).values().toArray(Cloudinary[]::new);
            boolean localOnly = LocalDevMediaCondition.isLocalOnly(environment);
            boolean mixed = Admin3dMixedMediaCondition.isEnabled(environment);
            boolean cloudinaryExpected = !localOnly && (activation.mode() == QaMediaActivation.Mode.NON_QA
                    || activation.mode() == QaMediaActivation.Mode.QA_LIVE);
            boolean storageTypeValid = mixed
                    ? storage.length == 3 && context.getBeansOfType(LocalDevMediaStorageService.class).size() == 1
                        && context.getBeansOfType(CloudinaryMediaStorageService.class).size() == 1
                        && context.getBeansOfType(MixedMediaStorageService.class).size() == 1
                        && context.getBean(MediaStorageService.class) instanceof MixedMediaStorageService
                    : storage.length == 1 && (localOnly
                    ? storage[0] instanceof LocalDevMediaStorageService : switch (activation.mode()) {
                case NON_QA, QA_LIVE -> storage[0] instanceof CloudinaryMediaStorageService;
                case QA_DISABLED, PERSISTENT_TEST_DISABLED -> storage[0] instanceof QaDisabledMediaStorageService;
            });
            if (!storageTypeValid || clients.length != (cloudinaryExpected ? 1 : 0)) {
                throw new IllegalStateException("Media provider bean selection is inconsistent with the active mode: "
                        + "provider=" + environment.getProperty("media.storage.provider", "cloudinary")
                        + ", localOnly=" + localOnly + ", mixed=" + mixed + ", storageBeans=" + storage.length
                        + ", storageNames=" + context.getBeansOfType(MediaStorageService.class).keySet()
                        + ", cloudinaryClients=" + clients.length + ", activeProfiles="
                        + String.join(",", environment.getActiveProfiles()));
            }
        };
    }

    @Bean
    @Conditional(QaMediaModeCondition.LocalDev.class)
    public LocalDevMediaStorageService localDevMediaStorageService(MediaStorageProperties properties,
                                                                  MediaUploadProperties uploadProperties) {
        properties.validate();
        return new LocalDevMediaStorageService(Path.of(properties.getLocalRoot()), properties.getLocalNamespace(),
                Math.max(uploadProperties.getModelMaxBytes(), uploadProperties.getPrint3mfMaxBytes()));
    }

    @Bean
    @Primary
    @Conditional(Admin3dMixedMediaCondition.class)
    public MediaStorageService admin3dMixedMediaStorageService(
            @Qualifier("nonQaCloudinaryMediaStorageService") MediaStorageService cloudinary,
            LocalDevMediaStorageService localDev,
            com.exe.morphia3d.config.CloudinaryIdentityProperties cloudIdentity,
            MediaStorageProperties storage) {
        return new MixedMediaStorageService(cloudinary, localDev,
                cloudIdentity.getCloudName(), storage.getLocalNamespace());
    }

    @Bean
    @Conditional(QaMediaModeCondition.NonQa.class)
    public CloudinaryMediaStorageService nonQaCloudinaryMediaStorageService(Cloudinary cloudinary,
                                                                  MediaStorageProperties properties,
                                                                  @Value("${media.storage.cloudinary-folder-policy:default}") String folderPolicy) {
        CloudinaryMediaStorageService.FolderPolicy policy = switch (folderPolicy) {
            case "default" -> CloudinaryMediaStorageService.FolderPolicy.DEFAULT;
            case "local-product-media" -> CloudinaryMediaStorageService.FolderPolicy.LOCAL_PRODUCT_MEDIA;
            case "admin3d-dev-product-media" -> CloudinaryMediaStorageService.FolderPolicy.ADMIN3D_DEV_PRODUCT_MEDIA;
            default -> throw new IllegalStateException("Unsupported Cloudinary folder policy");
        };
        return new CloudinaryMediaStorageService(cloudinary, properties, policy);
    }

    @Bean
    @Conditional(QaMediaModeCondition.QaLive.class)
    public CloudinaryMediaStorageService qaCloudinaryMediaStorageService(Cloudinary cloudinary,
                                                               MediaStorageProperties properties,
                                                               QaMediaActivation activation) {
        if (activation.mode() != QaMediaActivation.Mode.QA_LIVE) {
            throw new IllegalStateException("QA dynamic media folders require validated QA media-live mode");
        }
        return new CloudinaryMediaStorageService(cloudinary, properties,
                CloudinaryMediaStorageService.FolderPolicy.QA_DYNAMIC_PRODUCT_MEDIA);
    }

    @Bean
    @Conditional(QaMediaModeCondition.QaDisabled.class)
    public QaDisabledMediaStorageService qaDisabledMediaStorageService() {
        return new QaDisabledMediaStorageService();
    }

    @Bean
    @Conditional(QaMediaModeCondition.PersistentTestDisabled.class)
    public QaDisabledMediaStorageService persistentTestDisabledMediaStorageService() {
        return new QaDisabledMediaStorageService();
    }
}
