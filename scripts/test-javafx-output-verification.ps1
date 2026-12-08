$ErrorActionPreference = 'Stop'
. (Join-Path $PSScriptRoot 'javafx-output-verification.ps1')
$testRoot = Join-Path ([IO.Path]::GetTempPath()) ('exam-render-gate-' + [guid]::NewGuid())
New-Item -ItemType Directory $testRoot | Out-Null
$log = Join-Path $testRoot 'output.log'
$success = '[INFO] BUILD SUCCESS'

function Assert-Rejected {
    param([string] $Text, [int] $Code = 0, [string] $Reason)
    Set-Content -LiteralPath $log -Value $Text
    $before = (Get-FileHash -LiteralPath $log).Hash
    $message = $null
    try {
        Assert-JavaFxProcessOutput -LogPath $log -ExitCode $Code -RequireMavenSuccess
    } catch {
        $message = $_.Exception.Message
    }
    if (-not $message -or $message -notmatch $Reason) {
        throw "Expected rejection matching '$Reason', received '$message'"
    }
    if ((Get-FileHash -LiteralPath $log).Hash -ne $before) { throw 'Gate modified original output' }
}

try {
    Set-Content -LiteralPath $log -Value "$success`n[WARNING] Optional JavaFX diagnostic warning`nUploadingPainter is mentioned without a stack trace"
    Assert-JavaFxProcessOutput -LogPath $log -ExitCode 0 -RequireMavenSuccess
    foreach ($frame in @(
        'at javafx.graphics@27.0.1.1/com.sun.javafx.tk.quantum.UploadingPainter.run(UploadingPainter.java:157)',
        'at com.sun.glass.ui.monocle.Framebuffer.composePixels(Framebuffer.java:190)',
        'at javafx.graphics/com.sun.glass.ui.headless.HeadlessWindow.blit(HeadlessWindow.java:333)',
        'at javafx.graphics@27.0.1.1/com.sun.glass.ui.headless.HeadlessWindow.clearRect(HeadlessWindow.java:343)',
        '[ERROR] at com.sun.javafx.tk.quantum.QuantumRenderer$PipelineRunnable.run(QuantumRenderer.java:122)',
        'at javafx.graphics@27.0.1.1/com.sun.javafx.tk.quantum.PresentingPainter.run(PresentingPainter.java:1)'
    )) {
        # Includes exceptions after Maven's success marker: late teardown must fail.
        Assert-Rejected "$success`njava.lang.UnexpectedFutureException: diagnostic`n`t$frame" 0 'renderer stack trace'
    }
    Assert-Rejected '[ERROR] BUILD FAILURE' 1 'process exit code 1'
    Assert-Rejected $success 7 'process exit code 7'
    Assert-Rejected 'Tests run: 1, Failures: 0' 0 'completion marker'
    Assert-Rejected '' 0 'empty'
    $missingRejected = $false
    try { Assert-JavaFxProcessOutput -LogPath (Join-Path $testRoot 'missing.log') -ExitCode 0 }
    catch { $missingRejected = $_.Exception.Message -match 'missing' }
    if (-not $missingRejected) { throw 'Missing output was accepted' }
    Write-Output 'JavaFX output gate regression checks passed.'
}
finally {
    # Only this invocation's generated file and empty directory are removed.
    if (Test-Path -LiteralPath $log) { Remove-Item -LiteralPath $log }
    Remove-Item -LiteralPath $testRoot
}
