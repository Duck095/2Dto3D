function Get-TestDockerContainerInspection {
    [CmdletBinding()]
    param([Parameter(Mandatory)][string]$Name)

    $Json = (& docker inspect $Name 2>$null | Out-String).Trim()
    $DockerExitCode = $LASTEXITCODE
    if ($DockerExitCode -ne 0 -or [string]::IsNullOrWhiteSpace($Json)) {
        throw "Docker could not inspect the expected TEST container '$Name'."
    }
    try { $Result = @($Json | ConvertFrom-Json -ErrorAction Stop) }
    catch { throw "Docker returned invalid JSON while inspecting TEST container '$Name'." }
    if ($Result.Count -ne 1) { throw "Docker returned an unexpected inspection count for TEST container '$Name'." }
    return $Result[0]
}

function Get-TestDockerVolumeInspection {
    [CmdletBinding()]
    param([Parameter(Mandatory)][string]$Name)

    $Json = (& docker volume inspect $Name 2>$null | Out-String).Trim()
    $DockerExitCode = $LASTEXITCODE
    if ($DockerExitCode -ne 0 -or [string]::IsNullOrWhiteSpace($Json)) {
        throw "Docker could not inspect the expected TEST volume '$Name'."
    }
    try { $Result = @($Json | ConvertFrom-Json -ErrorAction Stop) }
    catch { throw "Docker returned invalid JSON while inspecting TEST volume '$Name'." }
    if ($Result.Count -ne 1) { throw "Docker returned an unexpected inspection count for TEST volume '$Name'." }
    return $Result[0]
}

Export-ModuleMember -Function Get-TestDockerContainerInspection, Get-TestDockerVolumeInspection
