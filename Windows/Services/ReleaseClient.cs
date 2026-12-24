using System.IO;
using System.Net;
using System.Net.Http;
using System.Security.Cryptography;
using System.Text.Json;
using ZapretControl.Models;

namespace ZapretControl.Services;

internal static class ReleaseClient
{
    public static HttpClient Shared { get; } = CreateClient();

    private static HttpClient CreateClient()
    {
        var client = new HttpClient { Timeout = TimeSpan.FromSeconds(25) };
        client.DefaultRequestHeaders.UserAgent.ParseAdd($"ZapretControl/{typeof(ReleaseClient).Assembly.GetName().Version}");
        client.DefaultRequestHeaders.CacheControl = new System.Net.Http.Headers.CacheControlHeaderValue { NoCache = true };
        return client;
    }

    public static async Task<JsonDocument> ReadAsync(HttpClient client, string url, CancellationToken token, string? missing = null)
    {
        using var response = await client.GetAsync(url, token);
        if (response.StatusCode == HttpStatusCode.NotFound && missing != null) throw new InvalidDataException(missing);
        if (response.StatusCode == HttpStatusCode.TooManyRequests ||
            response.StatusCode == HttpStatusCode.Forbidden &&
            response.Headers.TryGetValues("X-RateLimit-Remaining", out var remaining) && remaining.Contains("0"))
            throw new InvalidDataException("Исчерпан лимит запросов GitHub. Повторите проверку позже.");
        response.EnsureSuccessStatusCode();
        await using var stream = await response.Content.ReadAsStreamAsync(token);
        return await JsonDocument.ParseAsync(stream, cancellationToken: token);
    }

    public static string Digest(JsonElement asset)
    {
        var digest = asset.TryGetProperty("digest", out var value) ? value.GetString() : null;
        if (digest is not { Length: 71 } || !digest.StartsWith("sha256:", StringComparison.OrdinalIgnoreCase)
            || !digest[7..].All(Uri.IsHexDigit))
            throw new InvalidDataException("GitHub не предоставил корректный SHA-256. Обновление отменено.");
        return digest[7..];
    }

    public static async Task DownloadAsync(HttpClient client, ReleaseInfo release, string destination,
        IProgress<double>? progress, CancellationToken cancellationToken)
    {
        progress?.Report(1);
        using var response = await client.GetAsync(release.DownloadUrl, HttpCompletionOption.ResponseHeadersRead, cancellationToken);
        response.EnsureSuccessStatusCode();
        await using var source = await response.Content.ReadAsStreamAsync(cancellationToken);
        await using var target = File.Create(destination);
        using var hash = IncrementalHash.CreateHash(HashAlgorithmName.SHA256);
        using var timeout = CancellationTokenSource.CreateLinkedTokenSource(cancellationToken);
        var buffer = new byte[81920];
        long total = 0;
        while (true)
        {
            // ResponseHeadersRead only bounds the wait for headers. Bound stalled bodies too.
            timeout.CancelAfter(TimeSpan.FromSeconds(45));
            int read;
            try { read = await source.ReadAsync(buffer.AsMemory(), timeout.Token); }
            catch (OperationCanceledException) when (!cancellationToken.IsCancellationRequested)
            {
                throw new TimeoutException("Загрузка прервалась. GitHub не передавал данные 45 секунд.");
            }
            if (read == 0) break;
            total += read;
            if (release.Size > 0 && total > release.Size) throw new InvalidDataException("Размер файла превышает размер релиза.");
            hash.AppendData(buffer, 0, read);
            await target.WriteAsync(buffer.AsMemory(0, read), cancellationToken);
            if (release.Size > 0) progress?.Report(Math.Min(85, total * 85.0 / release.Size));
        }
        if (release.Size > 0 && total != release.Size) throw new InvalidDataException("Файл загружен не полностью.");
        if (!Convert.ToHexString(hash.GetHashAndReset()).Equals(release.Sha256, StringComparison.OrdinalIgnoreCase))
            throw new InvalidDataException("SHA-256 не совпадает. Установленные файлы не изменены.");
        progress?.Report(88);
    }
}
