param(
    [string]$DistPath = "dist",
    [switch]$RequireSignatures
)

$ErrorActionPreference = "Stop"
. (Join-Path $PSScriptRoot "release-editions.ps1")
$RepoRoot = Split-Path -Parent $PSScriptRoot
$DistPath = [System.IO.Path]::GetFullPath((Join-Path $RepoRoot $DistPath))
$ManifestPath = Join-Path $DistPath "release-manifest.json"

if (-not (Test-Path $ManifestPath)) {
    throw "Release manifest not found: $ManifestPath"
}
$Manifest = Get-Content -LiteralPath $ManifestPath -Raw | ConvertFrom-Json

# The manifest must list the two editions, and for each one an SBOM, a .zip and a .tar.gz.
if ($Manifest.schemaVersion -ne 2) {
    throw "Release manifest must have schema version 2"
}
$ExpectedFiles = @()
foreach ($expected in $ReleaseEditions) {
    $name = "code-atlas-$($Manifest.version)$($expected.suffix)"
    $edition = @($Manifest.editions | Where-Object { $_.id -eq $expected.id })
    if ($edition.Count -ne 1 -or $edition[0].name -ne $name -or $edition[0].sbom -ne "$name.cdx.json" -or
            $edition[0].nativeCode -ne $expected.nativeCode -or $edition[0].recommended -ne $expected.recommended -or
            ($edition[0].archives -join " ") -ne "$name.zip $name.tar.gz") {
        throw "Release manifest does not describe the edition $($expected.id) correctly"
    }
    $ExpectedFiles += "$name.cdx.json", "$name.zip", "$name.tar.gz"
}
if (@($Manifest.editions).Count -ne $ReleaseEditions.Count -or
        (Compare-Object ($ExpectedFiles | Sort-Object) @($Manifest.artifacts | ForEach-Object { $_.file } | Sort-Object))) {
    throw "Release manifest must list exactly these files: $($ExpectedFiles -join ', ')"
}

foreach ($artifact in $Manifest.artifacts) {
    $path = Join-Path $DistPath $artifact.file
    if (-not (Test-Path $path)) {
        throw "Manifest artifact is missing: $($artifact.file)"
    }
    $actual = (Get-FileHash -LiteralPath $path -Algorithm SHA256).Hash.ToLowerInvariant()
    if ($actual -ne $artifact.sha256) {
        throw "SHA-256 mismatch for $($artifact.file)"
    }
    $sidecar = "$path.sha256"
    if (-not (Test-Path $sidecar)) {
        throw "Checksum sidecar is missing: $(Split-Path -Leaf $sidecar)"
    }
    $expectedLine = "$actual  $($artifact.file)"
    if ((Get-Content -LiteralPath $sidecar -Raw).Trim() -ne $expectedLine) {
        throw "Checksum sidecar does not match $($artifact.file)"
    }
}

function Test-Sbom([string]$Path, $Edition) {
    $sbom = Get-Content -LiteralPath $Path -Raw -Encoding UTF8 | ConvertFrom-Json
    if ($sbom.bomFormat -ne "CycloneDX" -or $sbom.specVersion -ne "1.6") {
        throw "$($Edition.sbom) must be CycloneDX 1.6 JSON"
    }
    if ($sbom.serialNumber -notmatch '^urn:uuid:[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}$') {
        throw "$($Edition.sbom) is missing a valid deterministic serial number"
    }
    if ($sbom.metadata.component.version -ne $Manifest.version) {
        throw "The component version in $($Edition.sbom) does not match the manifest"
    }
    $native = @($sbom.components | Where-Object { $_.name -match '^tree-sitter' }).Count -gt 0
    if ($native -ne $Edition.nativeCode) {
        throw "$($Edition.sbom) does not match the edition: Python parser listed = $native"
    }
    return $sbom.serialNumber
}

# Looks at one unpacked download.
function Test-Package([string]$Folder, [string]$Archive, $Edition) {
    $required = @("atlas.jar", "atlas.ps1", "atlas.sh", "README.md", "KNOWN_LIMITATIONS.md", "LICENSE", "SECURITY.md",
            "THIRD_PARTY_NOTICES.txt", "BUILD-INFO.json", "bom.cdx.json", "docs/RELEASE.md",
            "docs/RELEASE_NOTES_$($Manifest.version).md", "assurance/README.md", "assurance/THREAT_MODEL.md",
            "third-party-licenses/ANTLR-LICENSE.txt", "third-party-licenses/CHECKER-FRAMEWORK-LICENSE.txt",
            "third-party-licenses/H2-LICENSE.txt", "third-party-licenses/SLF4J-LICENSE.txt")
    $python = @("NOTICE.txt", "ICU-LICENSE.txt", "MINGW-W64-RUNTIME-LICENSE.txt", "TREE-SITTER-LICENSE.txt",
            "TREE-SITTER-NG-LICENSE.txt", "TREE-SITTER-PYTHON-LICENSE.txt") | ForEach-Object { "$PythonNotices/$_" }
    if ($Edition.nativeCode) { $required += $python }
    foreach ($file in $required) {
        if (-not (Test-Path -LiteralPath (Join-Path $Folder $file) -PathType Leaf)) { throw "$Archive is missing $file" }
    }
    if (-not $Edition.nativeCode -and (Test-Path -LiteralPath (Join-Path $Folder $PythonNotices))) {
        throw "$Archive has notices for the Python parser, but it does not contain the parser"
    }

    # Notes for AI tools and design drafts are private and never part of a download.
    $private = @(Get-ChildItem -LiteralPath $Folder -Recurse -Force |
            Where-Object { $_.Name -match '^(AGENTS\.md|CLAUDE\.md|\.claude|\.codex|stitch.*)$' })
    if ($private.Count -gt 0) { throw "$Archive contains a private file: $($private[0].Name)" }

    $jar = Join-Path $Folder "atlas.jar"
    if ((Get-FileHash -LiteralPath $jar -Algorithm SHA256).Hash.ToLowerInvariant() -ne $Edition.jarSha256) {
        throw "atlas.jar in $Archive is not the one in the manifest"
    }
    $entries = Get-ZipEntryNames $jar
    $native = @($entries | Where-Object { $_ -match '\.(dll|so|dylib|jnilib)$' }).Count -gt 0
    $parser = $entries -contains "com/codeatlas/parser/treesitter/PythonParser.class"
    if ($native -ne $Edition.nativeCode -or $parser -ne $Edition.nativeCode) {
        throw "atlas.jar in $Archive does not match the edition: native code = $native, Python parser = $parser"
    }
    $sbomHash = @($Manifest.artifacts | Where-Object { $_.file -eq $Edition.sbom })[0].sha256
    if ((Get-FileHash -LiteralPath (Join-Path $Folder "bom.cdx.json") -Algorithm SHA256).Hash.ToLowerInvariant() -ne $sbomHash) {
        throw "The SBOM in $Archive is not $($Edition.sbom)"
    }
    $info = Get-Content -LiteralPath (Join-Path $Folder "BUILD-INFO.json") -Raw -Encoding UTF8 | ConvertFrom-Json
    if ($info.version -ne $Manifest.version -or $info.edition -ne $Edition.id -or
            $info.sourceCommit -ne $Manifest.source.commit) {
        throw "BUILD-INFO.json in $Archive does not match the manifest"
    }
    $printed = (& java -jar $jar --version | Out-String).Trim()
    if ($LASTEXITCODE -ne 0 -or $printed -ne "Code Atlas $($Manifest.version)") {
        throw "atlas.jar in $Archive says '$printed' and not version $($Manifest.version)"
    }
    if ([System.IO.File]::ReadAllText((Join-Path $Folder "atlas.sh")).Contains("`r")) {
        throw "atlas.sh in $Archive has Windows line ends"
    }
}

$Serials = @($Manifest.editions | ForEach-Object { Test-Sbom (Join-Path $DistPath $_.sbom) $_ } | Select-Object -Unique)
if ($Serials.Count -ne $ReleaseEditions.Count) { throw "Each edition needs an SBOM with its own serial number" }

$Archives = @()
$Work = Join-Path ([System.IO.Path]::GetTempPath()) "code-atlas-verify-$([Guid]::NewGuid().ToString('N'))"
try {
    foreach ($edition in $Manifest.editions) {
        foreach ($archive in $edition.archives) {
            $path = Join-Path $DistPath $archive
            $target = Join-Path $Work ($archive -replace '\W', '-')
            New-Item -ItemType Directory -Force -Path $target | Out-Null
            if ($archive.EndsWith(".zip")) {
                Expand-Archive -LiteralPath $path -DestinationPath $target
            } else {
                & $TarProgram -xzf $path -C $target
                if ($LASTEXITCODE -ne 0) { throw "Cannot unpack $archive" }
                $script = @(& $TarProgram -tvzf $path | Where-Object { $_ -match '/atlas\.sh$' })
                if ($script.Count -ne 1 -or $script[0] -notmatch '^-rwxr.xr.x') {
                    throw "atlas.sh in $archive does not have the right to run"
                }
            }
            $top = @(Get-ChildItem -LiteralPath $target -Force)
            if ($top.Count -ne 1 -or $top[0].Name -ne $edition.name) {
                throw "$archive must contain one folder with the name $($edition.name)"
            }
            Test-Package $top[0].FullName $archive $edition
            $Archives += $archive
        }
    }
} finally {
    Remove-Item -LiteralPath $Work -Recurse -Force -ErrorAction SilentlyContinue
}

if ($RequireSignatures) {
    if (-not (Get-Command gpg -ErrorAction SilentlyContinue)) {
        throw "GPG is required to verify detached signatures"
    }
    $SignedFiles = @($ManifestPath) + @($Manifest.artifacts | ForEach-Object { Join-Path $DistPath $_.file })
    foreach ($file in $SignedFiles) {
        if (-not (Test-Path "$file.asc")) {
            throw "Detached signature is missing for $(Split-Path -Leaf $file)"
        }
        & gpg --verify "$file.asc" $file
        if ($LASTEXITCODE -ne 0) { throw "Signature verification failed for $file" }
    }
}

Write-Host "Verified $($Manifest.artifacts.Count) artifacts and $($Archives.Count) downloads of $($ReleaseEditions.Count) editions."
