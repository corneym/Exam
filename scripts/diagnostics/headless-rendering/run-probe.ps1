<#
.SYNOPSIS
Runs independent plain JavaFX diagnostic processes, without Exam or TestFX.
.DESCRIPTION
R01 fixed size; R02 narrow then restore; R03 repeated resizing; R04 ordinary
popup; R05 popup plus resizing; R06 partial screen overflow; R07 wrapping cells.
Input checks Glass keyboard/pointer delivery, screen pixels and native drag/drop.
Uses the cached Windows JavaFX base/graphics/controls jars and, for Monocle,
openjfx-monocle 21.0.2. Rendering uses twenty observed-layout/pulse steps;
input uses fifteen timed steps. CSVs distinguish
normal process completion from logged exceptions; a zero script exit is not
a rendering pass. Optional patches are experiments, never installed dependencies.
.EXAMPLE
.\scripts\diagnostics\headless-rendering\run-probe.ps1 -Scenario R03
.EXAMPLE
.\scripts\diagnostics\headless-rendering\run-probe.ps1 -Backend Headless -Scenario R06
#>
param (
    [ValidateSet('Monocle', 'Headless')][string] $Backend = 'Monocle',
    [ValidatePattern('^(R0[1-7]|Input)$')][string] $Scenario = 'R02',
    [string] $JavaHome = $env:JAVA_HOME,
    [string] $JavaFxVersion = '27.0.1.1',
    [string] $MavenRepository = (Join-Path $HOME '.m2/repository'),
    [string] $MonoclePatchDirectory,
    [string] $MonocleJar,
    [string] $GraphicsPatchDirectory,
    [ValidatePattern('^[a-zA-Z0-9-]+$')][string] $Experiment = 'baseline',
    [ValidateRange(1, 100)][int] $Repetitions = 5
)

$ErrorActionPreference = 'Stop'
$repoRoot = [IO.Path]::GetFullPath((Join-Path $PSScriptRoot '../../..'))
$output = Join-Path $repoRoot "target/issue-399/probe/$Backend-$JavaFxVersion-$([IO.Path]::GetFileName($JavaHome))"
if ($Experiment -ne 'baseline') { $output = Join-Path $output $Experiment }
New-Item -ItemType Directory -Force $output | Out-Null
$modules = @('base', 'graphics', 'controls') | ForEach-Object {
    $jar = Join-Path $MavenRepository "org/openjfx/javafx-$_/$JavaFxVersion/javafx-$_-$JavaFxVersion-win.jar"
    if (-not (Test-Path -LiteralPath $jar)) { throw "Missing dependency: $jar" }
    $jar
}
$modulePath = $modules -join [IO.Path]::PathSeparator
$monocle = Join-Path $MavenRepository 'org/testfx/openjfx-monocle/21.0.2/openjfx-monocle-21.0.2.jar'
if ($MonocleJar) {
    if ($Backend -ne 'Monocle') { throw 'A Monocle jar requires the Monocle backend' }
    $monocle = [IO.Path]::GetFullPath($MonocleJar)
}
$probeClass = if ($Scenario -eq 'Input') { 'HeadlessInputProbe' } else { 'HeadlessRenderingProbe' }
& (Join-Path $JavaHome 'bin/javac.exe') --module-path $modulePath --add-modules javafx.controls -d $output (Join-Path $PSScriptRoot "$probeClass.java")
if ($LASTEXITCODE -ne 0) { throw 'Probe compilation failed' }
$vmArgs = @('--module-path', $modulePath, '--add-modules', 'javafx.controls',
    '--enable-native-access=javafx.graphics,ALL-UNNAMED', '-Dprism.order=sw')
if ($GraphicsPatchDirectory) {
    $vmArgs += @('--patch-module', "javafx.graphics=$GraphicsPatchDirectory")
}
if ($Backend -eq 'Monocle') {
    if (-not (Test-Path -LiteralPath $monocle)) { throw "Missing dependency: $monocle" }
    $vmArgs += @('-Dglass.platform=Monocle', '-Dmonocle.platform=Headless', '-Dheadless.geometry=1920x1080-32',
        '--add-exports=javafx.graphics/com.sun.glass.ui=ALL-UNNAMED',
        '--add-exports=javafx.graphics/com.sun.glass.ui.delegate=ALL-UNNAMED',
        '--add-exports=javafx.graphics/com.sun.javafx.util=ALL-UNNAMED',
        '--add-exports=javafx.base/com.sun.javafx.logging=ALL-UNNAMED')
} else {
    $vmArgs += '-Dglass.platform=Headless'
}
$classpath = if ($Backend -eq 'Monocle') { $output + [IO.Path]::PathSeparator + $monocle } else { $output }
if ($MonoclePatchDirectory) {
    if ($Backend -ne 'Monocle') { throw 'A Monocle patch requires the Monocle backend' }
    $classpath = $MonoclePatchDirectory + [IO.Path]::PathSeparator + $classpath
}
$results = foreach ($run in 1..$Repetitions) {
    $log = Join-Path $output "$Scenario-$run.log"
    & (Join-Path $JavaHome 'bin/java.exe') @vmArgs -cp $classpath $probeClass $Scenario *> $log
    $code = $LASTEXITCODE
    [pscustomobject]@{
        Scenario = $Scenario; Run = $run; ExitCode = $code
        Complete = [bool](Select-String -LiteralPath $log -Pattern '^PROBE_COMPLETE')
        ExceptionLines = @(Select-String -LiteralPath $log -Pattern 'Exception|Error:').Count
        Log = $log
    }
}
$results | Export-Csv -NoTypeInformation (Join-Path $output "$Scenario-results.csv")
$results | Format-Table -AutoSize
# Diagnostic runs intentionally retain failing cases for comparison. The CSV
# records process completion separately from rendering exceptions.
