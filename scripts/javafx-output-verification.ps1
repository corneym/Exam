function Assert-JavaFxProcessOutput {
    param (
        [Parameter(Mandatory)][string] $LogPath,
        [Parameter(Mandatory)][int] $ExitCode,
        [switch] $RequireMavenSuccess
    )

    if (-not (Test-Path -LiteralPath $LogPath -PathType Leaf)) {
        throw "Verification output is missing: $LogPath"
    }
    $output = Get-Content -LiteralPath $LogPath -Raw
    if ([string]::IsNullOrWhiteSpace($output)) {
        throw "Verification output is empty: $LogPath"
    }

    # Match renderer stack frames, not particular exception messages. JavaFX
    # catches Throwable internally, and frames can follow BUILD SUCCESS at teardown.
    $renderFrame = '(?m)^\s*(?:\[[^\]\r\n]+\]\s*)*at\s+(?:[\w.@-]+/)?com\.sun\.(?:javafx\.tk\.quantum\.(?:UploadingPainter|PresentingPainter|QuantumRenderer)(?:\$[\w$]+)?|glass\.ui\.(?:monocle\.(?:Framebuffer|MonocleView|HeadlessScreen)|headless\.(?:HeadlessWindow|HeadlessView)))\.[\w$<>]+\([^\r\n]*\)'
    $renderFailure = [regex]::Match($output, $renderFrame)
    $failures = @()
    if ($ExitCode -ne 0) { $failures += "process exit code $ExitCode" }
    if ($renderFailure.Success) {
        $failures += "JavaFX renderer stack trace: $($renderFailure.Value.Trim())"
    }
    if ($RequireMavenSuccess -and $output -notmatch '\[INFO\]\s+BUILD SUCCESS') {
        $failures += 'Maven completion marker is missing'
    }
    if ($failures.Count -gt 0) {
        throw "Verification failed ($($failures -join '; ')). Full output: $LogPath"
    }
}
