#requires -Version 7.2
<#
.SYNOPSIS
Focused correction, reproducibility, upgrade and packaging regression checks.
.DESCRIPTION
Writes isolated fixtures under target. Does not run the application test suites.
The builder itself runs the 16-case pixel/source-state regression on every build.
#>
param([string] $JavaHome = $env:JAVA_HOME)
$ErrorActionPreference = 'Stop'
$PSNativeCommandUseErrorActionPreference = $false
. (Join-Path $PSScriptRoot 'headless-monocle/monocle-support.ps1')
. (Join-Path $PSScriptRoot 'assert-production-dependencies.ps1')
Add-Type -AssemblyName System.IO.Compression.FileSystem
$repoRoot = [IO.Path]::GetFullPath((Join-Path $PSScriptRoot '..'))
$fixtures = Join-Path $repoRoot ('target/headless-monocle-tests/' + [guid]::NewGuid())
New-Item -ItemType Directory -Force $fixtures | Out-Null
$builder = Join-Path $PSScriptRoot 'build-headless-monocle.ps1'
$pin = Get-Content (Join-Path $PSScriptRoot 'headless-monocle/upstream.json') -Raw | ConvertFrom-Json

function Assert-RejectedMonocleInput {
    param([scriptblock] $Action, [string] $Reason)
    $message = $null
    try { & $Action | Out-Null } catch { $message = $_.Exception.Message }
    if (-not $message -or $message -notmatch $Reason) { throw "Expected rejection '$Reason'; got '$message'" }
}

$first = & $builder -JavaHome $JavaHome -OutputDirectory (Join-Path $fixtures 'first')
$second = & $builder -JavaHome $JavaHome -OutputDirectory (Join-Path $fixtures 'second')
if ((Get-FileHash $first).Hash -ne (Get-FileHash $second).Hash) { throw 'Build is not byte-reproducible with the same toolchain' }

$pomText = Get-Content (Join-Path $repoRoot 'pom.xml') -Raw
$fixturePom = Join-Path $fixtures 'pom.xml'
foreach ($alteration in @(
    $pomText.Replace('<version>21.0.2</version>', '<version>99.0.0</version>'),
    $pomText.Replace('<scope>test</scope>', '<scope>runtime</scope>'),
    $pomText.Replace('<id>headless-ui-tests</id>', '<id>production</id>')
)) {
    Set-Content -LiteralPath $fixturePom -Value $alteration
    Assert-RejectedMonocleInput { Assert-MonocleTestDependency $fixturePom $pin.version } 'pinned version'
}
Assert-RejectedMonocleInput { & $builder -OutputDirectory $repoRoot } 'inside this repository target'

$originalJar = Join-Path (Split-Path $first) 'openjfx-monocle-21.0.2.jar'
$sourcesJar = Join-Path (Split-Path $first) 'openjfx-monocle-21.0.2-sources.jar'
foreach ($inputJar in @($originalJar, $sourcesJar)) {
    $altered = Join-Path $fixtures 'altered.jar'
    $bytes = [IO.File]::ReadAllBytes($inputJar)
    $bytes[20] = $bytes[20] -bxor 1
    [IO.File]::WriteAllBytes($altered, $bytes)
    Assert-RejectedMonocleInput { Assert-MonocleHash $altered (Get-FileHash $inputJar).Hash } 'SHA256 mismatch'
}
$sources = [IO.Compression.ZipFile]::OpenRead($sourcesJar)
try {
    $sourceBytes = Read-MonocleEntry $sources 'com/sun/glass/ui/monocle/Framebuffer.java'
    $sourceBytes[100] = $sourceBytes[100] -bxor 1
    Assert-RejectedMonocleInput { Get-CorrectedMonocleSource $sourceBytes $pin.framebufferSha256 } 'source SHA256 mismatch'
} finally { $sources.Dispose() }

# All original class/resource bytes except the intended compositor must survive.
$original = [IO.Compression.ZipFile]::OpenRead($originalJar)
$corrected = [IO.Compression.ZipFile]::OpenRead($first)
try {
    foreach ($entry in $original.Entries) {
        if ($entry.FullName.EndsWith('/') -or $entry.FullName -eq 'com/sun/glass/ui/monocle/Framebuffer.class') { continue }
        $before = [Convert]::ToHexString([Security.Cryptography.SHA256]::HashData((Read-MonocleEntry $original $entry.FullName)))
        $after = [Convert]::ToHexString([Security.Cryptography.SHA256]::HashData((Read-MonocleEntry $corrected $entry.FullName)))
        if ($before -ne $after) { throw "Unrelated upstream entry changed: $($entry.FullName)" }
    }
    foreach ($entry in @('META-INF/issue-399/LICENSE', 'META-INF/issue-399/NOTICE.txt',
        'META-INF/monocle-source/com/sun/glass/ui/monocle/Framebuffer.java')) {
        if (-not $corrected.GetEntry($entry)) { throw "Missing retained licence/source: $entry" }
    }
} finally { $original.Dispose(); $corrected.Dispose() }

# Negative control: the regression must fail against the unmodified upstream class.
$probeClasses = Join-Path $fixtures 'probe'
& (Join-Path $JavaHome 'bin/javac.exe') --release 21 -cp $originalJar -d $probeClasses (Join-Path $PSScriptRoot 'diagnostics/headless-rendering/FramebufferProbe.java')
if ($LASTEXITCODE -ne 0) { throw 'Original compositor probe compilation failed' }
$baselineLog = Join-Path $fixtures 'original-compositor.log'
& (Join-Path $JavaHome 'bin/java.exe') -cp ($originalJar + [IO.Path]::PathSeparator + $probeClasses) com.sun.glass.ui.monocle.FramebufferProbe *> $baselineLog
if ($LASTEXITCODE -eq 0 -or (Get-Content $baselineLog -Raw) -notmatch 'Source state changed') {
    throw 'Regression did not reject the original compositor for the expected defect'
}
& (Join-Path $JavaHome 'bin/java.exe') -cp ($first + [IO.Path]::PathSeparator + $probeClasses) com.sun.glass.ui.monocle.FramebufferProbe
if ($LASTEXITCODE -ne 0) { throw 'Corrected compositor failed the same regression' }

$package = Join-Path $fixtures 'package'
New-Item -ItemType Directory $package | Out-Null
$ordinaryJar = Join-Path $package 'ordinary.jar'
$zip = [IO.Compression.ZipFile]::Open($ordinaryJar, [IO.Compression.ZipArchiveMode]::Create)
try { $zip.CreateEntry('au/edu/eq/questionbank/Launcher.class') | Out-Null } finally { $zip.Dispose() }
Assert-NoHeadlessTestArtifacts $package
foreach ($forbidden in @($originalJar, $first)) {
    Copy-Item -LiteralPath $forbidden -Destination (Join-Path $package 'renamed.jar') -Force
    Assert-RejectedMonocleInput { Assert-NoHeadlessTestArtifacts $package } 'forbidden in production packaging'
}
Write-Output 'Monocle correction, original negative control, reproducibility, pinning, source retention and packaging checks passed.'
