package com.exe.morphia3d.controller;

import com.exe.morphia3d.design.DesignPipelineCommandService;
import com.exe.morphia3d.security.UserPrincipal;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.beans.factory.annotation.Autowired;

import java.util.UUID;

@RestController
@RequestMapping("/api/admin/ai-studio/jobs")
public class AdminAiStudioJobController {
    private final DesignPipelineCommandService commands;
    private final com.exe.morphia3d.design.AdminAiStudioJobService jobService;

    @Autowired
    public AdminAiStudioJobController(DesignPipelineCommandService commands,
            com.exe.morphia3d.design.AdminAiStudioJobService jobService) {
        this.commands = commands; this.jobService = jobService;
    }

    public AdminAiStudioJobController(DesignPipelineCommandService commands) {
        this(commands, null);
    }

    @GetMapping
    public com.exe.morphia3d.design.AdminAiStudioJobService.JobPage list(
            @RequestParam(required = false) String operationType, @RequestParam(required = false) String status,
            @RequestParam(defaultValue = "0") int page, @RequestParam(defaultValue = "20") int size,
            @AuthenticationPrincipal UserPrincipal principal) {
        requireAdmin(principal);
        return jobService.list(operationType, status, page, size);
    }

    @PostMapping("/{jobId}/cancel")
    public DesignPipelineCommandService.CancellationResult cancel(@PathVariable UUID jobId,
            @AuthenticationPrincipal UserPrincipal principal) {
        requireAdmin(principal);
        return commands.cancelPendingJob(jobId, principal.getId());
    }

    private static void requireAdmin(UserPrincipal principal) {
        if (principal == null || principal.getUser() == null
                || principal.getUser().getStatus() != com.exe.morphia3d.enums.UserStatus.ACTIVE
                || principal.getUser().getRole() != com.exe.morphia3d.enums.Role.ADMIN) {
            throw new AccessDeniedException("Administrator account required");
        }
    }
}
