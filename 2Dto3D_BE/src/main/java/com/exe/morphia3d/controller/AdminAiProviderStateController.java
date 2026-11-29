package com.exe.morphia3d.controller;

import com.exe.morphia3d.design.AiProviderKey;
import com.exe.morphia3d.design.AiProviderOperationalState;
import com.exe.morphia3d.design.AiProviderOperationalStateService;
import com.exe.morphia3d.design.ProviderStateVersionConflictException;
import com.exe.morphia3d.security.UserPrincipal;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.PositiveOrZero;
import org.springframework.http.HttpStatus;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.server.ResponseStatusException;

import java.time.Instant;
import java.util.List;

@RestController
@RequestMapping("/api/admin/ai-studio/providers")
public class AdminAiProviderStateController {
    private final AiProviderOperationalStateService states;

    public AdminAiProviderStateController(AiProviderOperationalStateService states) {
        this.states = states;
    }

    @GetMapping
    public List<StateResponse> list(@AuthenticationPrincipal UserPrincipal principal) {
        requireAdmin(principal);
        try {
            return states.list().stream().map(StateResponse::from).toList();
        } catch (org.springframework.dao.DataAccessException unavailable) {
            throw unavailableState();
        }
    }

    @PutMapping("/{provider}")
    public StateResponse update(@PathVariable AiProviderKey provider, @Valid @RequestBody UpdateRequest request,
                                @AuthenticationPrincipal UserPrincipal principal) {
        requireAdmin(principal);
        try {
            return StateResponse.from(states.update(provider, request.dispatchEnabled(), request.emergencyStopped(),
                    principal.getId(), request.expectedVersion()));
        } catch (ProviderStateVersionConflictException conflict) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, conflict.getMessage());
        } catch (org.springframework.dao.DataAccessException unavailable) {
            throw unavailableState();
        }
    }

    private static ResponseStatusException unavailableState() {
        return new ResponseStatusException(HttpStatus.SERVICE_UNAVAILABLE, "AI_PROVIDER_STATE_UNAVAILABLE");
    }

    private static void requireAdmin(UserPrincipal principal) {
        if (principal == null || principal.getUser() == null
                || principal.getUser().getStatus() != com.exe.morphia3d.enums.UserStatus.ACTIVE
                || principal.getUser().getRole() != com.exe.morphia3d.enums.Role.ADMIN) {
            throw new AccessDeniedException("Administrator account required");
        }
    }

    public record UpdateRequest(@NotNull Boolean dispatchEnabled, @NotNull Boolean emergencyStopped,
                                @NotNull @PositiveOrZero Long expectedVersion) { }
    public record StateResponse(String providerKey, boolean dispatchEnabled, boolean emergencyStopped,
                                Integer updatedByUserId, Instant updatedAt, long version) {
        static StateResponse from(AiProviderOperationalState value) {
            return new StateResponse(value.providerKey().name(), value.dispatchEnabled(), value.emergencyStopped(),
                    value.updatedByUserId(), value.updatedAt(), value.version());
        }
    }
}
