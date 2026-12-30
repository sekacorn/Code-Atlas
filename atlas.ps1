<#
  Code Atlas launcher (Windows PowerShell).

  Usage:
    .\atlas.ps1                     open the interactive menu
    .\atlas.ps1 scan <repo>         scan a repository and write the HTML report
    .\atlas.ps1 onboard             write the onboarding report of the last scan
    .\atlas.ps1 explore             open the read-only explorer (search and browse)
    .\atlas.ps1 explore-stop        stop the explorer
    .\atlas.ps1 start               serve the report at http://127.0.0.1:<port>
    .\atlas.ps1 stop                stop the report server
    .\atlas.ps1 status              show the jar, the last scan and the server
    .\atlas.ps1 orient|lineage|graph [arg]   query the last scan
    .\atlas.ps1 build               compile the jar (only in a copy of the source)
    .\atlas.ps1 --<option> ...      give all arguments to atlas.jar, for example
                                    .\atlas.ps1 --hardened scan <repo>

  Needs Java 21 or newer. The script looks in JAVA_HOME first, then on PATH.
  Only "build" needs Maven. Works offline and listens only on 127.0.0.1.
#>
$ErrorActionPreference = "Continue"
$Action = if ($args.Count -gt 0) { "$($args[0])" } else { "menu" }
$Arg    = if ($args.Count -gt 1) { "$($args[1])" } else { "" }

$AtlasHome = Split-Path -Parent $MyInvocation.MyCommand.Path
# A download has atlas.jar next to this script. A copy of the source has it in the build folder.
$Jar       = Join-Path $AtlasHome "atlas.jar"
if (-not (Test-Path -LiteralPath $Jar)) { $Jar = Join-Path $AtlasHome "atlas-cli\target\atlas.jar" }
$IsSource  = Test-Path -LiteralPath (Join-Path $AtlasHome "pom.xml")
$Java      = $null
$JavaFromPath = $false
$Failed    = $false
$FailCode  = 1
$ReportDir = Join-Path $AtlasHome "atlas-report"
$StateDir  = Join-Path $AtlasHome ".atlas-run"
$PidFile   = Join-Path $StateDir "server.pid"
$RepoFile  = Join-Path $StateDir "last-repo"
$UiPidFile = Join-Path $StateDir "explorer.pid"
if ($env:ATLAS_PORT) { $Port = $env:ATLAS_PORT } else { $Port = "8137" }
if ($env:ATLAS_UI_PORT) { $UiPort = $env:ATLAS_UI_PORT } else { $UiPort = "8138" }
New-Item -ItemType Directory -Force -Path $StateDir | Out-Null

function Have($cmd) { return [bool](Get-Command $cmd -ErrorAction SilentlyContinue) }
function Ok($m)   { Write-Host "  [OK] $m" -ForegroundColor Green }
function Warn($m) { Write-Host "  [!]  $m" -ForegroundColor Yellow }
function Fail($m) { $script:Failed = $true; Write-Host "  [x]  $m" -ForegroundColor Red }

# --- Java ------------------------------------------------------------------
function Get-JavaVersion($program) {
    # "java -version" writes to the error stream.
    $text = (& $program -version 2>&1 | ForEach-Object { "$_" }) -join "`n"
    if ($text -match 'version "(?:1\.)?(\d+)') { return [int]$Matches[1] }
    return 0
}

# Finds Java 21 or newer: first in JAVA_HOME, then on PATH.
function Need-Java {
    if ($script:Java) { return $true }
    $found = @()
    $places = @()
    if (-not [string]::IsNullOrWhiteSpace($env:JAVA_HOME)) {
        $places += ,@("JAVA_HOME", ($env:JAVA_HOME.Trim().Trim('"').TrimEnd('\', '/') + "\bin\java"))
    }
    $places += ,@("PATH", "java")
    foreach ($place in $places) {
        $command = Get-Command $place[1] -CommandType Application -ErrorAction SilentlyContinue | Select-Object -First 1
        if (-not $command) {
            if ($place[0] -eq "JAVA_HOME") { $found += "JAVA_HOME is $env:JAVA_HOME, but there is no Java in it" }
            continue
        }
        $version = Get-JavaVersion $command.Source
        if ($version -ge 21) {
            $script:Java = $command.Source
            $script:JavaFromPath = $place[0] -eq "PATH"
            return $true
        }
        $name = if ($version -gt 0) { "Java $version" } else { "a Java that does not start" }
        $found += "$name from $($place[0]): $($command.Source)"
    }
    Fail "Code Atlas needs Java 21 or newer."
    if ($found.Count -eq 0) { Write-Host "       This computer has no Java in JAVA_HOME or on PATH." }
    foreach ($line in $found) { Write-Host "       Found $line" }
    Write-Host "       Install a JDK, version 21 or newer. For example:"
    Write-Host "         winget install Microsoft.OpenJDK.21"
    Write-Host "         or download it from https://learn.microsoft.com/java/openjdk/download"
    Write-Host "       Then open a new terminal and try again."
    Write-Host "       If you have Java 21 already, set JAVA_HOME to its folder. For example:"
    Write-Host '         $env:JAVA_HOME = "C:\Program Files\Microsoft\<the folder that starts with jdk-21>"'
    return $false
}

# Start-Process does not put quotes around an argument that has a space.
function Quote($text) { return '"' + ($text -replace '(\\+)$', '$1$1') + '"' }

function Do-Build {
    if (-not $IsSource) { Ok "This download is ready to use. There is nothing to build."; return $true }
    if (-not (Need-Java)) { return $false }
    if (-not (Have "mvn"))  { Fail "Maven (mvn) not found - needed only to build."; return $false }
    Write-Host "Building Code Atlas (mvn clean install)..."
    $savedJavaHome = $env:JAVA_HOME
    Push-Location -LiteralPath $AtlasHome
    try {
        # Maven also prefers JAVA_HOME. If that Java is too old, let Maven use the one on PATH.
        if ($JavaFromPath) { $env:JAVA_HOME = $null }
        & mvn -q clean install | Out-Host
        $code = $LASTEXITCODE
    } finally { $env:JAVA_HOME = $savedJavaHome; Pop-Location }
    if ($code -eq 0) { Ok "Built: $Jar"; return $true } else { Fail "Build failed."; return $false }
}

function Ensure-Jar {
    if (-not (Need-Java)) { return $false }
    if (Test-Path -LiteralPath $Jar) { return $true }
    if (-not $IsSource) { Fail "atlas.jar is missing. Unpack the download again."; return $false }
    Warn "The runnable jar is not built yet - building now."
    return (Do-Build)
}

function Save-Repo($p) { [System.IO.File]::WriteAllText($RepoFile, $p) }
function Last-Repo {
    if (Test-Path -LiteralPath $RepoFile) { return ([System.IO.File]::ReadAllText($RepoFile)).Trim() } else { return "" }
}
function Require-Repo {
    $r = Last-Repo
    if ([string]::IsNullOrWhiteSpace($r)) { Fail "No repository scanned yet - run a scan first."; return $null }
    return $r
}

function Do-Scan($repo) {
    if (-not (Ensure-Jar)) { return }
    if ([string]::IsNullOrWhiteSpace($repo)) { $repo = Read-Host "  Path to the repository to scan" }
    if (-not (Test-Path -LiteralPath $repo -PathType Container)) { Fail "Not a directory: $repo"; return }
    $repo = (Resolve-Path -LiteralPath $repo).ProviderPath
    if ($repo.Length -gt 3) { $repo = $repo.TrimEnd('\', '/') }
    if ("$AtlasHome\".StartsWith($repo.TrimEnd('\') + "\", [System.StringComparison]::OrdinalIgnoreCase)) {
        Fail "Code Atlas is in this repository, and it does not write into a repository. Move the folder of Code Atlas to another place."
        return
    }
    & $Java -jar $Jar scan $repo --out $ReportDir
    if ($LASTEXITCODE -eq 0) {
        Save-Repo $repo
        Ok "Report written: $ReportDir\report.html"
        Ok "Next: .\atlas.ps1 onboard, or .\atlas.ps1 explore"
    } else { Fail "Scan failed." }
}

# --- the programs that run in the background ------------------------------
# A state file has the process id and the start time. Windows gives the id of a program that ended
# to another program, so the id alone does not prove that it is the program that this script started.
function Save-Process($file, $process) {
    [System.IO.File]::WriteAllText($file, "$($process.Id) $($process.StartTime.ToFileTimeUtc())")
}
function Get-Saved($file) {
    if (-not (Test-Path -LiteralPath $file)) { return @() }
    return @(([System.IO.File]::ReadAllText($file)).Trim() -split '\s+')
}
function Is-Running($file) {
    $saved = @(Get-Saved $file)
    if ($saved.Count -ne 2) { return $false }
    $p = Get-Process -Id $saved[0] -ErrorAction SilentlyContinue
    return ($null -ne $p) -and ($null -ne $p.StartTime) -and ("$($p.StartTime.ToFileTimeUtc())" -eq $saved[1])
}
function Remove-Saved($file) { Remove-Item -LiteralPath $file -ErrorAction SilentlyContinue }
function Stop-Saved($file, $name) {
    $saved = @(Get-Saved $file)
    if (Is-Running $file) {
        Stop-Process -Id $saved[0] -Force -ErrorAction SilentlyContinue
        Ok "$name stopped."
    } elseif ($saved.Count -gt 0 -and (Get-Process -Id $saved[0] -ErrorAction SilentlyContinue)) {
        Warn "Process $($saved[0]) is not the one that Code Atlas started, so it was not stopped."
    } else {
        Write-Host "  $name is not running."
    }
    Remove-Saved $file
}
# Start-Process reads "[" in the current folder and in the paths of the log files as a wildcard, and
# no form of the path prevents that. So it gets another current folder, and other log files if needed.
$LogDir = if ($StateDir -match '[\[\]]') { [System.IO.Path]::GetTempPath() } else { $StateDir }
function Start-InBackground($name, $arguments) {
    return Start-Process -FilePath $Java -ArgumentList $arguments -NoNewWindow -PassThru `
        -WorkingDirectory ([System.IO.Path]::GetPathRoot($AtlasHome)) `
        -RedirectStandardOutput (Join-Path $LogDir "$name.log") -RedirectStandardError (Join-Path $LogDir "$name.err")
}
# The same setting that atlas.jar uses. Only "true" and "1" turn hardened mode on.
function Refuse-InHardenedMode($name) {
    if ($env:ATLAS_HARDENED -ne "true" -and $env:ATLAS_HARDENED -ne "1") { return $false }
    Fail "$name is disabled in hardened mode. Open the report file directly: $ReportDir\report.html"
    return $true
}
function Open-Page($url) { if (-not $env:ATLAS_NO_BROWSER) { Start-Process $url } }

function Do-Start {
    if (Refuse-InHardenedMode "The report server") { return }
    if (-not (Test-Path -LiteralPath (Join-Path $ReportDir "report.html"))) { Fail "No report yet - run a scan first."; return }
    $url = "http://127.0.0.1:$Port/report.html"
    if (Is-Running $PidFile) { Ok "Already serving: $url"; Open-Page $url; return }
    if (-not (Need-Java)) { return }
    # The web server of the JDK, the same one as the command "jwebserver".
    $p = Start-InBackground "server" @("-m", "jdk.httpserver", "-b", "127.0.0.1", "-p", "$Port", "-d", (Quote $ReportDir))
    Save-Process $PidFile $p
    Start-Sleep -Seconds 1
    if (Is-Running $PidFile) { Ok "Report server started (loopback only): $url"; Open-Page $url }
    else { Fail "Server did not start; see $(Join-Path $LogDir "server.err")"; Remove-Saved $PidFile }
}

function Do-Stop { Stop-Saved $PidFile "Report server" }

# atlas.jar has printed the reason already. A program that calls this script needs the exit code.
function Keep-ExitCode { if ($LASTEXITCODE -ne 0) { $script:Failed = $true; $script:FailCode = $LASTEXITCODE } }

function Do-Orient {
    if (-not (Ensure-Jar)) { return }
    $r = Require-Repo; if ($r) { & $Java -jar $Jar orient --repo $r; Keep-ExitCode }
}

function Do-Lineage($start) {
    if (-not (Ensure-Jar)) { return }
    $r = Require-Repo; if (-not $r) { return }
    if ([string]::IsNullOrWhiteSpace($start)) { $start = Read-Host '  Start (e.g. "POST /customers" or a stable id)' }
    & $Java -jar $Jar lineage $start --downstream --repo $r
    Keep-ExitCode
}

function Do-Graph($type) {
    if (-not (Ensure-Jar)) { return }
    $r = Require-Repo; if (-not $r) { return }
    if ([string]::IsNullOrWhiteSpace($type)) { $type = Read-Host "  Graph [dependency|call|dead-code|architecture]" }
    $out = Join-Path $ReportDir "graph-$type.svg"
    & $Java -jar $Jar graph --type $type --format svg --repo $r -o $out
    if ($LASTEXITCODE -eq 0) { Ok "Graph written: $out (view via the report server or open directly)" } else { Fail "The graph was not written." }
}

function Do-Explore {
    if (Refuse-InHardenedMode "The explorer") { return }
    if (-not (Ensure-Jar)) { return }
    $r = Require-Repo; if (-not $r) { return }
    $url = "http://127.0.0.1:$UiPort/"
    if (Is-Running $UiPidFile) { Ok "Explorer already running: $url"; Open-Page $url; return }
    $p = Start-InBackground "explorer" @("-jar", (Quote $Jar), "serve", "--repo", (Quote $r), "--port", "$UiPort")
    Save-Process $UiPidFile $p
    Start-Sleep -Seconds 2
    if (Is-Running $UiPidFile) {
        Ok "Explorer (read-only, loopback only): $url"
        Open-Page $url
    } else {
        Fail "Explorer did not start; see $(Join-Path $LogDir "explorer.err")"
        Remove-Saved $UiPidFile
    }
}

function Do-ExploreStop { Stop-Saved $UiPidFile "Explorer" }

function Do-Onboard {
    if (-not (Ensure-Jar)) { return }
    $r = Require-Repo; if (-not $r) { return }
    $out = Join-Path $AtlasHome "atlas-onboarding-report"
    & $Java -jar $Jar onboard $r --output $out
    if ($LASTEXITCODE -eq 0) { Ok "Onboarding package written: $out\onboarding-report.html" } else { Fail "Onboarding failed." }
}

function Do-Status {
    Write-Host "  Code Atlas status"
    if (Test-Path -LiteralPath $Jar) { Ok "jar: $Jar" } elseif ($IsSource) { Warn "jar not built (option 1)" } else { Fail "atlas.jar is missing. Unpack the download again." }
    $r = Last-Repo
    if (-not [string]::IsNullOrWhiteSpace($r)) { Ok "last scan: $r" } else { Warn "no repository scanned yet (option 2)" }
    if (Is-Running $PidFile) { Ok "report server: http://127.0.0.1:$Port/report.html (running)" }
    else { Write-Host "  report server: stopped" }
}

function Show-Menu {
    while ($true) {
        Write-Host ""
        Write-Host "==================  Code Atlas  ==================" -ForegroundColor Cyan
        if ($IsSource) { Write-Host "  1) Build            compile the runnable jar" }
        Write-Host "  2) Scan a repository"
        Write-Host "  3) Start report server   (view the HTML report)"
        Write-Host "  4) Stop report server"
        Write-Host "  5) Orient            'where do I start?'"
        Write-Host "  6) Lineage           trace where data flows"
        Write-Host "  7) Export a graph    (SVG)"
        Write-Host "  8) Onboard           guided onboarding package"
        Write-Host "  9) Explore           search + browse the model (read-only UI)"
        Write-Host " 10) Stop explorer"
        Write-Host " 11) Status"
        Write-Host "  0) Quit"
        $choice = Read-Host "  Choose"
        switch ($choice) {
            "1" { Do-Build | Out-Null }
            "2" { Do-Scan "" }
            "3" { Do-Start }
            "4" { Do-Stop }
            "5" { Do-Orient }
            "6" { Do-Lineage "" }
            "7" { Do-Graph "" }
            "8" { Do-Onboard }
            "9" { Do-Explore }
            "10" { Do-ExploreStop }
            "11" { Do-Status }
            "0" { Do-Stop; Do-ExploreStop; Write-Host "  Goodbye."; return }
            default { Fail "Unknown option: $choice" }
        }
    }
}

if ($Action.StartsWith("-")) {
    if (-not (Ensure-Jar)) { exit 1 }
    & $Java -jar $Jar @args
    exit $LASTEXITCODE
}
if ($args.Count -gt 2) {
    Fail "Too many values. Put quotes around a path or a name that has a space."
    exit 2
}
switch ($Action.ToLower()) {
    "build"   { Do-Build | Out-Null }
    "scan"    { Do-Scan $Arg }
    "start"   { Do-Start }
    "stop"    { Do-Stop }
    "status"  { Do-Status }
    "orient"  { Do-Orient }
    "lineage" { Do-Lineage $Arg }
    "graph"   { Do-Graph $Arg }
    "onboard" { Do-Onboard }
    "explore" { Do-Explore }
    "explore-stop" { Do-ExploreStop }
    "menu"    { Show-Menu }
    default   { Fail "Unknown action: $Action (try: build scan start stop status orient lineage graph onboard explore explore-stop)"; exit 2 }
}
if ($Failed -and $Action -ne "menu") { exit $FailCode }
