using System.IO;
using System.IO.Compression;
using System.Net.Http;
using System.Text.Json;
using ZapretControl.Models;

namespace ZapretControl.Services;

public interface IEngineRuntime
{
    Task VerifyAsync(StrategyService engine, StrategyInfo strategy, AppSettings settings);
    Task StopAsync();
    Task StartAsync(StrategyInfo strategy, AppSettings settings);
}

public sealed class UpdateService
{
    private const string ApiUrl = "https://api.github.com/repos/Flowseal/zapret-discord-youtube/releases/latest";
    private readonly HttpClient _client;

    public UpdateService(HttpClient? client = null) => _client = client ?? ReleaseClient.Shared;

    public async Task<ReleaseInfo> CheckAsync(CancellationToken cancellationToken = default)
    {
        using var document = await ReleaseClient.ReadAsync(_client, ApiUrl, cancellationToken);
        var root = document.RootElement;
        var version = root.GetProperty("tag_name").GetString()?.TrimStart('v') ?? throw new InvalidDataException("GitHub не вернул версию релиза.");
        if (!Version.TryParse(version, out _)) throw new InvalidDataException("Некорректный номер версии релиза.");
        var archives = root.GetProperty("assets").EnumerateArray().Where(x =>
            x.GetProperty("name").GetString()?.EndsWith(".zip", StringComparison.OrdinalIgnoreCase) == true).ToArray();
        var asset = archives.Length == 1 ? archives[0] : archives.FirstOrDefault(x =>
            string.Equals(x.GetProperty("name").GetString(), $"zapret-discord-youtube-{version}.zip", StringComparison.OrdinalIgnoreCase));
        if (asset.ValueKind == JsonValueKind.Undefined) throw new InvalidDataException("В релизе нет ZIP-архива.");
        var digest = ReleaseClient.Digest(asset);

        return new ReleaseInfo
        {
            Version = version,
            Notes = root.TryGetProperty("body", out var body) ? body.GetString() ?? "" : "",
            PageUrl = root.GetProperty("html_url").GetString() ?? "https://github.com/Flowseal/zapret-discord-youtube/releases/latest",
            DownloadUrl = asset.GetProperty("browser_download_url").GetString() ?? throw new InvalidDataException("Не найдена ссылка на архив."),
            Sha256 = digest,
            Size = asset.GetProperty("size").GetInt64(),
            PublishedAt = root.GetProperty("published_at").GetDateTime()
        };
    }

    public static bool IsNewer(string candidate, string current)
    {
        if (!Version.TryParse(candidate, out var next)) return false;
        return Version.TryParse(current, out var installed) ? next > installed :
            current is "неизвестно" or "не установлен" or "—" or "";
    }

    public async Task InstallAsync(ReleaseInfo release, string enginePath, IProgress<double>? progress = null,
        CancellationToken cancellationToken = default, AppSettings? settings = null, IEngineRuntime? runtime = null)
    {
        var updatesRoot = Path.Combine(AppContext.BaseDirectory, ".updates");
        var work = Path.Combine(updatesRoot, Guid.NewGuid().ToString("N"));
        var zipPath = Path.Combine(work, "release.zip");
        var extractPath = Path.Combine(work, "extracted");
        var newEngine = enginePath + ".new-" + Guid.NewGuid().ToString("N");
        var backupEngine = enginePath + ".backup-" + Guid.NewGuid().ToString("N");
        Directory.CreateDirectory(work);
        try
        {
            await ReleaseClient.DownloadAsync(_client, release, zipPath, progress, cancellationToken);
            Directory.CreateDirectory(extractPath);
            using (var archive = ZipFile.OpenRead(zipPath))
            {
                var root = Path.GetFullPath(extractPath) + Path.DirectorySeparatorChar;
                foreach (var entry in archive.Entries)
                {
                    var destination = Path.GetFullPath(Path.Combine(extractPath, entry.FullName));
                    if (!destination.StartsWith(root, StringComparison.OrdinalIgnoreCase))
                        throw new InvalidDataException("Архив содержит небезопасный путь.");
                    if (string.IsNullOrEmpty(entry.Name)) Directory.CreateDirectory(destination);
                    else
                    {
                        Directory.CreateDirectory(Path.GetDirectoryName(destination)!);
                        entry.ExtractToFile(destination, true);
                    }
                }
            }

            var sourceEngine = FindEngineRoot(extractPath);
            CopyDirectory(sourceEngine, newEngine);
            PreserveUserFiles(enginePath, newEngine);
            var staged = new StrategyService(newEngine);
            staged.ValidateFiles();
            if (staged.GetCoreVersion() != release.Version)
                throw new InvalidDataException("Версия ядра в архиве не совпадает с версией релиза.");
            settings ??= new AppSettings();
            staged.ApplySettings(settings);
            if (staged.NeedsRepair()) throw new InvalidDataException("Архив содержит неполный комплект файлов ядра.");
            var strategies = staged.LoadStrategies();
            if (strategies.Count == 0) throw new InvalidDataException("В архиве отсутствуют стратегии.");
            foreach (var strategy in strategies) staged.BuildArguments(strategy, settings);
            var selected = SelectStrategy(strategies, settings.SelectedStrategy)!;
            var oldStrategy = SelectStrategy(new StrategyService(enginePath).LoadStrategies(), settings.SelectedStrategy);
            if (runtime != null) await runtime.VerifyAsync(staged, selected, settings);
            cancellationToken.ThrowIfCancellationRequested();
            progress?.Report(94);

            // Until this point even a failed download or unsupported BAT leaves the running service alone.
            if (runtime != null) await runtime.StopAsync();
            var swapped = false;
            try
            {
                if (Directory.Exists(enginePath)) Directory.Move(enginePath, backupEngine);
                Directory.Move(newEngine, enginePath);
                swapped = true;
                if (runtime != null) await runtime.StartAsync(selected, settings);
            }
            catch (Exception installError)
            {
                try
                {
                    if (swapped)
                    {
                        if (runtime != null) await runtime.StopAsync();
                        Directory.Move(enginePath, newEngine);
                    }
                    if (Directory.Exists(backupEngine)) Directory.Move(backupEngine, enginePath);
                    if (runtime != null && oldStrategy != null) await runtime.StartAsync(oldStrategy, settings);
                }
                catch (Exception rollbackError)
                {
                    var location = Directory.Exists(backupEngine) ? backupEngine : enginePath;
                    throw new InvalidOperationException($"Обновление не удалось. {installError.Message}\nОшибка восстановления. {rollbackError.Message}\nПрежняя версия: {location}", installError);
                }
                throw new InvalidOperationException($"Изменения отменены. {installError.Message}", installError);
            }
            try { if (Directory.Exists(backupEngine)) Directory.Delete(backupEngine, true); } catch { }
            progress?.Report(100);
        }
        finally
        {
            try { if (Directory.Exists(newEngine)) Directory.Delete(newEngine, true); } catch { }
            try { if (Directory.Exists(work)) Directory.Delete(work, true); } catch { }
            try { if (Directory.Exists(updatesRoot) && !Directory.EnumerateFileSystemEntries(updatesRoot).Any()) Directory.Delete(updatesRoot); } catch { }
        }
    }

    private static StrategyInfo? SelectStrategy(List<StrategyInfo> strategies, string file) =>
        strategies.FirstOrDefault(x => x.FileName.Equals(file, StringComparison.OrdinalIgnoreCase)) ?? strategies.FirstOrDefault();

    private static string FindEngineRoot(string extractPath)
    {
        static bool HasEngine(string path) => File.Exists(new StrategyService(path).WinwsPath);
        if (HasEngine(extractPath)) return extractPath;
        return Directory.EnumerateDirectories(extractPath, "*", SearchOption.AllDirectories)
            .FirstOrDefault(HasEngine)
            ?? throw new InvalidDataException("В архиве нет bin\\winws.exe или bin\\winws2.exe.");
    }

    private static void PreserveUserFiles(string oldEngine, string newEngine)
    {
        var license = Path.Combine(oldEngine, "LICENSE.txt");
        var newLicense = Path.Combine(newEngine, "LICENSE.txt");
        if (File.Exists(license) && !File.Exists(newLicense)) File.Copy(license, newLicense);
        var lists = Path.Combine(oldEngine, "lists");
        if (!Directory.Exists(lists)) return;
        var destination = Path.Combine(newEngine, "lists");
        Directory.CreateDirectory(destination);
        foreach (var file in Directory.EnumerateFiles(lists, "*-user.txt"))
            File.Copy(file, Path.Combine(destination, Path.GetFileName(file)), true);
        var ipset = Path.Combine(lists, "ipset-all.txt");
        if (File.Exists(ipset) && new StrategyService(oldEngine).GetIpSetMode() == "loaded")
        {
            File.Copy(ipset, Path.Combine(destination, "ipset-all.txt"), true);
        }
    }

    private static void CopyDirectory(string source, string destination)
    {
        Directory.CreateDirectory(destination);
        foreach (var file in Directory.EnumerateFiles(source)) File.Copy(file, Path.Combine(destination, Path.GetFileName(file)), true);
        foreach (var directory in Directory.EnumerateDirectories(source)) CopyDirectory(directory, Path.Combine(destination, Path.GetFileName(directory)));
    }
}
