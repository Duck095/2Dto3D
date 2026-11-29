package com.exe.morphia3d.design;

import org.springframework.dao.EmptyResultDataAccessException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.RowMapper;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.stereotype.Service;

import java.util.List;
import java.util.Optional;

@Service
public class AiProviderOperationalStateService implements ProviderDispatchGate {
    private static final RowMapper<AiProviderOperationalState> STATE = (rs, row) -> new AiProviderOperationalState(
            AiProviderKey.valueOf(rs.getString("provider_key")), rs.getBoolean("dispatch_enabled"),
            rs.getBoolean("emergency_stopped"), (Integer) rs.getObject("updated_by_user_id"),
            rs.getTimestamp("updated_at").toInstant(), rs.getLong("version"));

    private final JdbcTemplate jdbc;
    private final ObjectProvider<JdbcTemplate> adminJdbc;

    public AiProviderOperationalStateService(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
        this.adminJdbc = null;
    }

    @Autowired
    public AiProviderOperationalStateService(JdbcTemplate jdbc,
            @Qualifier("aiProviderAdminJdbcTemplate") ObjectProvider<JdbcTemplate> adminJdbc) {
        this.jdbc = jdbc;
        this.adminJdbc = adminJdbc;
    }

    public List<AiProviderOperationalState> list() {
        return jdbc.query("SELECT provider_key,dispatch_enabled,emergency_stopped,updated_by_user_id,updated_at,version "
                + "FROM public.ai_provider_operational_state ORDER BY provider_key", STATE);
    }

    public Optional<AiProviderOperationalState> get(AiProviderKey key) {
        try {
            return Optional.ofNullable(jdbc.queryForObject("SELECT provider_key,dispatch_enabled,emergency_stopped,"
                    + "updated_by_user_id,updated_at,version FROM public.ai_provider_operational_state WHERE provider_key=?",
                    STATE, key.name()));
        } catch (EmptyResultDataAccessException absent) {
            return Optional.empty();
        }
    }

    public AiProviderOperationalState update(AiProviderKey key, boolean enabled, boolean stopped,
                                               int actorUserId, long expectedVersion) {
        JdbcTemplate privileged = adminJdbc == null ? null : adminJdbc.getIfAvailable();
        if (privileged == null) throw new ProviderAdminDatasourceUnavailableException();
        List<AiProviderOperationalState> rows = privileged.query("SELECT * FROM public.admin_set_ai_provider_operational_state("
                + "?::text,?::boolean,?::boolean,?::integer,?::bigint)", STATE,
                key.name(), enabled, stopped, actorUserId, expectedVersion);
        if (rows.isEmpty()) throw new ProviderStateVersionConflictException();
        return rows.get(0);
    }

    @Override
    public boolean isEnabled(AiProviderKey provider, boolean deploymentCapabilityEnabled) {
        if (!deploymentCapabilityEnabled) return false;
        try {
            Boolean active = jdbc.queryForObject("SELECT dispatch_enabled AND NOT emergency_stopped "
                    + "FROM public.ai_provider_operational_state WHERE provider_key=?", Boolean.class, provider.name());
            return Boolean.TRUE.equals(active);
        } catch (RuntimeException unavailableOrMissing) {
            return false;
        }
    }

    public boolean isOperational(AiProviderKey provider) {
        try {
            return Boolean.TRUE.equals(jdbc.queryForObject("SELECT EXISTS(SELECT 1 FROM public.ai_provider_operational_state "
                    + "WHERE provider_key=?)", Boolean.class, provider.name()));
        } catch (RuntimeException unavailable) {
            return false;
        }
    }
}
