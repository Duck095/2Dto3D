package com.exe.morphia3d.design;

import org.springframework.dao.DataAccessResourceFailureException;

public class ProviderAdminDatasourceUnavailableException extends DataAccessResourceFailureException {
    public ProviderAdminDatasourceUnavailableException() {
        super("Privileged provider-state datasource is not configured");
    }
}
