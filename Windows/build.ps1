param(
    [string]$Configuration = 'Release'
)
$ErrorActionPreference = 'Stop'
$projectRoot = Split-Path -Parent $MyInvocation.MyCommand.Path
$project = Join-Path $projectRoot 'ZapretControl.csproj'
$publish = Join-Path $projectRoot 'ZapretControl'
$stage = Join-Path $projectRoot ('obj\package-' + [Guid]::NewGuid().ToString('N'))
$archive = Join-Path $projectRoot 'ZapretControl-win-x64.zip'

try {
    & dotnet publish $project -c $Configuration -r win-x64 --self-contained true `
        -p:PublishSingleFile=true -p:IncludeNativeLibrariesForSelfExtract=true `
        -p:DebugType=None -p:DebugSymbols=false -p:UseSharedCompilation=false -o $stage
    if ($LASTEXITCODE -ne 0) { throw 'dotnet publish failed for win-x64' }

    # Never package a directory in which a user may have run the app.
    $files = @((Join-Path $stage 'ZapretControl.exe'), (Join-Path $stage 'engine'), (Join-Path $stage 'Assets'))
    Compress-Archive -LiteralPath $files -DestinationPath $archive -CompressionLevel Optimal -Force
    Get-FileHash -LiteralPath $archive -Algorithm SHA256 | Format-List
    New-Item -ItemType Directory -Path $publish -Force | Out-Null
    Copy-Item -LiteralPath $files -Destination $publish -Recurse -Force
}
finally {
    $objRoot = [IO.Path]::GetFullPath((Join-Path $projectRoot 'obj')) + '\'
    if ([IO.Path]::GetFullPath($stage).StartsWith($objRoot, [StringComparison]::OrdinalIgnoreCase) -and (Test-Path -LiteralPath $stage)) {
        Remove-Item -LiteralPath $stage -Recurse -Force
    }
}
