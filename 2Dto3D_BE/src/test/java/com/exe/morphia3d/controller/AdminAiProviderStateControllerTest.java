package com.exe.morphia3d.controller;

import com.exe.morphia3d.design.AiProviderKey;
import com.exe.morphia3d.design.AiProviderOperationalState;
import com.exe.morphia3d.design.AiProviderOperationalStateService;
import com.exe.morphia3d.security.UserPrincipal;
import org.junit.jupiter.api.Test;

import java.time.Instant;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import static org.assertj.core.api.Assertions.catchThrowableOfType;

class AdminAiProviderStateControllerTest {
    @Test
    void activeAdminActorIsPassedToVersionedMutationAndReturned() {
        AiProviderOperationalStateService states = mock(AiProviderOperationalStateService.class);
        AdminAiProviderStateController controller = new AdminAiProviderStateController(states);
        UserPrincipal admin = principal(com.exe.morphia3d.enums.Role.ADMIN,
                com.exe.morphia3d.enums.UserStatus.ACTIVE, 77);
        var expected = new AiProviderOperationalState(AiProviderKey.GPT_IMAGE, true, false, 77,
                Instant.parse("2026-01-01T00:00:00Z"), 5);
        when(states.update(AiProviderKey.GPT_IMAGE, true, false, 77, 4)).thenReturn(expected);

        var response = controller.update(AiProviderKey.GPT_IMAGE,
                new AdminAiProviderStateController.UpdateRequest(true, false, 4L), admin);

        assertThat(response.providerKey()).isEqualTo("GPT_IMAGE");
        assertThat(response.updatedByUserId()).isEqualTo(77);
        assertThat(response.version()).isEqualTo(5);
        verify(states).update(AiProviderKey.GPT_IMAGE, true, false, 77, 4);
    }

    @Test
    void nonAdminOrInactivePrincipalCannotReadOrMutateProviderState() {
        AiProviderOperationalStateService states = mock(AiProviderOperationalStateService.class);
        AdminAiProviderStateController controller = new AdminAiProviderStateController(states);

        assertThatThrownBy(() -> controller.list(principal(com.exe.morphia3d.enums.Role.USER,
                com.exe.morphia3d.enums.UserStatus.ACTIVE, 81)))
                .isInstanceOf(org.springframework.security.access.AccessDeniedException.class);
        assertThatThrownBy(() -> controller.update(AiProviderKey.MESHY,
                new AdminAiProviderStateController.UpdateRequest(true, false, 0L), null))
                .isInstanceOf(org.springframework.security.access.AccessDeniedException.class);
        assertThatThrownBy(() -> controller.update(AiProviderKey.MESHY,
                new AdminAiProviderStateController.UpdateRequest(true, false, 0L), principal(
                        com.exe.morphia3d.enums.Role.ADMIN, com.exe.morphia3d.enums.UserStatus.UNACTIVE, 82)))
                .isInstanceOf(org.springframework.security.access.AccessDeniedException.class);
    }

    @Test
    void missingPrivilegedDatasourceReturnsSanitizedUnavailableResponse() {
        AiProviderOperationalStateService states = mock(AiProviderOperationalStateService.class);
        AdminAiProviderStateController controller = new AdminAiProviderStateController(states);
        UserPrincipal admin = principal(com.exe.morphia3d.enums.Role.ADMIN,
                com.exe.morphia3d.enums.UserStatus.ACTIVE, 77);
        when(states.update(AiProviderKey.GPT_IMAGE, true, false, 77, 0))
                .thenThrow(new com.exe.morphia3d.design.ProviderAdminDatasourceUnavailableException());

        var unavailable = catchThrowableOfType(() -> controller.update(AiProviderKey.GPT_IMAGE,
                        new AdminAiProviderStateController.UpdateRequest(true, false, 0L), admin),
                org.springframework.web.server.ResponseStatusException.class);
        assertThat(unavailable.getStatusCode().value()).isEqualTo(503);
        assertThat(unavailable.getReason()).isEqualTo("AI_PROVIDER_STATE_UNAVAILABLE");
    }

    @Test
    void staleVersionConflictsAndDatabaseErrorsAreSanitized() {
        AiProviderOperationalStateService states = mock(AiProviderOperationalStateService.class);
        AdminAiProviderStateController controller = new AdminAiProviderStateController(states);
        UserPrincipal admin = principal(com.exe.morphia3d.enums.Role.ADMIN,
                com.exe.morphia3d.enums.UserStatus.ACTIVE, 77);
        when(states.update(AiProviderKey.GPT_IMAGE, true, false, 77, 4))
                .thenThrow(new com.exe.morphia3d.design.ProviderStateVersionConflictException());

        var conflict = catchThrowableOfType(() -> controller.update(AiProviderKey.GPT_IMAGE,
                        new AdminAiProviderStateController.UpdateRequest(true, false, 4L), admin),
                org.springframework.web.server.ResponseStatusException.class);
        assertThat(conflict.getStatusCode().value()).isEqualTo(409);

        when(states.list()).thenThrow(new org.springframework.dao.DataAccessResourceFailureException("private database detail"));
        var unavailable = catchThrowableOfType(() -> controller.list(admin),
                org.springframework.web.server.ResponseStatusException.class);
        assertThat(unavailable.getStatusCode().value()).isEqualTo(503);
        assertThat(unavailable.getReason()).isEqualTo("AI_PROVIDER_STATE_UNAVAILABLE");
        assertThat(unavailable.getReason()).doesNotContain("private database detail");
    }

    private static UserPrincipal principal(com.exe.morphia3d.enums.Role role,
            com.exe.morphia3d.enums.UserStatus status, int userId) {
        UserPrincipal principal = mock(UserPrincipal.class);
        com.exe.morphia3d.entity.User user = mock(com.exe.morphia3d.entity.User.class);
        when(principal.getUser()).thenReturn(user);
        when(principal.getId()).thenReturn(userId);
        when(user.getRole()).thenReturn(role);
        when(user.getStatus()).thenReturn(status);
        return principal;
    }
}
