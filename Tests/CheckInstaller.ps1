# Windows PowerShell 5.1. Exercise the real installer against disposable test binaries.
$ErrorActionPreference = 'Stop'
$root = Join-Path ([IO.Path]::GetTempPath()) ('ZapretControl-installer-test-' + [guid]::NewGuid().ToString('N'))
[IO.Directory]::CreateDirectory($root) | Out-Null
$root = (Resolve-Path -LiteralPath $root).ProviderPath
$target = Join-Path $root 'ZapretControl.exe'
$installer = Join-Path $PSScriptRoot '..\Windows\Services\InstallUpdate.ps1'
try {
    Add-Type -TypeDefinition 'class PreviousBuild { static void Main() {} }' -OutputType WindowsApplication -OutputAssembly $target
    $previousHash = (Get-FileHash -LiteralPath $target).Hash
    foreach ($case in @('Rollback','InvalidHash','Success')) {
        $work = Join-Path $root ('ZapretControl-app-update-' + [guid]::NewGuid().ToString('N'))
        [IO.Directory]::CreateDirectory($work) | Out-Null
        $source = Join-Path $work 'ZapretControl.exe'
        $script = Join-Path $work 'install.ps1'
        Copy-Item -LiteralPath $installer -Destination $script
        $delay = if ($case -eq 'Success') { 2500 } else { 0 }
        Add-Type -TypeDefinition "class $case { static void Main() { System.Threading.Thread.Sleep($delay); } }" -OutputType WindowsApplication -OutputAssembly $source
        $hash = (Get-FileHash -LiteralPath $source).Hash
        if ($case -eq 'InvalidHash') { $hash = 'bad' }
        $failure = $null
        try { & $script -ProcessId 2147483647 -Source $source -Target $target -ExpectedHash $hash }
        catch { $failure = $_.Exception.Message }
        if ($case -eq 'Success') {
            if ($failure -or (Get-FileHash -LiteralPath $target).Hash -ne $hash) { throw "Failed to install. $failure" }
        } else {
            if ((Get-FileHash -LiteralPath $target).Hash -ne $previousHash) { throw 'Previous application lost' }
            if ($case -eq 'Rollback' -and $failure -notlike '*closed during startup*') { throw "Rollback failed. $failure" }
            if ($case -eq 'InvalidHash' -and $failure -notlike '*Unexpected application hash*') { throw "Hash check failed. $failure" }
        }
        if (Test-Path -LiteralPath $work) { throw 'Installer temporary files remain' }
        Write-Output "OK $case"
    }
} finally {
    Start-Sleep -Milliseconds 900
    $resolved = (Resolve-Path -LiteralPath $root).ProviderPath
    $parent = (Resolve-Path -LiteralPath ([IO.Path]::GetTempPath())).ProviderPath.TrimEnd('\')
    if ((Split-Path -Parent $resolved) -eq $parent -and (Split-Path -Leaf $resolved) -match '^ZapretControl-installer-test-[a-f0-9]{32}$') {
        Remove-Item -LiteralPath $resolved -Recurse -Force
    }
}
