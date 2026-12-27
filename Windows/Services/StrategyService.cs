using System.Diagnostics;
using System.IO;
using System.Net.Http;
using System.Text;
using System.Text.RegularExpressions;
using ZapretControl.Models;

namespace ZapretControl.Services;

public sealed class StrategyService
{
    public const string DisabledIpSetMarker = "203.0.113.113/32";
    public string EnginePath { get; }
    public string BinPath => Path.Combine(EnginePath, "bin");
    public string ListsPath => Path.Combine(EnginePath, "lists");
    public bool UsesZapret2 => File.Exists(Path.Combine(BinPath, "winws2.exe"))
        || (!File.Exists(Path.Combine(BinPath, "winws.exe")) && Directory.Exists(Path.Combine(EnginePath, "lua")));
    public string WinwsName => UsesZapret2 ? "winws2.exe" : "winws.exe";
    public string WinwsPath => Path.Combine(BinPath, WinwsName);
    private string ServicePath => Path.Combine(EnginePath, "service.bat");
    private string YoutubeWsPath => Path.Combine(EnginePath, "utils", "youtube_ws.enabled");

    public StrategyService(string? enginePath = null)
    {
        EnginePath = Path.GetFullPath(enginePath ?? Path.Combine(AppContext.BaseDirectory, "engine"));
    }

    public List<StrategyInfo> LoadStrategies()
    {
        if (!Directory.Exists(EnginePath)) return new List<StrategyInfo>();
        return Directory.GetFiles(EnginePath, "general*.bat")
            .Select(path => new StrategyInfo
            {
                FileName = Path.GetFileName(path),
                Name = Path.GetFileNameWithoutExtension(path),
                Description = Describe(Path.GetFileNameWithoutExtension(path))
            })
            .OrderBy(x => x.IsRecommended ? 0 : 1)
            .ThenBy(x => x.Name, new NaturalStringComparer())
            .ToList();
    }

    public string GetCoreVersion()
    {
        try
        {
            var version = Regex.Match(File.ReadAllText(ServicePath), @"LOCAL_VERSION=([^""\s]+)", RegexOptions.IgnoreCase);
            return version.Success ? version.Groups[1].Value.TrimStart('v') : "неизвестно";
        }
        catch { return "неизвестно"; }
    }

    public string BuildArguments(StrategyInfo strategy, AppSettings settings)
    {
        var file = Path.Combine(EnginePath, strategy.FileName);
        // Join only continued lines. Later BAT commands must never become engine arguments.
        var text = Regex.Replace(File.ReadAllText(file), @"\^[ \t]*(?:\r?\n[ \t]*)+", " ");
        var command = Regex.Match(text, @"(?im)^[ \t]*start[ \t]+[^\r\n]*?%BIN%(winws2?\.exe)""?[ \t]+(--[^\r\n]+)");
        if (!command.Success || !command.Groups[1].Value.Equals(WinwsName, StringComparison.OrdinalIgnoreCase))
            throw new InvalidDataException($"В {strategy.FileName} не найдена команда для {WinwsName}. Проверьте версию ядра.");

        var v2 = UsesZapret2;
        var arguments = command.Groups[2].Value.Trim().Replace("^!", "!");
        if (arguments.EndsWith('^')) throw new InvalidDataException($"Обрыв команды в {strategy.FileName}.");
        if (arguments.Contains("%YoutubeWS", StringComparison.OrdinalIgnoreCase))
        {
            var (options, profile) = ReadYoutubeWs(settings.YoutubeWsMode);
            arguments = arguments.Replace("%YoutubeWSOptions%", options, StringComparison.OrdinalIgnoreCase)
                .Replace("%YoutubeWSProfile%", profile, StringComparison.OrdinalIgnoreCase);
        }

        // Like service.bat, resolve v2 paths from bin even when SCM starts in System32.
        arguments = arguments
            .Replace("%BIN%", v2 ? @".\" : BinPath + "\\", StringComparison.OrdinalIgnoreCase)
            .Replace("%LISTS%", v2 ? @"..\lists\" : ListsPath + "\\", StringComparison.OrdinalIgnoreCase)
            .Replace("%LUA%", @"..\lua\", StringComparison.OrdinalIgnoreCase)
            .Replace("%GameFilterTCP%", GamePorts(settings, true), StringComparison.OrdinalIgnoreCase)
            .Replace("%GameFilterUDP%", GamePorts(settings, false), StringComparison.OrdinalIgnoreCase)
            .Replace("%~dp0", v2 ? @"..\" : EnginePath + "\\", StringComparison.OrdinalIgnoreCase);
        var unknown = Regex.Match(arguments, @"%[A-Za-z_][A-Za-z_0-9]*%");
        if (unknown.Success) throw new InvalidDataException($"В {strategy.FileName} неизвестная переменная {unknown.Value}.");
        return v2 ? "--chdir " + arguments : arguments;
    }

    public string GetYoutubeWsMode(string fallback)
    {
        if (!File.Exists(YoutubeWsPath)) return fallback;
        var mode = Regex.Match(File.ReadAllText(YoutubeWsPath), @"(?im)^mode=([\w-]+)\s*$").Groups[1].Value.ToLowerInvariant();
        return mode is "ws-fake" or "ws-disorder" or "ws-disorder2" ? mode : "disabled";
    }

    private (string Options, string Profile) ReadYoutubeWs(string mode)
    {
        if (mode == "disabled") return ("", "");
        // Read the release's own templates as data. Do not execute service.bat.
        var service = File.ReadAllText(ServicePath);
        var selected = Regex.Match(service, @"(?im)^call :youtube_ws_mode " + Regex.Escape(mode)
            + @" ""([^""\r\n]+)""(?: ""([^""\r\n]+)"")?[ \t]*\r?$");
        var options = Regex.Match(service, @"(?im)^set ""YoutubeWSOptions=(--[^\r\n]+)""\r?$");
        var profile = Regex.Match(service, @"(?im)^set ""YoutubeWSProfile=(--[^\r\n]+)""\r?$");
        if (!selected.Success || !options.Success || !profile.Success)
            throw new InvalidDataException($"Не удалось прочитать режим YouTube WS «{mode}» из service.bat.");
        return ((options.Groups[1].Value + " " + selected.Groups[2].Value).TrimEnd(),
            profile.Groups[1].Value.Replace("%YoutubeWSActions%", selected.Groups[1].Value, StringComparison.OrdinalIgnoreCase));
    }

    public void ValidateFiles()
    {
        var files = new List<string> { WinwsPath, Path.Combine(BinPath, "WinDivert64.sys"),
            Path.Combine(BinPath, "WinDivert.dll"), Path.Combine(BinPath, "cygwin1.dll"), ServicePath };
        files.AddRange(new[] { "list-general.txt", "list-google.txt", "list-exclude.txt", "ipset-exclude.txt" }
            .Select(name => Path.Combine(ListsPath, name)));
        if (UsesZapret2) files.AddRange(new[] { "blobs.lua", "zapret-lib.lua", "zapret-antidpi.lua" }
            .Select(name => Path.Combine(EnginePath, "lua", name)));
        foreach (var path in files)
            if (!File.Exists(path) || new FileInfo(path).Length == 0)
                throw new InvalidDataException($"Файл {Path.GetFileName(path)} отсутствует или пуст. Переустановите ядро.");
    }

    public bool NeedsRepair()
    {
        try { ValidateFiles(); }
        catch (InvalidDataException) { return true; }
        return !File.Exists(Path.Combine(EnginePath, "general.bat"))
            || !File.Exists(Path.Combine(ListsPath, "ipset-all.txt"));
    }

    public async Task<string> VerifyStrategyAsync(StrategyInfo strategy, AppSettings settings)
    {
        ValidateFiles();
        var arguments = BuildArguments(strategy, settings);
        var result = await DryRunAsync(arguments, settings.AutoStart);
        // A transient DLL initialization failure occurs before winws can parse any arguments.
        if (result.ExitCode == unchecked((int)0xC0000142))
        {
            await Task.Delay(750);
            result = await DryRunAsync(arguments, settings.AutoStart);
        }
        if (!result.Success)
            throw new InvalidDataException($"{WinwsName} не смог проверить {strategy.Name} (код 0x{result.ExitCode:X8}).\n{result.Output}");
        return arguments;
    }

    // winws2 checks the active filter mutex before it honours --dry-run.
    // Only the probe may share the old filter. Never pass these flags to the service.
    internal string VerificationArguments(string arguments) =>
        (UsesZapret2 ? "--dry-run --wf-dup-check=0 " : "--dry-run ") + arguments;

    private async Task<ProcessResult> DryRunAsync(string arguments, bool service)
    {
        using var process = Process.Start(new ProcessStartInfo
        {
            FileName = WinwsPath,
            WorkingDirectory = service ? Environment.SystemDirectory : BinPath,
            Arguments = VerificationArguments(arguments),
            StandardOutputEncoding = Encoding.UTF8,
            StandardErrorEncoding = Encoding.UTF8,
            CreateNoWindow = true,
            UseShellExecute = false,
            RedirectStandardOutput = true,
            RedirectStandardError = true
        }) ?? throw new InvalidOperationException($"Не удалось запустить {WinwsName} для проверки.");
        var output = process.StandardOutput.ReadToEndAsync();
        var error = process.StandardError.ReadToEndAsync();
        using var timeout = new CancellationTokenSource(TimeSpan.FromSeconds(15));
        try { await process.WaitForExitAsync(timeout.Token); }
        catch (OperationCanceledException)
        {
            if (!process.HasExited) process.Kill();
            throw new TimeoutException("Ядро не завершило проверку за 15 секунд.");
        }
        var details = (await output + Environment.NewLine + await error).Trim();
        return new ProcessResult(process.ExitCode, details);
    }

    public void EnsureUserLists()
    {
        Directory.CreateDirectory(ListsPath);
        Directory.CreateDirectory(Path.Combine(EnginePath, "utils"));
        EnsureFile("list-general-user.txt", "# Домены для обхода, по одному на строку\n# Не оставляйте этот файл пустым\ndomain.example.abc\n");
        EnsureFile("list-exclude-user.txt", "# Домены, которые не нужно обрабатывать\ndomain.example.abc\n");
        EnsureFile("ipset-exclude-user.txt", "# IP и подсети, которые не нужно обрабатывать\n203.0.113.113/32\n");
    }

    private void EnsureFile(string name, string content)
    {
        var path = Path.Combine(ListsPath, name);
        if (!File.Exists(path)) File.WriteAllText(path, content, new UTF8Encoding(false));
    }

    public void ApplySettings(AppSettings settings)
    {
        ValidatePortRange(settings.GameTcpPorts);
        ValidatePortRange(settings.GameUdpPorts);
        if (settings.GameFilter is not ("disabled" or "all" or "tcp" or "udp")) throw new InvalidDataException("Выберите игровой фильтр.");
        if (settings.IpSetMode is not ("loaded" or "none" or "any")) throw new InvalidDataException("Выберите режим IPSet.");
        EnsureUserLists();
        if (UsesZapret2)
        {
            if (settings.YoutubeWsMode is not ("disabled" or "ws-fake" or "ws-disorder" or "ws-disorder2"))
                throw new InvalidDataException("Выберите режим YouTube WS.");
            File.WriteAllText(YoutubeWsPath, $"mode={settings.YoutubeWsMode}{Environment.NewLine}");
        }
        var flag = Path.Combine(EnginePath, "utils", "game_filter.enabled");
        if (settings.GameFilter.Equals("disabled", StringComparison.OrdinalIgnoreCase))
        {
            if (File.Exists(flag)) File.Delete(flag);
        }
        else
        {
            var lines = new[] { $"mode={settings.GameFilter}", $"tcp={GamePorts(settings, true, true)}", $"udp={GamePorts(settings, false, true)}" };
            File.WriteAllLines(flag, lines, new UTF8Encoding(false));
        }
        ApplyIpSetMode(settings.IpSetMode);
    }

    public string GetIpSetMode()
    {
        var path = Path.Combine(ListsPath, "ipset-all.txt");
        if (!File.Exists(path) || new FileInfo(path).Length == 0) return "any";
        return File.ReadLines(path).Any(x => x.Trim().Equals(DisabledIpSetMarker, StringComparison.OrdinalIgnoreCase))
            ? "none" : "loaded";
    }

    private void ApplyIpSetMode(string mode)
    {
        var path = Path.Combine(ListsPath, "ipset-all.txt");
        var backup = path + ".backup";
        var current = GetIpSetMode();
        if (current == mode) return;

        if (current == "loaded" && mode is "none" or "any") File.Copy(path, backup, true);
        if (mode == "none") File.WriteAllText(path, DisabledIpSetMarker + Environment.NewLine);
        else if (mode == "any") File.WriteAllText(path, "");
        else if (mode == "loaded")
        {
            if (File.Exists(backup)) File.Copy(backup, path, true);
            else if (current is "none" or "any")
                throw new InvalidOperationException("Резервная копия IPSet не найдена. Сначала обновите список IPSet.");
        }
    }

    public async Task UpdateIpSetAsync(CancellationToken cancellationToken = default)
    {
        using var client = new HttpClient { Timeout = TimeSpan.FromSeconds(30) };
        var content = await client.GetStringAsync("https://raw.githubusercontent.com/Flowseal/zapret-discord-youtube/refs/heads/main/.service/ipset-service.txt", cancellationToken);
        if (string.IsNullOrWhiteSpace(content)) throw new InvalidDataException("GitHub вернул пустой список IPSet.");
        Directory.CreateDirectory(ListsPath);
        var path = Path.Combine(ListsPath, "ipset-all.txt");
        await File.WriteAllTextAsync(path + ".tmp", content, cancellationToken);
        File.Move(path + ".tmp", path, true);
    }

    public static void ValidatePortRange(string value)
    {
        if (string.IsNullOrWhiteSpace(value)) throw new ArgumentException("Укажите диапазон портов.");
        foreach (var item in value.Split(',', StringSplitOptions.TrimEntries))
        {
            var match = Regex.Match(item, @"\A([1-9][0-9]{0,4})(?:-([1-9][0-9]{0,4}))?\z");
            if (!match.Success) throw new ArgumentException($"Некорректный диапазон портов: {item}");
            var start = int.Parse(match.Groups[1].Value);
            var end = match.Groups[2].Success ? int.Parse(match.Groups[2].Value) : start;
            if (start < 1 || end > 65535 || start > end) throw new ArgumentException($"Недопустимый диапазон портов: {item}");
        }
    }

    private static string GamePorts(AppSettings settings, bool tcp, bool includeDisabled = false)
    {
        var enabled = settings.GameFilter == "all" || settings.GameFilter == (tcp ? "tcp" : "udp");
        if (!enabled && !includeDisabled) return "12";
        var value = tcp ? settings.GameTcpPorts : settings.GameUdpPorts;
        ValidatePortRange(value);
        return string.Join(",", value.Split(',', StringSplitOptions.TrimEntries));
    }

    private static string Describe(string name)
    {
        if (name == "general") return "Базовая стратегия. Рекомендуется начать с неё.";
        if (name.Contains("FAKE TLS AUTO")) return "Автоматический подбор TLS-фейка. Попробуйте, если базовые варианты не работают.";
        if (name.Contains("SIMPLE FAKE")) return "Упрощённая подмена пакетов с альтернативными параметрами.";
        if (name.Contains("EXP")) return "Экспериментальная комбинация параметров обхода.";
        return "Альтернативный набор параметров DPI. Эффективность зависит от провайдера.";
    }

    private sealed class NaturalStringComparer : IComparer<string>
    {
        public int Compare(string? x, string? y) => LogicalCompare(x ?? "", y ?? "");
        private static int LogicalCompare(string x, string y)
        {
            var partsX = Regex.Split(x.TrimEnd(')'), @"(\d+)");
            var partsY = Regex.Split(y.TrimEnd(')'), @"(\d+)");
            for (var i = 0; i < Math.Min(partsX.Length, partsY.Length); i++)
            {
                var result = int.TryParse(partsX[i], out var nx) && int.TryParse(partsY[i], out var ny)
                    ? nx.CompareTo(ny) : string.Compare(partsX[i], partsY[i], StringComparison.OrdinalIgnoreCase);
                if (result != 0) return result;
            }
            return partsX.Length.CompareTo(partsY.Length);
        }
    }
}
