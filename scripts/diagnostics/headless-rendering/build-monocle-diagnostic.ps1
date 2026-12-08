#requires -Version 7.2
<#
.SYNOPSIS
Builds pinned Monocle instrumentation, or invokes the approved correction builder.
.DESCRIPTION
Trace mode records buffer identity/position/limit without installing a dependency.
Candidate mode uses the single approved correction implementation and its checks.
All generated files remain under target/issue-399. No Maven cache writes.
#>
param (
    [ValidateSet('Trace', 'Candidate')][string] $Mode = 'Candidate',
    [string] $JavaHome = $env:JAVA_HOME,
    [string] $MavenRepository = (Join-Path $HOME '.m2/repository')
)
$ErrorActionPreference = 'Stop'
$scripts = [IO.Path]::GetFullPath((Join-Path $PSScriptRoot '../..'))
$repoRoot = [IO.Path]::GetFullPath((Join-Path $scripts '..'))
$output = Join-Path $repoRoot "target/issue-399/monocle-$($Mode.ToLowerInvariant())"
if ($Mode -eq 'Candidate') {
    & (Join-Path $scripts 'build-headless-monocle.ps1') -JavaHome $JavaHome -MavenRepository $MavenRepository -OutputDirectory $output
    return
}
. (Join-Path $scripts 'headless-monocle/monocle-support.ps1')
$pin = Get-Content (Join-Path $scripts 'headless-monocle/upstream.json') -Raw | ConvertFrom-Json
Assert-MonocleTestDependency (Join-Path $repoRoot 'pom.xml') $pin.version
New-Item -ItemType Directory -Force $output | Out-Null
$binary = Get-MonocleInput "openjfx-monocle-$($pin.version).jar" $pin.binarySha256 $pin.version $output $MavenRepository
$sources = Get-MonocleInput "openjfx-monocle-$($pin.version)-sources.jar" $pin.sourcesSha256 $pin.version $output $MavenRepository
Add-Type -AssemblyName System.IO.Compression.FileSystem
$archive = [IO.Compression.ZipFile]::OpenRead($sources)
try { $source = [Text.Encoding]::UTF8.GetString((Read-MonocleEntry $archive 'com/sun/glass/ui/monocle/Framebuffer.java')) }
finally { $archive.Dispose() }
$source = $source.Replace('int stride = pW * 4;', @'
// Diagnostic instrumentation, Exam issue #399, 2026-12-08.
        System.err.printf("BUFFER before id=%x x=%d y=%d w=%d h=%d pos=%d limit=%d cap=%d%n",
                System.identityHashCode(src), pX, pY, pW, pH, src.position(), src.limit(), src.capacity());
        int stride = pW * 4;
'@).Replace('receivedData = true;', @'
System.err.printf("BUFFER after id=%x pos=%d limit=%d cap=%d%n",
                System.identityHashCode(src), src.position(), src.limit(), src.capacity());
        receivedData = true;
'@)
$sourcePath = Join-Path $output 'Framebuffer.java'
[IO.File]::WriteAllText($sourcePath, $source)
$classes = Join-Path $output 'classes'
& (Join-Path $JavaHome 'bin/javac.exe') --release 21 -d $classes $sourcePath
if ($LASTEXITCODE -ne 0) { throw 'Trace compositor compilation failed' }
Write-Output "Trace override: -MonoclePatchDirectory $classes -Experiment trace"
