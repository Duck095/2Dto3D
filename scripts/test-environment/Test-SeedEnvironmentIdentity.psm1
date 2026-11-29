Set-StrictMode -Version Latest

function Resolve-TestProperty {
    [CmdletBinding()]
    param([Parameter(Mandatory)] [hashtable] $Properties,
          [Parameter(Mandatory)] [string] $Key,
          [Parameter(Mandatory)] [hashtable] $RuntimeValues)
    if (-not $Properties.ContainsKey($Key)) { return '' }
    $rawValue = [string]$Properties[$Key]
    if ($rawValue -match '^\$\{([^}:]+)(?::([^}]*))?\}$') {
        $variableName = $Matches[1]
        if ($RuntimeValues.ContainsKey($variableName)) { return [string]$RuntimeValues[$variableName] }
        return [string]$Matches[2]
    }
    if ($rawValue -match '\$\{') { return '' }
    return $rawValue
}

function Test-ExactPersistentTestBackendCommandLine {
    [CmdletBinding()]
    param([Parameter(Mandatory)] [string] $CommandLine,
          [Parameter(Mandatory)] [string] $ConfigDirectory)

    $configPath = [System.IO.Path]::GetFullPath($ConfigDirectory).TrimEnd('\', '/')
    $configUri = "file:$($configPath.Replace('\', '/'))/"
    $expectedArguments = @(
        @{ Pattern = '--spring\.profiles\.active=persistent-test(?:\s|$)'; CountPattern = '--spring\.profiles\.active=' },
        @{ Pattern = "--spring\.config\.additional-location=$([regex]::Escape($configUri))(?:\s|$)"; CountPattern = '--spring\.config\.additional-location=' },
        @{ Pattern = '--server\.port=8081(?:\s|$)'; CountPattern = '--server\.port=' },
        @{ Pattern = '--server\.address=127\.0\.0\.1(?:\s|$)'; CountPattern = '--server\.address=' }
    )
    foreach ($argument in $expectedArguments) {
        if ($CommandLine -notmatch $argument.Pattern -or [regex]::Matches($CommandLine, $argument.CountPattern).Count -ne 1) { return $false }
    }
    if ($CommandLine -match '(?i)(?:--spring\.datasource\.[^\s=]+(?:=[^\s]*)?|--spring\.config\.(?:location|import)(?:=[^\s]*)?|(?:^|\s)-Dspring\.(?:datasource|config)\.[^\s]+)') {
        return $false
    }
    return $true
}

function New-TestDesignProjectRequestData {
    [CmdletBinding()]
    param([Parameter(Mandatory)] [ValidateSet('text', 'image', 'multi')] [string] $Mode)

    $slots = $null
    if ($Mode -eq 'image') { $slots = [string[]]@('front') }
    elseif ($Mode -eq 'multi') { $slots = [string[]]@('front', 'back') }

    return [ordered]@{
        productType = 'keychain'
        keychainVariant = 'ordinary'
        styleId = 'cartoon'
        inputMode = $Mode
        originalIdea = "Synthetic TEST $Mode project; no customer or production data."
        clientSlots = $slots
        viewHints = $slots
    }
}

function Test-TestProjectInputMetadata {
    [CmdletBinding()]
    param([Parameter(Mandatory)] [AllowEmptyCollection()] [object[]] $ActualInputs,
          [Parameter(Mandatory)] [AllowEmptyCollection()] [object[]] $ExpectedInputs)

    if ($ActualInputs.Count -ne $ExpectedInputs.Count) { return $false }
    foreach ($expected in $ExpectedInputs) {
        $matches = @($ActualInputs | Where-Object { [int]$_.order -eq [int]$expected.order })
        if ($matches.Count -ne 1) { return $false }
        $actual = $matches[0]
        if ($actual.mimeType -cne $expected.mimeType -or [long]$actual.byteSize -ne [long]$expected.byteSize `
                -or $actual.sha256 -cne $expected.sha256 -or $actual.clientSlot -cne $expected.clientSlot `
                -or $actual.viewHint -cne $expected.viewHint) { return $false }
    }
    return $true
}

function Assert-PersistentTestSeedTarget {
    [CmdletBinding()]
    param(
        [Parameter(Mandatory)] [string] $DatabaseName,
        [Parameter(Mandatory)] [string] $DatabaseMarker,
        [Parameter(Mandatory)] [bool] $ContainerRunning,
        [Parameter(Mandatory)] [string] $ContainerTaskLabel,
        [Parameter(Mandatory)] [string] $ContainerEnvironmentLabel,
        [Parameter(Mandatory)] [string[]] $ContainerVolumeNames,
        [Parameter(Mandatory)] [string] $PublishedDatabasePort,
        [Parameter(Mandatory)] [int] $LauncherPid,
        [Parameter(Mandatory)] [string] $LauncherCommandLine,
        [Parameter(Mandatory)] [int] $ListenerPid,
        [Parameter(Mandatory)] [int] $ListenerParentPid,
        [Parameter(Mandatory)] [string] $ListenerCommandLine,
        [Parameter(Mandatory)] [string] $ListenerAddress,
        [Parameter(Mandatory)] [int] $ListenerPort,
        [Parameter(Mandatory)] [string] $RuntimeDatabaseUrl,
        [Parameter(Mandatory)] [string] $RuntimeUsername,
        [Parameter(Mandatory)] [string] $EffectiveDatasourceUrl,
        [Parameter(Mandatory)] [string] $EffectiveDatasourceUsername,
        [Parameter(Mandatory)] [string] $ExpectedConfigDirectory,
        [Parameter(Mandatory)] [string] $ArtifactRoot,
        [Parameter(Mandatory)] [string] $ExpectedArtifactRoot,
        [Parameter(Mandatory)] [string] $EffectiveArtifactRoot,
        [Parameter(Mandatory)] [bool] $ProcessOverridesValid,
        [Parameter(Mandatory)] [bool] $RuntimeEnvironmentAllowlisted,
        [Parameter(Mandatory)] [bool] $DatabaseConnectionEvidenceValid,
        [Parameter(Mandatory)] [hashtable] $ProviderFlags
    )

    $expectedMarker = '2Dto3D persistent TEST database; task SYS-DB-TEST-FOUNDATION-01'
    $configPath = [System.IO.Path]::GetFullPath($ExpectedConfigDirectory).TrimEnd('\', '/')
    $configUri = "file:$($configPath.Replace('\', '/'))/"
    $expectedArtifact = [System.IO.Path]::GetFullPath($ExpectedArtifactRoot).TrimEnd('\', '/')
    $actualArtifact = [System.IO.Path]::GetFullPath($ArtifactRoot).TrimEnd('\', '/')

    $targetIsValid = $DatabaseName -ceq 'morphia3d_test' `
        -and $DatabaseMarker -ceq $expectedMarker `
        -and $ContainerRunning `
        -and $ContainerTaskLabel -ceq 'SYS-DB-TEST-FOUNDATION-01' `
        -and $ContainerEnvironmentLabel -ceq 'test' `
        -and $ContainerVolumeNames -contains '2dto3d-test-pg16-data' `
        -and $PublishedDatabasePort -ceq '127.0.0.1:55433' `
        -and $LauncherPid -gt 0 `
        -and $ListenerPid -gt 0 `
        -and ($ListenerPid -eq $LauncherPid -or $ListenerParentPid -eq $LauncherPid) `
        -and $ListenerAddress -ceq '127.0.0.1' `
        -and $ListenerPort -eq 8081 `
        -and $RuntimeDatabaseUrl -ceq 'jdbc:postgresql://127.0.0.1:55433/morphia3d_test' `
        -and $RuntimeUsername -ceq 'app_runtime' `
        -and $EffectiveDatasourceUrl -ceq 'jdbc:postgresql://127.0.0.1:55433/morphia3d_test' `
        -and $EffectiveDatasourceUsername -ceq 'app_runtime' `
        -and [string]::Equals($actualArtifact, $expectedArtifact, [System.StringComparison]::OrdinalIgnoreCase) `
        -and [string]::Equals([System.IO.Path]::GetFullPath($EffectiveArtifactRoot).TrimEnd('\', '/'), $expectedArtifact, [System.StringComparison]::OrdinalIgnoreCase) `
        -and $ProcessOverridesValid `
        -and $RuntimeEnvironmentAllowlisted `
        -and $DatabaseConnectionEvidenceValid `
        -and $LauncherCommandLine -match 'morphia-3d-0\.0\.1-SNAPSHOT\.jar' `
        -and $ListenerCommandLine -match 'morphia-3d-0\.0\.1-SNAPSHOT\.jar' `
        -and $LauncherCommandLine -match 'spring\.profiles\.active=persistent-test' `
        -and $ListenerCommandLine -match 'spring\.profiles\.active=persistent-test' `
        -and $LauncherCommandLine -match [regex]::Escape($configUri) `
        -and $ListenerCommandLine -match [regex]::Escape($configUri) `
        -and $LauncherCommandLine -match '--server\.port=8081' `
        -and $ListenerCommandLine -match '--server\.port=8081' `
        -and $LauncherCommandLine -match '--server\.address=127\.0\.0\.1' `
        -and $ListenerCommandLine -match '--server\.address=127\.0\.0\.1'

    $requiredProviderStates = @{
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
    foreach ($entry in $requiredProviderStates.GetEnumerator()) {
        if (-not $ProviderFlags.ContainsKey($entry.Key) -or $ProviderFlags[$entry.Key] -cne $entry.Value) {
            $targetIsValid = $false
        }
    }

    if (-not $targetIsValid) {
        throw 'Seed refused: Persistent TEST database, backend listener, artifact root, or provider isolation did not verify.'
    }
}

Export-ModuleMember -Function Assert-PersistentTestSeedTarget, Resolve-TestProperty, Test-ExactPersistentTestBackendCommandLine, New-TestDesignProjectRequestData, Test-TestProjectInputMetadata
