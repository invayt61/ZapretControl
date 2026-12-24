using System.IO;
using System.Net.Http;
using System.Text.Json;
using ZapretControl.Models;

namespace ZapretControl.Services;

public sealed class TelegramProxyUpdateService
{
    private const string UpstreamApiUrl = "https://api.github.com/repos/Flowseal/tg-ws-proxy/releases/latest";
    private const string IntegratedRepository = "invayt61/ZapretControl";
    private readonly HttpClient _client;
    private readonly TelegramProxyService _proxy;

    public TelegramProxyUpdateService(TelegramProxyService proxy, HttpClient? client = null)
    {
        _client = client ?? ReleaseClient.Shared;
        _proxy = proxy;
    }

    public async Task<ReleaseInfo> CheckAsync(CancellationToken cancellationToken = default)
    {
        using var upstream = await ReleaseClient.ReadAsync(_client, UpstreamApiUrl, cancellationToken);
        var upstreamRoot = upstream.RootElement;
        var version = upstreamRoot.GetProperty("tag_name").GetString()?.TrimStart('v') ?? throw new InvalidDataException("GitHub не вернул версию Telegram-прокси.");
        if (!Version.TryParse(version, out _)) throw new InvalidDataException("Некорректный номер версии релиза.");
        var releaseTag = "tg-ws-proxy-v" + version;
        using var integrated = await ReleaseClient.ReadAsync(_client,
            $"https://api.github.com/repos/{IntegratedRepository}/releases/tags/{releaseTag}",
            cancellationToken, $"Интегрированная сборка {version} ещё не опубликована. Попробуйте позже.");
        var asset = integrated.RootElement.GetProperty("assets").EnumerateArray().FirstOrDefault(x =>
            x.GetProperty("name").GetString()?.Equals("TgWsProxy.exe", StringComparison.OrdinalIgnoreCase) == true);
        if (asset.ValueKind == JsonValueKind.Undefined) throw new InvalidDataException("В релизе нет интегрированного движка TgWsProxy.exe.");
        var digest = ReleaseClient.Digest(asset);

        return new ReleaseInfo
        {
            Version = version,
            Notes = upstreamRoot.TryGetProperty("body", out var body) ? body.GetString() ?? "" : "",
            PageUrl = upstreamRoot.GetProperty("html_url").GetString() ?? "https://github.com/Flowseal/tg-ws-proxy/releases/latest",
            DownloadUrl = asset.GetProperty("browser_download_url").GetString() ?? throw new InvalidDataException("Не найдена ссылка на Telegram-прокси."),
            Sha256 = digest,
            Size = asset.GetProperty("size").GetInt64(),
            PublishedAt = upstreamRoot.GetProperty("published_at").GetDateTime()
        };
    }

    public async Task InstallAsync(ReleaseInfo release, IProgress<double>? progress = null, CancellationToken cancellationToken = default,
        AppSettings? restartSettings = null)
    {
        if (_proxy.IsRunning && restartSettings == null) throw new InvalidOperationException("Перед обновлением остановите Telegram-прокси.");
        Directory.CreateDirectory(_proxy.RootPath);
        var suffix = Guid.NewGuid().ToString("N");
        var download = Path.Combine(_proxy.RootPath, ".download-" + suffix + ".tmp");
        var backupExecutable = _proxy.ExecutablePath + ".backup-" + suffix;
        try
        {
            await ReleaseClient.DownloadAsync(_client, release, download, progress, cancellationToken);
            progress?.Report(95);

            var oldVersion = File.Exists(_proxy.VersionPath) ? File.ReadAllBytes(_proxy.VersionPath) : null;
            var oldMarker = File.Exists(_proxy.IntegratedMarkerPath) ? File.ReadAllBytes(_proxy.IntegratedMarkerPath) : null;
            if (restartSettings != null) await _proxy.StopAsync();
            if (_proxy.IsRunning) throw new InvalidOperationException("Прокси не остановился. Обновление отменено.");
            var replaced = false;
            try
            {
                if (File.Exists(_proxy.ExecutablePath)) File.Replace(download, _proxy.ExecutablePath, backupExecutable);
                else File.Move(download, _proxy.ExecutablePath);
                replaced = true;
                File.WriteAllText(_proxy.VersionPath, release.Version + Environment.NewLine);
                File.WriteAllText(_proxy.IntegratedMarkerPath, release.Version + Environment.NewLine);
                if (restartSettings != null) await _proxy.StartAsync(restartSettings);
            }
            catch (Exception installError)
            {
                try
                {
                    if (replaced)
                    {
                        if (_proxy.IsRunning) await _proxy.StopAsync();
                        if (File.Exists(backupExecutable)) File.Move(backupExecutable, _proxy.ExecutablePath, true);
                        else File.Delete(_proxy.ExecutablePath);
                        RestoreFile(_proxy.VersionPath, oldVersion);
                        RestoreFile(_proxy.IntegratedMarkerPath, oldMarker);
                    }
                    if (restartSettings != null && _proxy.IsIntegrated) await _proxy.StartAsync(restartSettings);
                }
                catch (Exception rollbackError)
                {
                    throw new InvalidOperationException($"Обновление прокси не удалось. {installError.Message}\nОшибка восстановления. {rollbackError.Message}", installError);
                }
                throw;
            }
            try { if (File.Exists(backupExecutable)) File.Delete(backupExecutable); } catch { }
            progress?.Report(100);
        }
        finally
        {
            try { if (File.Exists(download)) File.Delete(download); } catch { }
        }
    }

    private static void RestoreFile(string path, byte[]? content)
    {
        if (content == null) File.Delete(path);
        else File.WriteAllBytes(path, content);
    }
}
