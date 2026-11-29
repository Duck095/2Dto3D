package com.exe.morphia3d.config;

import com.exe.morphia3d.design.MeshyModelProvider;
import com.exe.morphia3d.design.ReferenceImageProvider;
import com.exe.morphia3d.design.TEST_ONLY_FakeMeshyModelProvider;
import com.exe.morphia3d.design.TEST_ONLY_FakeReferenceImageProvider;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.boot.ApplicationRunner;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Primary;

/** Explicit test-classpath-only providers for the Task 05 Persistent TEST browser acceptance run. */
@Configuration(proxyBeanMethods = false)
@ConditionalOnProperty(name = "task05.test-stubs.enabled", havingValue = "true")
public class TEST_ONLY_Task05DesignProviderConfiguration {
    @Bean(name = "TEST_ONLY_task05ReferenceImageProvider")
    @Primary
    ReferenceImageProvider referenceImageProvider() {
        return new TEST_ONLY_FakeReferenceImageProvider();
    }

    @Bean(name = "TEST_ONLY_task05MeshyModelProvider")
    @Primary
    MeshyModelProvider meshyModelProvider() {
        return new TEST_ONLY_FakeMeshyModelProvider();
    }

    @Bean
    ApplicationRunner verifyTask05TestProviders(ReferenceImageProvider references, MeshyModelProvider models) {
        return args -> {
            if (!(references instanceof TEST_ONLY_FakeReferenceImageProvider)
                    || !(models instanceof TEST_ONLY_FakeMeshyModelProvider)) {
                throw new IllegalStateException("TASK05_TEST_PROVIDER_IDENTITY_INVALID");
            }
            System.out.println("TASK05_TEST_PROVIDER_IDENTITY=PASS; LIVE_PROVIDER_ADAPTERS=NOT_SELECTED");
        };
    }
}
