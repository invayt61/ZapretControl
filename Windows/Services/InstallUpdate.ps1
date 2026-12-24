param(
    [int]$ProcessId,
    [string]$Source,
    [string]$Target,
    [string]$ExpectedHash
)
$ErrorActionPreference = 'Stop'
$root = (Resolve-Path -LiteralPath $PSScriptRoot).ProviderPath
if ((Split-Path -Leaf $root) -notmatch '^ZapretControl-app-update-[0-9a-f]{32}$' -or
    [IO.Path]::GetFullPath($Source) -ne (Join-Path $root 'ZapretControl.exe') -or
    (Split-Path -Leaf $Target) -ne 'ZapretControl.exe') {
    throw 'Unexpected installer path.'
}
$directory = Split-Path -Parent $Target
$id = [guid]::NewGuid().ToString('N')
$staged = Join-Path $directory "$id.new"
$backup = Join-Path $directory "$id.bak"
$installed = $false
try {
    $old = Get-Process -Id $ProcessId -ErrorAction SilentlyContinue
    if ($old -and !$old.WaitForExit(60000)) { throw 'Application did not close in time.' }
    try {
        [IO.File]::Copy($Source, $staged)
        if ((Get-FileHash -LiteralPath $staged -Algorithm SHA256).Hash -ne $ExpectedHash) {
            throw 'Unexpected application hash.'
        }
        [IO.File]::Replace($staged, $Target, $backup)
        $installed = $true
        $app = Start-Process -FilePath $Target -WorkingDirectory $directory -PassThru
        if ($app.WaitForExit(2000)) { throw 'The updated application closed during startup.' }
    } catch {
        if ($installed) { [IO.File]::Replace($backup, $Target, $staged) }
        Start-Process -FilePath $Target -WorkingDirectory $directory
        throw
    }
    [IO.File]::Delete($backup)
} catch {
    [IO.File]::WriteAllText((Join-Path $directory 'update-error.log'), $_.Exception.Message)
    throw
} finally {
    [IO.File]::Delete($staged)
    [IO.File]::Delete($Source)
    [IO.File]::Delete((Join-Path $root 'release.zip'))
    [IO.File]::Delete($PSCommandPath)
    if (![IO.Directory]::EnumerateFileSystemEntries($root).GetEnumerator().MoveNext()) {
        [IO.Directory]::Delete($root)
    }
}
