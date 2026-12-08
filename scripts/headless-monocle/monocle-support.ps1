# Shared only by the Windows headless builder and its focused regression checks.
function Assert-MonocleTestDependency {
    param([string] $PomPath, [string] $ExpectedVersion)
    [xml] $pom = Get-Content -LiteralPath $PomPath -Raw
    $dependencies = @($pom.SelectNodes("//*[local-name()='dependency'][*[local-name()='artifactId']='openjfx-monocle']"))
    if ($dependencies.Count -ne 1) { throw 'Expected exactly one Monocle test dependency' }
    $dependency = $dependencies[0]
    if ($dependency.groupId -ne 'org.testfx' -or $dependency.version -ne $ExpectedVersion -or
        $dependency.scope -ne 'test' -or $dependency.ParentNode.ParentNode.id -ne 'headless-ui-tests') {
        throw "Monocle must remain test-scoped in headless-ui-tests at pinned version $ExpectedVersion; review/remove issue #399 correction before upgrading"
    }
}

function Assert-MonocleHash {
    param([string] $Path, [string] $ExpectedHash)
    if ((Get-FileHash -LiteralPath $Path -Algorithm SHA256).Hash -ne $ExpectedHash) {
        throw "Pinned Monocle SHA256 mismatch: $Path. Refusing to apply issue #399 correction."
    }
}

function Get-MonocleInput {
    param([string] $Name, [string] $ExpectedHash, [string] $Version, [string] $Directory, [string] $MavenRepository)
    $destination = Join-Path $Directory $Name
    if (-not (Test-Path -LiteralPath $destination)) {
        # The Maven cache is an optional read-only source, never an output directory.
        $cached = Join-Path $MavenRepository "org/testfx/openjfx-monocle/$Version/$Name"
        if (Test-Path -LiteralPath $cached) {
            Assert-MonocleHash $cached $ExpectedHash
            Copy-Item -LiteralPath $cached -Destination $destination
        } else {
            Invoke-WebRequest -Uri "https://repo.maven.apache.org/maven2/org/testfx/openjfx-monocle/$Version/$Name" -OutFile $destination
        }
    }
    Assert-MonocleHash $destination $ExpectedHash
    return $destination
}

function Read-MonocleEntry {
    param([IO.Compression.ZipArchive] $Archive, [string] $Name)
    $entry = $Archive.GetEntry($Name)
    if ($null -eq $entry) { throw "Missing upstream entry: $Name" }
    $inputStream = $entry.Open()
    $memory = [IO.MemoryStream]::new()
    try { $inputStream.CopyTo($memory); return ,$memory.ToArray() }
    finally { $inputStream.Dispose(); $memory.Dispose() }
}

function Get-CorrectedMonocleSource {
    param([byte[]] $Bytes, [string] $ExpectedHash)
    $actual = [Convert]::ToHexString([Security.Cryptography.SHA256]::HashData($Bytes))
    if ($actual -ne $ExpectedHash) { throw 'Pinned Framebuffer source SHA256 mismatch' }
    $source = [Text.Encoding]::UTF8.GetString($Bytes)
    $anchor = 'int stride = pW * 4;'
    if ([regex]::Matches($source, [regex]::Escape($anchor)).Count -ne 1) {
        throw 'Unexpected Framebuffer patch location'
    }
    $replacement = @'
// Modified 2026-12-08 for Exam issue #399; GPLv2 + Classpath exception retained.
        // Isolate the consumer's cursor/limit without copying the pixel storage.
        src = src instanceof IntBuffer ? ((IntBuffer) src).duplicate()
                : ((ByteBuffer) src).duplicate().order(((ByteBuffer) src).order());
        int stride = pW * 4;
'@
    return $source.Replace($anchor, $replacement.Replace("`r`n", "`n"))
}

function Write-ReproducibleMonocleJar {
    param([string] $Path, [IO.Compression.ZipArchive] $Binary, [IO.Compression.ZipArchive] $Sources,
        [byte[]] $ClassBytes, [string] $CorrectedSource, [string] $NoticeDirectory)
    $entries = [Collections.Generic.SortedDictionary[string, byte[]]]::new([StringComparer]::Ordinal)
    foreach ($entry in $Binary.Entries) {
        if (-not $entry.FullName.EndsWith('/')) { $entries.Add($entry.FullName, (Read-MonocleEntry $Binary $entry.FullName)) }
    }
    $entries['com/sun/glass/ui/monocle/Framebuffer.class'] = $ClassBytes
    foreach ($entry in $Sources.Entries) {
        if (-not $entry.FullName.EndsWith('/')) {
            $entries.Add('META-INF/monocle-source/' + $entry.FullName, (Read-MonocleEntry $Sources $entry.FullName))
        }
    }
    $entries['META-INF/monocle-source/com/sun/glass/ui/monocle/Framebuffer.java'] = [Text.Encoding]::UTF8.GetBytes($CorrectedSource)
    foreach ($name in @('LICENSE', 'NOTICE.txt', 'upstream.json')) {
        $text = [IO.File]::ReadAllText((Join-Path $NoticeDirectory $name)).Replace("`r`n", "`n")
        $entries.Add("META-INF/issue-399/$name", [Text.Encoding]::UTF8.GetBytes($text))
    }
    $stream = [IO.File]::Open($Path, [IO.FileMode]::Create)
    $zip = [IO.Compression.ZipArchive]::new($stream, [IO.Compression.ZipArchiveMode]::Create)
    try {
        foreach ($item in $entries.GetEnumerator()) {
            # Fixed ordering, timestamps, attributes and storage avoid ZIP clock/codec differences.
            $entry = $zip.CreateEntry($item.Key, [IO.Compression.CompressionLevel]::NoCompression)
            $entry.LastWriteTime = [DateTimeOffset]::new(2000, 1, 1, 0, 0, 0, [TimeSpan]::Zero)
            $entry.ExternalAttributes = 0
            $entryStream = $entry.Open()
            try { $entryStream.Write($item.Value, 0, $item.Value.Length) } finally { $entryStream.Dispose() }
        }
    } finally { $zip.Dispose(); $stream.Dispose() }
}
