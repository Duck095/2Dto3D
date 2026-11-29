package com.exe.morphia3d.controller;

import com.exe.morphia3d.design.DesignPipelineCommandService;
import com.exe.morphia3d.enums.Role;
import com.exe.morphia3d.enums.UserStatus;
import com.exe.morphia3d.security.UserPrincipal;
import org.junit.jupiter.api.Test;

import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.*;

class AdminAiStudioJobControllerTest {
    @Test
    void activeAdminCanCancelByJobIdWithoutOwnerImpersonation() {
        var commands = mock(DesignPipelineCommandService.class);
        var controller = new AdminAiStudioJobController(commands);
        var jobId = UUID.randomUUID();
        var result = new DesignPipelineCommandService.CancellationResult(jobId, UUID.randomUUID(),
                "CANCELLED", "FAILED", "FAILED");
        var admin = principal(Role.ADMIN, UserStatus.ACTIVE, 901);
        when(commands.cancelPendingJob(jobId, 901)).thenReturn(result);

        assertThat(controller.cancel(jobId, admin)).isEqualTo(result);
        verify(commands).cancelPendingJob(jobId, 901);
    }

    @Test
    void nonAdminCannotInvokeCancellationCommand() {
        var commands = mock(DesignPipelineCommandService.class);
        var controller = new AdminAiStudioJobController(commands);

        assertThatThrownBy(() -> controller.cancel(UUID.randomUUID(), principal(Role.USER, UserStatus.ACTIVE, 1)))
                .isInstanceOf(org.springframework.security.access.AccessDeniedException.class);
        verifyNoInteractions(commands);
    }

    private static UserPrincipal principal(Role role, UserStatus status, int userId) {
        UserPrincipal principal = mock(UserPrincipal.class);
        com.exe.morphia3d.entity.User user = mock(com.exe.morphia3d.entity.User.class);
        when(principal.getUser()).thenReturn(user);
        when(principal.getId()).thenReturn(userId);
        when(user.getRole()).thenReturn(role);
        when(user.getStatus()).thenReturn(status);
        return principal;
    }
}
