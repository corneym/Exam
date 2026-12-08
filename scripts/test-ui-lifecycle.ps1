#requires -Version 7.2
<#
.SYNOPSIS
Runs consecutive complete lifecycle partitions, retaining every execution and stopping on any failure.
#>
[CmdletBinding()]
param (
    [Parameter(Mandatory)]
    [ValidateSet('WorkflowAssignmentTests.java', 'WorkflowStateEditingTests.java')]
    [string] $Suite,
    [ValidateRange(1, 20)][int] $Executions = 20
)

$ErrorActionPreference = 'Stop'
$PSNativeCommandUseErrorActionPreference = $false
$repoRoot = [IO.Path]::GetFullPath((Join-Path $PSScriptRoot '..'))
$targetRoot = [IO.Path]::GetFullPath((Join-Path $repoRoot 'target'))
$reports = Join-Path $targetRoot 'surefire-reports'
$runRoot = Join-Path $targetRoot "lifecycle-verification/$($Suite.Replace('.java', ''))-$([guid]::NewGuid())"
$expectedCount = if ($Suite -eq 'WorkflowAssignmentTests.java') { 26 } else { 32 }
$results = [Collections.Generic.List[object]]::new()
New-Item -ItemType Directory -Force $runRoot | Out-Null

function Save-Reports([string] $Destination) {
    # Both ends of every directory move must remain in this checkout's target.
    foreach ($candidate in @($reports, $Destination)) {
        $resolved = [IO.Path]::GetFullPath($candidate)
        if (-not $resolved.StartsWith($targetRoot + [IO.Path]::DirectorySeparatorChar, [StringComparison]::OrdinalIgnoreCase)) {
            throw "Report path escapes target: $resolved"
        }
    }
    if (Test-Path -LiteralPath $reports) {
        Move-Item -LiteralPath $reports -Destination $Destination
    }
}

Push-Location $repoRoot
try {
    Save-Reports (Join-Path $runRoot 'prior-reports')
    for ($execution = 1; $execution -le $Executions; $execution++) {
        $directory = Join-Path $runRoot ('execution-{0:d2}' -f $execution)
        New-Item -ItemType Directory $directory | Out-Null
        $log = Join-Path $directory 'maven.log'
        $success = $false
        $count = 0
        $started = [DateTime]::UtcNow
        Write-Host "LIFECYCLE EXECUTION $execution/$Executions suite=$Suite"
        try {
            if ($IsWindows) {
                & (Join-Path $PSScriptRoot 'test-headless-ui.ps1') -Suite $Suite -LogPath $log
            } elseif ($IsLinux) {
                & xvfb-run --auto-servernum bash ./mvnw --batch-mode "-Dtest.suite=**/$Suite" test 2>&1 | Tee-Object -FilePath $log
                if ($LASTEXITCODE -ne 0) { throw "Maven failed with exit code $LASTEXITCODE" }
                if ((Get-Content -LiteralPath $log -Raw) -notmatch '\[INFO\]\s+BUILD SUCCESS') {
                    throw 'Maven completion marker is missing'
                }
            } else {
                throw 'This verification supports the Linux Xvfb and Windows corrected-Monocle harnesses only'
            }
            $xmlReports = @(Get-ChildItem -LiteralPath $reports -Filter 'TEST-*.xml')
            if ($xmlReports.Count -eq 0) { throw 'No test reports were produced' }
            foreach ($file in $xmlReports) {
                [xml] $report = Get-Content -LiteralPath $file.FullName -Raw
                $summary = $report.testsuite
                if ([int] $summary.errors -ne 0 -or [int] $summary.failures -ne 0 -or [int] $summary.skipped -ne 0) {
                    throw "Failed or skipped tests in $($file.Name)"
                }
                $count += [int] $summary.tests
            }
            if ($count -ne $expectedCount) { throw "Expected $expectedCount tests, observed $count" }
            $success = $true
        } finally {
            Save-Reports (Join-Path $directory 'surefire-reports')
            $results.Add([ordered]@{
                execution = $execution; suite = $Suite; success = $success; tests = $count
                startedUtc = $started.ToString('o'); finishedUtc = [DateTime]::UtcNow.ToString('o')
            })
            ConvertTo-Json -InputObject @($results.ToArray()) -Depth 4 | Set-Content (Join-Path $runRoot 'results.json')
        }
    }
    Write-Host "LIFECYCLE VERIFIED $($results.Count)/$Executions suite=$Suite reports=$runRoot"
} finally {
    Pop-Location
}
