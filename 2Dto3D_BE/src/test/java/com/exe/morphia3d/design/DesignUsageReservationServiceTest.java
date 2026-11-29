package com.exe.morphia3d.design;

import com.exe.morphia3d.repository.DesignUsageBudgetWindowRepository;
import com.exe.morphia3d.repository.DesignUsageReservationRepository;
import com.exe.morphia3d.entity.DesignUsageBudgetWindow;
import com.exe.morphia3d.entity.DesignUsageReservation;
import org.junit.jupiter.api.Test;
import java.time.LocalDate;
import java.util.UUID;
import java.util.Optional;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.*;

class DesignUsageReservationServiceTest {
    @Test
    void zeroDefaultLimitsRejectJobsInsteadOfTreatingThemAsUnlimited() {
        var windows = mock(DesignUsageBudgetWindowRepository.class);
        var reservations = mock(DesignUsageReservationRepository.class);
        var service = new DesignUsageReservationService(new DesignUsageLimits(), windows, reservations);

        assertThatThrownBy(() -> service.reserve(UUID.randomUUID(), 23, 1))
                .isInstanceOf(DesignQuotaException.class).hasMessage("DESIGN_USAGE_DISABLED");
        verifyNoInteractions(windows, reservations);
    }

    @Test
    void releaseUnsubmittedReleasesReservedUnitsExactlyOnce() {
        var windows = mock(DesignUsageBudgetWindowRepository.class);
        var reservations = mock(DesignUsageReservationRepository.class);
        var service = new DesignUsageReservationService(new DesignUsageLimits(), windows, reservations);
        UUID jobId = UUID.randomUUID();
        UUID globalId = UUID.randomUUID();
        UUID ownerId = UUID.randomUUID();
        LocalDate day = LocalDate.of(2026, 11, 27);
        var global = budget(globalId, "GLOBAL", day, 5);
        var owner = budget(ownerId, "USER:23", day, 5);
        var reservation = new DesignUsageReservation();
        reservation.setJobId(jobId); reservation.setReservedUnits(1L);
        reservation.setGlobalBudgetWindowId(globalId); reservation.setOwnerBudgetWindowId(ownerId);
        reservation.setStatus(DesignUsageReservationStatus.RESERVED);
        when(reservations.findLockedByJobId(jobId)).thenReturn(Optional.of(reservation));
        when(windows.findById(globalId)).thenReturn(Optional.of(global));
        when(windows.findById(ownerId)).thenReturn(Optional.of(owner));
        when(windows.findByScopeKeyAndWindowDate("GLOBAL", day)).thenReturn(Optional.of(global));
        when(windows.findByScopeKeyAndWindowDate("USER:23", day)).thenReturn(Optional.of(owner));

        service.releaseUnsubmitted(jobId);
        service.releaseUnsubmitted(jobId);

        assertThat(reservation.getStatus()).isEqualTo(DesignUsageReservationStatus.RELEASED);
        assertThat(global.getReservedUnits()).isEqualTo(4L);
        assertThat(owner.getReservedUnits()).isEqualTo(4L);
        verify(windows, times(2)).save(any(DesignUsageBudgetWindow.class));
        verify(reservations, times(1)).save(reservation);
    }

    @Test
    void releaseUnsubmittedRejectsReservationsWithUsageEvidence() {
        var windows = mock(DesignUsageBudgetWindowRepository.class);
        var reservations = mock(DesignUsageReservationRepository.class);
        var service = new DesignUsageReservationService(new DesignUsageLimits(), windows, reservations);
        UUID jobId = UUID.randomUUID();
        var reservation = new DesignUsageReservation();
        reservation.setJobId(jobId); reservation.setStatus(DesignUsageReservationStatus.SETTLED);
        when(reservations.findLockedByJobId(jobId)).thenReturn(Optional.of(reservation));

        assertThatThrownBy(() -> service.releaseUnsubmitted(jobId))
                .isInstanceOf(DesignQuotaException.class).hasMessage("DESIGN_RESERVATION_NOT_RELEASABLE");
        verifyNoInteractions(windows);
    }

    private static DesignUsageBudgetWindow budget(UUID id, String scope, LocalDate day, long reserved) {
        var window = new DesignUsageBudgetWindow();
        window.setId(id); window.setScopeKey(scope); window.setWindowDate(day);
        window.setReservedUnits(reserved); window.setSettledUnits(0L);
        return window;
    }
}
