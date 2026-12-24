using System.Diagnostics;
using System.IO;
using System.IO.Compression;
using System.Net.Http;
using System.Security.Cryptography;
using System.Text.Json;
using ZapretControl.Models;

namespace ZapretControl.Services;

public sealed class AppUpdateService
{
    private const string ApiUrl = "https://api.github.com/repos/invayt61/ZapretControl/releases?per_page=100";
    private readonly HttpClient _client;

    public AppUpdateService(HttpClient? client = null) => _client = client ?? ReleaseClient.Shared;

    public sealed record PreparedUpdate(string WorkDirectory, string ExecutablePath, string ExecutableHash);

    public async Task<ReleaseInfo> CheckAsync(CancellationToken cancellationToken = default)
    {
        using var document = await ReleaseClient.ReadAsync(_client, ApiUrl, cancellationToken);
        return SelectAppRelease(document.RootElement);
    }

    public static ReleaseInfo SelectAppRelease(JsonElement releases)
    {
        // The repository also publishes the standalone Telegram engine.
        var root = releases.EnumerateArray()
            .Where(item => !item.GetProperty("draft").GetBoolean() && !item.GetProperty("prerelease").GetBoolean())
            .Where(item => Version.TryParse(item.GetProperty("tag_name").GetString()?.TrimStart('v'), out _))
            .OrderByDescending(item => Version.Parse(item.GetProperty("tag_name").GetString()!.TrimStart('v')))
            .FirstOrDefault();
        if (root.ValueKind == JsonValueKind.Undefined)
            throw new InvalidDataException("На GitHub не найден стабильный релиз Zapret Control.");
        var version = root.GetProperty("tag_name").GetString()!.TrimStart('v');
        var asset = root.GetProperty("assets").EnumerateArray().FirstOrDefault(x =>
            x.GetProperty("name").GetString()?.Equals("ZapretControl-win-x64.zip", StringComparison.OrdinalIgnoreCase) == true);
        if (asset.ValueKind == JsonValueKind.Undefined) throw new InvalidDataException("В релизе нет ZapretControl-win-x64.zip.");
        var digest = ReleaseClient.Digest(asset);
        return new ReleaseInfo
        {
            Version = version,
            Notes = root.TryGetProperty("body", out var body) ? body.GetString() ?? "" : "",
            PageUrl = root.GetProperty("html_url").GetString() ?? "https://github.com/invayt61/ZapretControl/releases/latest",
            DownloadUrl = asset.GetProperty("browser_download_url").GetString() ?? throw new InvalidDataException("Не найдена ссылка на приложение."),
            Sha256 = digest,
            Size = asset.GetProperty("size").GetInt64(),
            PublishedAt = root.GetProperty("published_at").GetDateTime()
        };
    }

    public async Task<PreparedUpdate> PrepareAsync(ReleaseInfo release, IProgress<double>? progress = null, CancellationToken cancellationToken = default)
    {
        var work = Path.Combine(Path.GetTempPath(), "ZapretControl-app-update-" + Guid.NewGuid().ToString("N"));
        Directory.CreateDirectory(work);
        var zipPath = Path.Combine(work, "release.zip");
        var executablePath = Path.Combine(work, "ZapretControl.exe");
        try
        {
            await ReleaseClient.DownloadAsync(_client, release, zipPath, progress, cancellationToken);
            progress?.Report(95);
            using (var archive = ZipFile.OpenRead(zipPath))
            {
                var entry = archive.Entries.FirstOrDefault(x => x.FullName.Equals("ZapretControl.exe", StringComparison.OrdinalIgnoreCase))
                    ?? throw new InvalidDataException("В архиве не найден ZapretControl.exe.");
                entry.ExtractToFile(executablePath, true);
            }
            var fileVersion = FileVersionInfo.GetVersionInfo(executablePath);
            using (var executable = File.OpenRead(executablePath))
            {
                if (executable.ReadByte() != 'M' || executable.ReadByte() != 'Z') throw new InvalidDataException("Обновление не содержит исполняемый файл Windows.");
            }
            if (!Version.TryParse(release.Version, out var expected) ||
                expected.Major != fileVersion.FileMajorPart || expected.Minor != fileVersion.FileMinorPart ||
                Math.Max(0, expected.Build) != fileVersion.FileBuildPart || Math.Max(0, expected.Revision) != fileVersion.FilePrivatePart)
                throw new InvalidDataException("Версия ZapretControl.exe не совпадает с номером релиза.");
            using var source = File.OpenRead(executablePath);
            using var sha = SHA256.Create();
            var hash = Convert.ToHexString(sha.ComputeHash(source));
            progress?.Report(100);
            return new PreparedUpdate(work, executablePath, hash);
        }
        catch
        {
            try { Directory.Delete(work, true); } catch { }
            throw;
        }
    }

    public void StartUpdater(PreparedUpdate update)
    {
        var target = Environment.ProcessPath ?? throw new InvalidOperationException("Не удалось определить путь приложения.");
        if (!Path.GetFileName(target).Equals("ZapretControl.exe", StringComparison.OrdinalIgnoreCase))
            throw new InvalidOperationException("Обновление доступно только для установленного ZapretControl.exe.");
        var script = Path.Combine(update.WorkDirectory, "install.ps1");
        using (var resource = typeof(AppUpdateService).Assembly.GetManifestResourceStream("ZapretControl.Services.InstallUpdate.ps1")
                              ?? throw new InvalidOperationException("Не найден установщик обновлений."))
        using (var output = new FileStream(script, FileMode.CreateNew, FileAccess.Write, FileShare.None))
            resource.CopyTo(output);
        var startInfo = new ProcessStartInfo
        {
            FileName = Path.Combine(Environment.SystemDirectory, @"WindowsPowerShell\v1.0\powershell.exe"),
            UseShellExecute = false,
            CreateNoWindow = true
        };
        startInfo.ArgumentList.Add("-NoProfile");
        startInfo.ArgumentList.Add("-ExecutionPolicy");
        startInfo.ArgumentList.Add("RemoteSigned");
        startInfo.ArgumentList.Add("-WindowStyle");
        startInfo.ArgumentList.Add("Hidden");
        startInfo.ArgumentList.Add("-File");
        startInfo.ArgumentList.Add(script);
        startInfo.ArgumentList.Add("-ProcessId");
        startInfo.ArgumentList.Add(Environment.ProcessId.ToString());
        startInfo.ArgumentList.Add("-Source");
        startInfo.ArgumentList.Add(update.ExecutablePath);
        startInfo.ArgumentList.Add("-Target");
        startInfo.ArgumentList.Add(target);
        startInfo.ArgumentList.Add("-ExpectedHash");
        startInfo.ArgumentList.Add(update.ExecutableHash);
        using var updater = Process.Start(startInfo) ?? throw new InvalidOperationException("Не удалось запустить установщик.");
        if (updater.WaitForExit(350)) throw new InvalidOperationException("Windows не запустила скрипт установки. Проверьте политику PowerShell.");
    }
}
