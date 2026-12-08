#requires -Version 7.2
<#
.SYNOPSIS
Builds the pinned issue #399 Monocle correction for Windows headless tests only.
.DESCRIPTION
Reads (never changes) cached upstream jars, or downloads their pinned Maven Central
bytes into target. Validates the POM, both jars and Framebuffer source before use.
Returns the generated jar's absolute path. Requires the project's Java 27 toolchain.
No Maven install, production classpath, POM dependency or global environment changes.
#>
param (
    [string] $JavaHome = $env:JAVA_HOME,
    [string] $MavenRepository = (Join-Path $HOME '.m2/repository'),
    [string] $OutputDirectory = (Join-Path $PSScriptRoot '../target/headless-monocle')
)
$ErrorActionPreference = 'Stop'
$PSNativeCommandUseErrorActionPreference = $false
Add-Type -AssemblyName System.IO.Compression.FileSystem
. (Join-Path $PSScriptRoot 'headless-monocle/monocle-support.ps1')
$repoRoot = [IO.Path]::GetFullPath((Join-Path $PSScriptRoot '..'))
$output = [IO.Path]::GetFullPath($OutputDirectory)
$targetPrefix = [IO.Path]::GetFullPath((Join-Path $repoRoot 'target')) + [IO.Path]::DirectorySeparatorChar
if (-not $output.StartsWith($targetPrefix, [StringComparison]::OrdinalIgnoreCase)) {
    throw 'Monocle build output must be inside this repository target directory'
}
$noticeDirectory = Join-Path $PSScriptRoot 'headless-monocle'
$pin = Get-Content (Join-Path $noticeDirectory 'upstream.json') -Raw | ConvertFrom-Json
Assert-MonocleTestDependency (Join-Path $repoRoot 'pom.xml') $pin.version
$javac = Join-Path $JavaHome 'bin/javac.exe'
$compiler = (& $javac -version 2>&1 | Out-String).Trim()
if ($LASTEXITCODE -ne 0 -or $compiler -notmatch '^javac 27(?:\.|$)') { throw "Java 27 javac required: $compiler" }
New-Item -ItemType Directory -Force $output | Out-Null
$binaryPath = Get-MonocleInput "openjfx-monocle-$($pin.version).jar" $pin.binarySha256 $pin.version $output $MavenRepository
$sourcesPath = Get-MonocleInput "openjfx-monocle-$($pin.version)-sources.jar" $pin.sourcesSha256 $pin.version $output $MavenRepository
# Each compilation starts in an empty directory; stale classes cannot enter the jar.
$build = Join-Path $output ('build-' + [guid]::NewGuid())
New-Item -ItemType Directory $build | Out-Null
$binary = $null
$sources = $null
try {
    $binary = [IO.Compression.ZipFile]::OpenRead($binaryPath)
    $sources = [IO.Compression.ZipFile]::OpenRead($sourcesPath)
    $source = Get-CorrectedMonocleSource (Read-MonocleEntry $sources 'com/sun/glass/ui/monocle/Framebuffer.java') $pin.framebufferSha256
    $sourcePath = Join-Path $build 'Framebuffer.java'
    [IO.File]::WriteAllText($sourcePath, $source)
    & $javac --release 21 -g:none -encoding UTF-8 -d $build $sourcePath
    if ($LASTEXITCODE -ne 0) { throw 'Corrected Monocle compilation failed' }
    $classBytes = [IO.File]::ReadAllBytes((Join-Path $build 'com/sun/glass/ui/monocle/Framebuffer.class'))
    $pendingJar = Join-Path $build 'openjfx-monocle-21.0.2-issue-399.jar'
    Write-ReproducibleMonocleJar $pendingJar $binary $sources $classBytes $source $noticeDirectory

    $probe = Join-Path $PSScriptRoot 'diagnostics/headless-rendering/FramebufferProbe.java'
    & $javac --release 21 -encoding UTF-8 -cp $binaryPath -d $build $probe
    if ($LASTEXITCODE -ne 0) { throw 'Compositor regression compilation failed' }
    # Use the generated jar first so the probe tests exactly the dependency to publish.
    & (Join-Path $JavaHome 'bin/java.exe') -cp ($pendingJar + [IO.Path]::PathSeparator + $build) com.sun.glass.ui.monocle.FramebufferProbe | Out-Host
    if ($LASTEXITCODE -ne 0) { throw 'Corrected Monocle compositor regression failed' }
    $jar = Join-Path $output 'openjfx-monocle-21.0.2-issue-399.jar'
    Move-Item -LiteralPath $pendingJar -Destination $jar -Force
    [ordered]@{ upstream = $pin; compiler = $compiler; compilerOptions = '--release 21 -g:none -encoding UTF-8';
        correctedJarSha256 = (Get-FileHash -LiteralPath $jar -Algorithm SHA256).Hash } |
        ConvertTo-Json -Depth 4 | Set-Content (Join-Path $output 'provenance.json')
    Write-Output $jar
} finally {
    if ($null -ne $binary) { $binary.Dispose() }
    if ($null -ne $sources) { $sources.Dispose() }
}
