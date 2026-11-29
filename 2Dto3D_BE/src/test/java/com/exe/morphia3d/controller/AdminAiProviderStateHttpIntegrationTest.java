package com.exe.morphia3d.controller;

import com.exe.morphia3d.Morphia3dApplication;
import com.exe.morphia3d.design.AiProviderKey;
import com.exe.morphia3d.design.AiProviderOperationalState;
import com.exe.morphia3d.design.AiProviderOperationalStateService;
import com.exe.morphia3d.entity.User;
import com.exe.morphia3d.enums.Role;
import com.exe.morphia3d.enums.UserStatus;
import com.exe.morphia3d.security.UserDetailsServiceImpl;
import com.exe.morphia3d.security.UserPrincipal;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.http.MediaType;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.web.context.WebApplicationContext;

import java.time.Instant;
import java.util.List;

import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import static org.springframework.security.test.web.servlet.setup.SecurityMockMvcConfigurers.springSecurity;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@SpringBootTest(classes = Morphia3dApplication.class, properties = {
        "spring.datasource.url=jdbc:tc:postgresql:16-alpine:///morphia",
        "spring.jpa.hibernate.ddl-auto=none",
        "ai-studio.providers.gpt-image.enabled=false",
        "ai-studio.providers.meshy.enabled=false"
})
@ActiveProfiles("test")
class AdminAiProviderStateHttpIntegrationTest {
    @Autowired private WebApplicationContext context;
    @MockitoBean private AiProviderOperationalStateService states;
    @MockitoBean private UserDetailsServiceImpl accounts;
    private MockMvc mockMvc;

    @BeforeEach
    void setUp() {
        mockMvc = MockMvcBuilders.webAppContextSetup(context).apply(springSecurity()).build();
    }

    @Test
    void anonymousAndUserCannotMutateAndActiveAdminIdentityCannotBeOverriddenByRequest() throws Exception {
        mockMvc.perform(put("/api/admin/ai-studio/providers/GPT_IMAGE")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"dispatchEnabled\":true,\"emergencyStopped\":false,\"expectedVersion\":0}"))
                .andExpect(status().isUnauthorized());

        var userPrincipal = principal(Role.USER, 81);
        mockMvc.perform(put("/api/admin/ai-studio/providers/GPT_IMAGE")
                        .with(org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors
                                .authentication(authentication(userPrincipal, Role.USER)))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"dispatchEnabled\":true,\"emergencyStopped\":false,\"expectedVersion\":0}"))
                .andExpect(status().isForbidden());

        var adminPrincipal = principal(Role.ADMIN, 77);
        when(states.update(AiProviderKey.GPT_IMAGE, true, false, 77, 0)).thenReturn(
                new AiProviderOperationalState(AiProviderKey.GPT_IMAGE, true, false, 77,
                        Instant.parse("2026-01-01T00:00:00Z"), 1));
        mockMvc.perform(put("/api/admin/ai-studio/providers/GPT_IMAGE")
                        .with(org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors
                                .authentication(authentication(adminPrincipal, Role.ADMIN)))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"dispatchEnabled\":true,\"emergencyStopped\":false,\"expectedVersion\":0,\"actorUserId\":999}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.updatedByUserId").value(77));
        verify(states).update(eq(AiProviderKey.GPT_IMAGE), eq(true), eq(false), eq(77), eq(0L));
    }

    private static UserPrincipal principal(Role role, int id) {
        return new UserPrincipal(User.builder().id(id).name("Provider admin test").email("provider-" + id
                + "@example.invalid").password("test-only").role(role).status(UserStatus.ACTIVE).build());
    }

    private static UsernamePasswordAuthenticationToken authentication(UserPrincipal principal, Role role) {
        return new UsernamePasswordAuthenticationToken(principal, "test-only",
                List.of(new SimpleGrantedAuthority("ROLE_" + role.name())));
    }
}
