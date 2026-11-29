$modulePath = Join-Path $PSScriptRoot '..\Test-SeedEnvironmentIdentity.psm1'
if (Test-Path -LiteralPath $modulePath) {
    Import-Module $modulePath -Force
}

function Test-AssertionThrows([scriptblock] $Action) {
    try {
        & $Action
        return $false
    } catch {
        return $true
    }
}

Describe 'Persistent TEST seed target guard' {
    BeforeEach {
        $script:validTarget = @{
            DatabaseName = 'morphia3d_test'
            DatabaseMarker = '2Dto3D persistent TEST database; task SYS-DB-TEST-FOUNDATION-01'
            ContainerRunning = $true
            ContainerTaskLabel = 'SYS-DB-TEST-FOUNDATION-01'
            ContainerEnvironmentLabel = 'test'
            ContainerVolumeNames = @('2dto3d-test-pg16-data')
            PublishedDatabasePort = '127.0.0.1:55433'
            LauncherPid = 100
            LauncherCommandLine = 'java -jar morphia-3d-0.0.1-SNAPSHOT.jar --spring.profiles.active=persistent-test --spring.config.additional-location=file:D:/2Dto3D/.test-environment/config/ --server.port=8081 --server.address=127.0.0.1'
            ListenerPid = 101
            ListenerParentPid = 100
            ListenerCommandLine = 'java -jar morphia-3d-0.0.1-SNAPSHOT.jar --spring.profiles.active=persistent-test --spring.config.additional-location=file:D:/2Dto3D/.test-environment/config/ --server.port=8081 --server.address=127.0.0.1'
            ListenerAddress = '127.0.0.1'
            ListenerPort = 8081
            RuntimeDatabaseUrl = 'jdbc:postgresql://127.0.0.1:55433/morphia3d_test'
            RuntimeUsername = 'app_runtime'
            EffectiveDatasourceUrl = 'jdbc:postgresql://127.0.0.1:55433/morphia3d_test'
            EffectiveDatasourceUsername = 'app_runtime'
            ExpectedConfigDirectory = 'D:\2Dto3D\.test-environment\config'
            ArtifactRoot = 'D:\2Dto3D\.test-environment\design-artifacts'
            ExpectedArtifactRoot = 'D:\2Dto3D\.test-environment\design-artifacts'
            EffectiveArtifactRoot = 'D:\2Dto3D\.test-environment\design-artifacts'
            ProcessOverridesValid = $true
            RuntimeEnvironmentAllowlisted = $true
            DatabaseConnectionEvidenceValid = $true
            ProviderFlags = @{
                AiFeature = $true
                GptImage = $false
                Meshy = $false
                LegacyWorker = $false
                DesignWorker = $false
                MediaReconciliation = $false
                Commerce = $false
                CloudinaryConfigured = $false
                CloudinaryUpload = $false
                FilesystemArtifacts = $true
            }
        }
    }

    It 'accepts only the expected single persistent-test process arguments' {
        (Test-ExactPersistentTestBackendCommandLine -CommandLine $script:validTarget.LauncherCommandLine `
            -ConfigDirectory $script:validTarget.ExpectedConfigDirectory) | Should Be $true
    }

    It 'rejects a second process datasource or profile override' {
        $CommandLine = $script:validTarget.LauncherCommandLine + ' --spring.datasource.url=jdbc:postgresql://127.0.0.1:55432/morphia3d_test'
        (Test-ExactPersistentTestBackendCommandLine -CommandLine $CommandLine `
            -ConfigDirectory $script:validTarget.ExpectedConfigDirectory) | Should Be $false
        $CommandLine = $script:validTarget.LauncherCommandLine + ' --spring.profiles.active=qa'
        (Test-ExactPersistentTestBackendCommandLine -CommandLine $CommandLine `
            -ConfigDirectory $script:validTarget.ExpectedConfigDirectory) | Should Be $false
    }

    It 'resolves runtime placeholders and rejects unresolved effective config values' {
        (Resolve-TestProperty -Properties @{ 'spring.datasource.url' = '${QA_DB_URL}' } `
            -Key 'spring.datasource.url' -RuntimeValues @{ QA_DB_URL = 'jdbc:postgresql://127.0.0.1:55433/morphia3d_test' }) |
            Should Be 'jdbc:postgresql://127.0.0.1:55433/morphia3d_test'
        (Resolve-TestProperty -Properties @{ 'ai-studio.artifacts.root' = 'D:\outside-test' } `
            -Key 'ai-studio.artifacts.root' -RuntimeValues @{}) | Should Be 'D:\outside-test'
    }

    It 'serializes one image slot as a JSON array rather than a scalar' {
        $Data = New-TestDesignProjectRequestData -Mode 'image'
        $Json = ConvertTo-Json -InputObject $Data -Depth 6 -Compress
        $Decoded = ConvertFrom-Json -InputObject $Json
        ($Decoded.clientSlots -is [array]) | Should Be $true
        ($Decoded.viewHints -is [array]) | Should Be $true
        @($Decoded.clientSlots).Count | Should Be 1
        @($Decoded.viewHints).Count | Should Be 1
    }

    It 'serializes MULTI slots in order and leaves TEXT metadata null' {
        $Multi = New-TestDesignProjectRequestData -Mode 'multi' | ConvertTo-Json -Depth 6 -Compress | ConvertFrom-Json
        @($Multi.clientSlots).Count | Should Be 2
        $Multi.clientSlots[0] | Should Be 'front'
        $Multi.clientSlots[1] | Should Be 'back'
        $Text = New-TestDesignProjectRequestData -Mode 'text'
        $null -eq $Text.clientSlots | Should Be $true
        $null -eq $Text.viewHints | Should Be $true
    }

    It 'checks stored input metadata against expected synthetic fixture metadata' {
        (Test-TestProjectInputMetadata -ActualInputs @() -ExpectedInputs @()) | Should Be $true
        $expected = @([pscustomobject]@{ order = 0; mimeType = 'image/png'; byteSize = 110; sha256 = ('a' * 64); clientSlot = 'front'; viewHint = 'front' })
        $actual = @([pscustomobject]@{ order = 0; mimeType = 'image/png'; byteSize = 110; sha256 = ('a' * 64); clientSlot = 'front'; viewHint = 'front' })
        (Test-TestProjectInputMetadata -ActualInputs $actual -ExpectedInputs $expected) | Should Be $true
        $actual[0].sha256 = ('b' * 64)
        (Test-TestProjectInputMetadata -ActualInputs $actual -ExpectedInputs $expected) | Should Be $false
    }

    It 'accepts the verified persistent TEST backend and database identity' {
        (Test-AssertionThrows { Assert-PersistentTestSeedTarget @script:validTarget }) | Should Be $false
    }

    It 'rejects a backend running the obsolete qa profile' {
        $script:validTarget.LauncherCommandLine = $script:validTarget.LauncherCommandLine.Replace('persistent-test', 'qa')
        $script:validTarget.ListenerCommandLine = $script:validTarget.ListenerCommandLine.Replace('persistent-test', 'qa')
        (Test-AssertionThrows { Assert-PersistentTestSeedTarget @script:validTarget }) | Should Be $true
    }

    It 'rejects a database identity other than morphia3d_test' {
        $script:validTarget.DatabaseName = 'morphia3d'
        (Test-AssertionThrows { Assert-PersistentTestSeedTarget @script:validTarget }) | Should Be $true
    }

    It 'rejects a non-loopback backend listener' {
        $script:validTarget.ListenerAddress = '0.0.0.0'
        (Test-AssertionThrows { Assert-PersistentTestSeedTarget @script:validTarget }) | Should Be $true
    }

    It 'rejects a runtime datasource aimed at another database' {
        $script:validTarget.RuntimeDatabaseUrl = 'jdbc:postgresql://127.0.0.1:55432/morphia3d_test'
        (Test-AssertionThrows { Assert-PersistentTestSeedTarget @script:validTarget }) | Should Be $true
    }

    It 'rejects an effective profile datasource override' {
        $script:validTarget.EffectiveDatasourceUrl = 'jdbc:postgresql://127.0.0.1:55432/morphia3d_test'
        (Test-AssertionThrows { Assert-PersistentTestSeedTarget @script:validTarget }) | Should Be $true
    }

    It 'rejects a process with additional Spring datasource overrides' {
        $script:validTarget.ProcessOverridesValid = $false
        (Test-AssertionThrows { Assert-PersistentTestSeedTarget @script:validTarget }) | Should Be $true
    }

    It 'rejects an effective artifact root outside the TEST environment' {
        $script:validTarget.EffectiveArtifactRoot = 'D:\outside-test'
        (Test-AssertionThrows { Assert-PersistentTestSeedTarget @script:validTarget }) | Should Be $true
    }

    It 'rejects unapproved runtime environment keys' {
        $script:validTarget.RuntimeEnvironmentAllowlisted = $false
        (Test-AssertionThrows { Assert-PersistentTestSeedTarget @script:validTarget }) | Should Be $true
    }

    It 'requires live app_runtime connections in the TEST database' {
        $script:validTarget.DatabaseConnectionEvidenceValid = $false
        (Test-AssertionThrows { Assert-PersistentTestSeedTarget @script:validTarget }) | Should Be $true
    }

    It 'rejects a changed TEST volume' {
        $script:validTarget.ContainerVolumeNames = @('other-volume')
        (Test-AssertionThrows { Assert-PersistentTestSeedTarget @script:validTarget }) | Should Be $true
    }

    It 'rejects an enabled external provider or worker' {
        $script:validTarget.ProviderFlags.GptImage = $true
        (Test-AssertionThrows { Assert-PersistentTestSeedTarget @script:validTarget }) | Should Be $true
    }

    It 'rejects Cloudinary uploads or a non-filesystem artifact store' {
        $script:validTarget.ProviderFlags.CloudinaryUpload = $true
        (Test-AssertionThrows { Assert-PersistentTestSeedTarget @script:validTarget }) | Should Be $true
    }

    It 'requires the actual listener to be a child of the verified launcher' {
        $script:validTarget.ListenerParentPid = 999
        (Test-AssertionThrows { Assert-PersistentTestSeedTarget @script:validTarget }) | Should Be $true
    }
}
