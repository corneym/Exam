#requires -Version 7.2
<#
.SYNOPSIS
Runs the existing headless Maven profile and rejects logged renderer failures.
.EXAMPLE
.\scripts\test-headless-ui.ps1 -Suite FastUITests.java
.EXAMPLE
.\scripts\test-headless-ui.ps1 -Test DescriptorComboBoxSupportTest
#>
[CmdletBinding(DefaultParameterSetName = 'Suite')]
param (
    [Parameter(ParameterSetName = 'Suite')][string] $Suite,
    [Parameter(Mandatory, ParameterSetName = 'Test')][string] $Test,
    [switch] $StopAfterFirstFailure,
    [string] $LogPath = 'target/ui-verification/maven.log'
)

$ErrorActionPreference = 'Stop'
$PSNativeCommandUseErrorActionPreference = $false
. (Join-Path $PSScriptRoot 'javafx-output-verification.ps1')
$repoRoot = [IO.Path]::GetFullPath((Join-Path $PSScriptRoot '..'))
Push-Location $repoRoot
try {
    $monocleJar = & (Join-Path $PSScriptRoot 'build-headless-monocle.ps1')
    $log = [IO.Path]::GetFullPath($LogPath)
    New-Item -ItemType Directory -Force ([IO.Path]::GetDirectoryName($log)) | Out-Null
    $mavenArgs = @('-B', '-Pheadless-ui-tests')
    $mavenArgs += '-Dmaven.test.dependency.excludes=org.testfx:openjfx-monocle'
    $mavenArgs += "-Dmaven.test.additionalClasspath=$monocleJar"
    if ($StopAfterFirstFailure) { $mavenArgs += '-Dsurefire.skipAfterFailureCount=1' }
    if ($Suite) { $mavenArgs += "-Dtest.suite=**/$Suite" }
    if ($Test) { $mavenArgs += "-Dtest=$Test" }
    $mavenArgs += 'test'

    # Consume both streams until Maven and its forks have exited. Keep the
    # original output visible and retain it even when verification fails.
    & .\mvnw.cmd @mavenArgs 2>&1 | Tee-Object -FilePath $log
    $mavenExitCode = $LASTEXITCODE
    Assert-JavaFxProcessOutput -LogPath $log -ExitCode $mavenExitCode -RequireMavenSuccess
}
finally {
    Pop-Location
}
