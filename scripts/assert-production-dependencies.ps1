# Packaging must reject headless test code even if a jar has been renamed.
function Assert-NoHeadlessTestArtifacts {
    param([Parameter(Mandatory)][string] $Directory)
    if (-not (Test-Path -LiteralPath $Directory -PathType Container)) {
        throw "Packaging input directory is missing: $Directory"
    }
    Add-Type -AssemblyName System.IO.Compression.FileSystem
    foreach ($jar in Get-ChildItem -LiteralPath $Directory -Filter '*.jar' -File -Recurse) {
        $archive = [IO.Compression.ZipFile]::OpenRead($jar.FullName)
        try {
            foreach ($entry in $archive.Entries) {
                if ($entry.FullName -match '(^|/)(com/sun/glass/ui/monocle/|org/testfx/|META-INF/issue-399/)') {
                    throw "Headless test artifact is forbidden in production packaging: $($jar.FullName) [$($entry.FullName)]"
                }
            }
        } finally { $archive.Dispose() }
    }
}
