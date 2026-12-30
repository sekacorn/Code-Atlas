param(
    [string]$Version = "",
    [string]$OutputDir = "dist",
    [switch]$AllowDirty
)

$ErrorActionPreference = "Stop"
. (Join-Path $PSScriptRoot "release-editions.ps1")

$RepoRoot = Split-Path -Parent $PSScriptRoot
$PomPath = Join-Path $RepoRoot "pom.xml"
$JarPath = Join-Path $RepoRoot "atlas-cli\target\atlas.jar"
$SbomPath = Join-Path $RepoRoot "target\bom.json"
$DistPath = [System.IO.Path]::GetFullPath((Join-Path $RepoRoot $OutputDir))
$Utf8NoBom = [System.Text.UTF8Encoding]::new($false)

function Invoke-Checked([string]$Program, [string[]]$Arguments) {
    # Windows PowerShell can stop at a warning of the program. Only the exit code counts.
    $ErrorActionPreference = "Continue"
    & $Program @Arguments
    if ($LASTEXITCODE -ne 0) {
        throw "$Program failed with exit code $LASTEXITCODE"
    }
}

function Get-ProjectVersion {
    [xml]$pom = Get-Content -Path $PomPath
    $raw = $pom.project.version
    if ([string]::IsNullOrWhiteSpace($raw)) {
        throw "Could not read project version from pom.xml"
    }
    return ($raw -replace "-SNAPSHOT$", "")
}

# Makes a .tar.gz of one folder. The start script gets the right to run, also on Windows,
# where files do not have that right.
function New-TarArchive([string]$Archive, [string]$StageRoot, [string]$FolderName) {
    $script = Join-Path (Join-Path $StageRoot $FolderName) "atlas.sh"
    Push-Location $StageRoot
    try {
        if ($env:OS -eq "Windows_NT") {
            Move-Item -LiteralPath $script -Destination (Join-Path $StageRoot "start-script")
            [System.IO.File]::WriteAllText((Join-Path $StageRoot "start-script.mtree"),
                    "#mtree`n$FolderName/atlas.sh type=file mode=0755 contents=start-script`n", $Utf8NoBom)
            Invoke-Checked $TarProgram @("-czf", $Archive, $FolderName, "@start-script.mtree")
        } else {
            Invoke-Checked "chmod" @("755", $script)
            Invoke-Checked $TarProgram @("-czf", $Archive, $FolderName)
        }
    } finally {
        Pop-Location
    }
}

function Get-GitValue([string[]]$Arguments) {
    $value = & git -C $RepoRoot @Arguments
    if ($LASTEXITCODE -ne 0) {
        throw "git failed while collecting release provenance"
    }
    return ($value | Out-String).Trim()
}

function Get-NativeFirstLine([string]$Program, [string[]]$Arguments) {
    $previousPreference = $ErrorActionPreference
    try {
        $ErrorActionPreference = "Continue"
        $output = & $Program @Arguments 2>&1
        if ($LASTEXITCODE -ne 0) {
            throw "$Program failed while collecting build metadata"
        }
        return ($output | Select-Object -First 1).ToString()
    } finally {
        $ErrorActionPreference = $previousPreference
    }
}

function Write-Text([string]$Path, [string]$Value) {
    [System.IO.File]::WriteAllText($Path, $Value + "`n", $Utf8NoBom)
}

function Write-Checksum([string]$Path) {
    $hash = Get-FileHash -Path $Path -Algorithm SHA256
    $line = "$($hash.Hash.ToLowerInvariant())  $(Split-Path -Leaf $Path)"
    [System.IO.File]::WriteAllText("$Path.sha256", "$line`n", [System.Text.ASCIIEncoding]::new())
}

function Get-DeterministicUuidUrn([string]$Value) {
    $sha = [System.Security.Cryptography.SHA256]::Create()
    try {
        $bytes = [System.Text.Encoding]::UTF8.GetBytes($Value)
        $hex = ([BitConverter]::ToString($sha.ComputeHash($bytes)) -replace "-", "").ToLowerInvariant()
    } finally {
        $sha.Dispose()
    }
    $uuid = $hex.Substring(0, 8) + "-" + $hex.Substring(8, 4) + "-5" +
            $hex.Substring(13, 3) + "-8" + $hex.Substring(17, 3) + "-" +
            $hex.Substring(20, 12)
    return "urn:uuid:$uuid"
}

if ([string]::IsNullOrWhiteSpace($Version)) {
    $Version = Get-ProjectVersion
}

$SourceCommit = Get-GitValue @("rev-parse", "HEAD")
$SourceTimestamp = Get-GitValue @("show", "-s", "--format=%cI", "HEAD")
$Dirty = -not [string]::IsNullOrWhiteSpace((Get-GitValue @("status", "--porcelain")))
if ($Dirty -and -not $AllowDirty) {
    throw "Release packaging requires a clean worktree. Commit the intended release or use -AllowDirty for local testing."
}
$OutputTimestamp = [DateTimeOffset]::Parse($SourceTimestamp).ToUniversalTime().ToString("yyyy-MM-ddTHH:mm:ssZ")

$JavaVersion = Get-NativeFirstLine "java" @("-version")
$MavenVersion = Get-NativeFirstLine "mvn" @("-version")

Remove-Item -LiteralPath $DistPath -Recurse -Force -ErrorAction SilentlyContinue
New-Item -ItemType Directory -Force -Path $DistPath | Out-Null

$Editions = @()
foreach ($edition in $ReleaseEditions) {
    $Name = "code-atlas-$Version$($edition.suffix)"
    Write-Host "Building $Name"

    # Each edition has its own full build with all tests, because the program and the SBOM differ.
    Push-Location $RepoRoot
    try {
        Invoke-Checked "mvn" (@("-B", "-ntp") + $edition.mavenArguments + @("clean", "verify",
                "-Dproject.build.outputTimestamp=$OutputTimestamp"))
    } finally {
        Pop-Location
    }
    if (-not (Test-Path $JarPath)) {
        throw "Runnable jar not found: $JarPath"
    }
    if (-not (Test-Path $SbomPath)) {
        throw "CycloneDX SBOM not found: $SbomPath"
    }

    $ReleaseSbom = Join-Path $DistPath "$Name.cdx.json"
    $Sbom = Get-Content -LiteralPath $SbomPath -Raw -Encoding UTF8 | ConvertFrom-Json
    if ($Sbom.bomFormat -ne "CycloneDX" -or [string]::IsNullOrWhiteSpace($Sbom.specVersion)) {
        throw "Generated SBOM is not valid CycloneDX JSON"
    }
    if ([string]::IsNullOrWhiteSpace($Sbom.serialNumber)) {
        $Sbom | Add-Member -NotePropertyName serialNumber -NotePropertyValue `
                (Get-DeterministicUuidUrn "Code Atlas|$Version|$($edition.id)|$SourceCommit")
    }
    Write-Text $ReleaseSbom ($Sbom | ConvertTo-Json -Depth 100)
    Write-Checksum $ReleaseSbom

    $StageRoot = Join-Path $DistPath "stage-$($edition.id)"
    $PackageRoot = Join-Path $StageRoot $Name
    New-Item -ItemType Directory -Force -Path (Join-Path $PackageRoot "docs") | Out-Null

    Copy-Item -LiteralPath $JarPath -Destination (Join-Path $PackageRoot "atlas.jar")
    Copy-Item -LiteralPath $ReleaseSbom -Destination (Join-Path $PackageRoot "bom.cdx.json")
    Copy-Item -LiteralPath (Join-Path $RepoRoot "docs/RELEASE.md") -Destination (Join-Path $PackageRoot "docs")
    Copy-Item -LiteralPath (Join-Path $RepoRoot "LICENSE") -Destination $PackageRoot
    Copy-Item -LiteralPath (Join-Path $RepoRoot "SECURITY.md") -Destination $PackageRoot
    Copy-Item -LiteralPath (Join-Path $RepoRoot "THIRD_PARTY_NOTICES.txt") -Destination $PackageRoot
    Copy-Item -LiteralPath (Join-Path $RepoRoot "third-party-licenses") -Destination $PackageRoot -Recurse
    if (-not $edition.nativeCode) {
        Remove-Item -LiteralPath (Join-Path $PackageRoot $PythonNotices) -Recurse -Force
    }
    Copy-Item -LiteralPath (Join-Path $RepoRoot "atlas.ps1") -Destination $PackageRoot
    [System.IO.File]::WriteAllText((Join-Path $PackageRoot "atlas.sh"),
            [System.IO.File]::ReadAllText((Join-Path $RepoRoot "atlas.sh")).Replace("`r`n", "`n"), $Utf8NoBom)
    Copy-Item -LiteralPath (Join-Path $RepoRoot "assurance") -Destination $PackageRoot -Recurse
    New-Item -ItemType Directory -Force -Path (Join-Path $PackageRoot "atlas-parser-treesitter") | Out-Null
    Copy-Item -LiteralPath (Join-Path $RepoRoot "atlas-parser-treesitter/README.md") `
            -Destination (Join-Path $PackageRoot "atlas-parser-treesitter")

    $ReleaseNotes = Join-Path $RepoRoot "docs/RELEASE_NOTES_$Version.md"
    if (-not (Test-Path $ReleaseNotes)) {
        throw "Release notes missing: $ReleaseNotes"
    }
    Copy-Item -LiteralPath $ReleaseNotes -Destination (Join-Path $PackageRoot "docs")

    $ImageSource = Join-Path $RepoRoot "docs\images"
    $ImageDestination = Join-Path $PackageRoot "docs\images"
    if (-not (Test-Path $ImageSource)) {
        throw "Release screenshots missing: $ImageSource"
    }
    New-Item -ItemType Directory -Force -Path $ImageDestination | Out-Null
    Copy-Item -Path (Join-Path $ImageSource "*") -Destination $ImageDestination

    $Docs = @("README.md", "KNOWN_LIMITATIONS.md", "CURRENT_STATE.md", "EVIDENCE_MODEL.md",
              "STABLE_IDENTIFIERS.md", "DATA_LINEAGE.md", "ONBOARDING.md",
              "PERSISTENCE.md", "INCREMENTAL_ANALYSIS.md")
    foreach ($doc in $Docs) {
        $source = Join-Path $RepoRoot $doc
        if (-not (Test-Path $source)) {
            throw "Release doc missing: $doc"
        }
        Copy-Item -LiteralPath $source -Destination $PackageRoot
    }

    $BuildInfo = [ordered]@{
        schemaVersion = 1
        product = "Code Atlas"
        version = $Version
        edition = $edition.id
        nativeCode = $edition.nativeCode
        sourceRepository = "https://github.com/sekacorn/Code-Atlas"
        sourceCommit = $SourceCommit
        sourceCommitTimestamp = $SourceTimestamp
        sourceDirty = $Dirty
        java = $JavaVersion
        maven = $MavenVersion
        sbom = "bom.cdx.json"
        jarSha256 = (Get-FileHash -LiteralPath $JarPath -Algorithm SHA256).Hash.ToLowerInvariant()
    }
    Write-Text (Join-Path $PackageRoot "BUILD-INFO.json") ($BuildInfo | ConvertTo-Json -Depth 5)

    # The .zip is for Windows, and the .tar.gz is for Linux and macOS.
    $Zip = Join-Path $DistPath "$Name.zip"
    Compress-Archive -Path $PackageRoot -DestinationPath $Zip -Force
    Write-Checksum $Zip
    $Tar = Join-Path $DistPath "$Name.tar.gz"
    New-TarArchive $Tar $StageRoot $Name
    Write-Checksum $Tar

    $Editions += [ordered]@{
        id = $edition.id
        name = $Name
        description = $edition.description
        recommended = $edition.recommended
        nativeCode = $edition.nativeCode
        jarSha256 = $BuildInfo.jarSha256
        sbom = "$Name.cdx.json"
        archives = @("$Name.zip", "$Name.tar.gz")
    }
}

Get-ChildItem -LiteralPath $DistPath -Directory -Filter "stage-*" |
    Remove-Item -Recurse -Force

& (Join-Path $PSScriptRoot "generate-release-manifest.ps1") `
        -Version $Version -DistPath $DistPath -SourceCommit $SourceCommit `
        -SourceTimestamp $SourceTimestamp -SourceDirty:$Dirty -Editions $Editions
Write-Checksum (Join-Path $DistPath "release-manifest.json")

Write-Host "Release artifacts written to $DistPath"
