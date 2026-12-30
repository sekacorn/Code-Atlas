# The two editions of the download. The package script and the verify script both use this list.
$ReleaseEditions = @(
    [ordered]@{
        id = "with-python"
        suffix = "-with-python"
        description = "Java, Ada and Python. Contains native code for the Python parser. Recommended for most users."
        recommended = $true
        nativeCode = $true
        mavenArguments = @("-Ptreesitter")
    },
    [ordered]@{
        id = "java-ada"
        suffix = ""
        description = "Java and Ada only, with no native code. For restricted computers."
        recommended = $false
        nativeCode = $false
        mavenArguments = @()
    }
)

# Only the edition with Python contains these components, so only its download has this folder.
$PythonNotices = "third-party-licenses/python-parser"

# The tar of Windows, because another one on PATH, such as the one of Git, cannot read "C:".
$TarProgram = if ($env:OS -eq "Windows_NT") { Join-Path $env:SystemRoot "System32\tar.exe" } else { "tar" }

# The same file name as in a normal zip file, on every operating system.
function Get-ZipEntryNames([string]$Path) {
    Add-Type -AssemblyName System.IO.Compression.FileSystem
    $zip = [System.IO.Compression.ZipFile]::OpenRead($Path)
    try {
        return @($zip.Entries | ForEach-Object { $_.FullName.Replace("\", "/") })
    } finally {
        $zip.Dispose()
    }
}
