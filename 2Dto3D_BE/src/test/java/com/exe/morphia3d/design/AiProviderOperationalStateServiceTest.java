package com.exe.morphia3d.design;

import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class AiProviderOperationalStateServiceTest {
    @Test
    void requiresDeploymentCapabilityAndReadsDurableStateOnEveryCall() {
        JdbcTemplate jdbc = mock(JdbcTemplate.class);
        AiProviderOperationalStateService service = new AiProviderOperationalStateService(jdbc);
        when(jdbc.queryForObject(anyString(), eq(Boolean.class), eq("GPT_IMAGE"))).thenReturn(true);

        assertThat(service.isEnabled(AiProviderKey.GPT_IMAGE, false)).isFalse();
        assertThat(service.isEnabled(AiProviderKey.GPT_IMAGE, true)).isTrue();
        assertThat(service.isEnabled(AiProviderKey.GPT_IMAGE, true)).isTrue();
        verify(jdbc, times(2)).queryForObject(anyString(), eq(Boolean.class), eq("GPT_IMAGE"));
    }

    @Test
    void missingRowsAndDatabaseFailuresFailClosed() {
        JdbcTemplate missing = mock(JdbcTemplate.class);
        when(missing.queryForObject(anyString(), eq(Boolean.class), eq("MESHY"))).thenReturn(null);
        assertThat(new AiProviderOperationalStateService(missing).isEnabled(AiProviderKey.MESHY, true)).isFalse();

        JdbcTemplate unavailable = mock(JdbcTemplate.class);
        when(unavailable.queryForObject(anyString(), eq(Boolean.class), eq("MESHY")))
                .thenThrow(new org.springframework.jdbc.CannotGetJdbcConnectionException("test only"));
        assertThat(new AiProviderOperationalStateService(unavailable).isEnabled(AiProviderKey.MESHY, true)).isFalse();
    }

    @Test
    void privilegedMutationFailsClosedWhenDedicatedDatasourceIsNotConfigured() {
        JdbcTemplate runtime = mock(JdbcTemplate.class);
        AiProviderOperationalStateService service = new AiProviderOperationalStateService(runtime);

        assertThatThrownBy(() -> service.update(AiProviderKey.GPT_IMAGE, true, false, 17, 0))
                .isInstanceOf(ProviderAdminDatasourceUnavailableException.class);
        org.mockito.Mockito.verifyNoInteractions(runtime);
    }
}
