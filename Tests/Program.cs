using System.IO.Compression;
using System.Security.Cryptography;
using System.Text.Json;
using System.Text.RegularExpressions;
using ZapretControl.Models;
using ZapretControl.Services;

static void Require(bool condition, string message)
{
    if (!condition) throw new Exception(message);
}

static async Task CheckEngineAsync(string path, bool execute)
{
    var engine = new StrategyService(path);
    var strategies = engine.LoadStrategies();
    Require(!engine.NeedsRepair(), "Healthy engine marked as damaged");
    var required = Path.Combine(engine.BinPath, "WinDivert.dll");
    File.Move(required, required + ".test");
    Require(engine.NeedsRepair(), "Missing DLL was not detected");
    File.Move(required + ".test", required);
    var v2 = engine.UsesZapret2;
    Require(strategies.Count > 0 && strategies[0].IsRecommended, "Missing default strategy");
    var modes = v2 ? new[] { "ws-disorder", "disabled", "ws-fake", "ws-disorder2" } : new[] { "disabled" };
    var settings = new AppSettings { AutoStart = true, GameTcpPorts = "1024-65535, 443" };
    var count = 0;
    foreach (var mode in modes)
    {
        settings.YoutubeWsMode = mode;
        engine.ApplySettings(settings);
        foreach (var strategy in strategies)
        {
            var command = engine.BuildArguments(strategy, settings);
            var check = engine.VerificationArguments(command);
            Require(check == (v2 ? "--dry-run --wf-dup-check=0 " : "--dry-run ") + command,
                "Preflight conflicts with the active filter or changes real arguments: " + strategy.Name);
            Require(!command.Contains("--wf-dup-check=0") && !command.Contains("--dry-run"),
                "Verification flags leaked into a real launch");
            if (execute)
            {
                await Task.Delay(120);
                try { Require(await engine.VerifyStrategyAsync(strategy, settings) == command, "Verification changed service arguments"); }
                catch (Exception ex) { Console.WriteLine(mode + " " + ex.Message); Environment.ExitCode = 1; continue; }
            }
            Require(!command.Contains('%') && !command.Contains('^'), strategy.Name + " has unexpanded variables");
            foreach (Match match in Regex.Matches(command, "\"([^\"]+\\.(?:lua|bin|txt))\""))
                Require(File.Exists(Path.Combine(engine.BinPath, match.Groups[1].Value)), "Missing file " + match.Value);
            Require(command.Contains("1024-65535,443"), "TCP port normalization failed");
            Require(command.Contains("--chdir") == v2, "Incorrect working directory");
            Require(command.Contains("GooglevideoWS") == (mode != "disabled"), "Wrong YouTube WS profile");
            count++;
        }
    }
    settings.AutoStart = false;
    settings.GameFilter = "disabled";
    var alt = strategies.First(s => s.Name == "general (ALT13)");
    var manual = execute ? await engine.VerifyStrategyAsync(alt, settings) : engine.BuildArguments(alt, settings);
    Require(manual.Contains("--filter-udp=12 ") && manual.Contains("--filter-tcp=12 "), "Disabled filter failed");
    Console.WriteLine($"{engine.GetCoreVersion()} {engine.WinwsName}: {strategies.Count} strategies, {count + 1} successful {(execute ? "dry runs" : "command lines")}");
    Require(count == modes.Length * strategies.Count, "Some strategies failed");
}

static async Task CheckUpdateAsync(string zip, string version, string target)
{
    var bytes = File.ReadAllBytes(zip);
    using var client = new HttpClient(new ArchiveHandler(bytes));
    var updates = new UpdateService(client);
    var release = new ReleaseInfo { Version = version, DownloadUrl = "https://example.invalid/test.zip", Sha256 = Convert.ToHexString(SHA256.HashData(bytes)) };
    var old = new StrategyService(target);
    old.EnsureUserLists();
    var userFile = Path.Combine(old.ListsPath, "list-general-user.txt");
    File.WriteAllText(userFile, "preserved.example");
    File.WriteAllText(Path.Combine(target, "service.bat"), "set \"LOCAL_VERSION=1.0.0\"");
    File.WriteAllText(Path.Combine(target, "general.bat"), "test");
    var runtime = new TestRuntime(old);
    var settings = new AppSettings { SelectedStrategy = "general (ALT13).bat", YoutubeWsMode = "ws-fake" };
    try
    {
        await updates.InstallAsync(new ReleaseInfo { DownloadUrl = release.DownloadUrl, Sha256 = "wrong" }, target, runtime: runtime);
        throw new Exception("Invalid SHA-256 accepted");
    }
    catch (InvalidDataException ex) when (ex.Message.Contains("SHA-256")) { }
    Require(runtime.Events.Count == 0 && old.GetCoreVersion() == "1.0.0", "Bad hash interrupted running engine");
    runtime.FailVerification = true;
    try
    {
        await updates.InstallAsync(release, target, settings: settings, runtime: runtime);
        throw new Exception("Verification failure ignored");
    }
    catch (InvalidDataException ex) when (ex.Message == "bad command") { }
    Require(runtime.Events.SequenceEqual(new[] { "verify" }), "Stopped before validation");
    runtime.Events.Clear();
    runtime.FailVerification = false;
    runtime.FailStart = true;
    try
    {
        await updates.InstallAsync(release, target, settings: settings, runtime: runtime);
        throw new Exception("Failed startup accepted");
    }
    catch (InvalidOperationException ex) when (ex.InnerException?.Message == "failed startup") { }
    Require(runtime.Events.SequenceEqual(new[] { "verify", "stop", "start " + version, "stop", "start 1.0.0" }), "Unexpected rollback sequence");
    Require(old.GetCoreVersion() == "1.0.0" && File.ReadAllText(userFile) == "preserved.example", "Failed rollback");
    runtime.Events.Clear();
    await updates.InstallAsync(release, target, settings: settings, runtime: runtime);
    Require(runtime.Events.SequenceEqual(new[] { "verify", "stop", "start " + version }), "Unexpected upgrade sequence");
    Require(old.GetCoreVersion() == version && File.ReadAllText(userFile) == "preserved.example", "User data lost");
    if (old.UsesZapret2) Require(old.GetYoutubeWsMode("") == "ws-fake", "WS setting lost");
    Console.WriteLine($"{version} update OK: checksum, preflight, rollback, migration");
}

static void CheckMetadata()
{
    Require(typeof(AppUpdateService).Assembly.GetManifestResourceNames().Contains("ZapretControl.Services.InstallUpdate.ps1"), "Missing embedded app installer");
    using var json = JsonDocument.Parse(@"[
        {""tag_name"":""tg-ws-proxy-v9.0.0"",""draft"":false,""prerelease"":false},
        {""tag_name"":""v10.0.0"",""draft"":true,""prerelease"":false},
        {""tag_name"":""v5.0.0"",""draft"":false,""prerelease"":true},
        {""tag_name"":""v1.2.0"",""draft"":false,""prerelease"":false},
        {""tag_name"":""v1.10.0"",""draft"":false,""prerelease"":false,""html_url"":""https://example.invalid/"",
         ""published_at"":""2026-01-01T00:00:00Z"",""assets"":[{""name"":""ZapretControl-win-x64.zip"",
         ""digest"":""sha256:0123456789abcdef0123456789abcdef0123456789abcdef0123456789abcdef"",""size"":1,""browser_download_url"":""https://example.invalid/app.zip""}]}
    ]");
    Require(AppUpdateService.SelectAppRelease(json.RootElement).Version == "1.10.0", "Wrong app release");
    Require(ProcessRunner.ServiceIsRunning(new ProcessResult(0, "ИМЯ: zapret\r\n ТИП : 10 WIN32\r\n СОСТОЯНИЕ : 4 РАБОТАЕТ")), "Localized service state");
    Require(!ProcessRunner.ServiceIsRunning(new ProcessResult(0, "TYPE : 10 WIN32\nSTATE : 1 STOPPED")), "Stopped service");
    foreach (var ports in new[] { ",", "10,,20", "0", "65536", "222-111", "10 20", "3,4 --flag" })
    {
        try { StrategyService.ValidatePortRange(ports); throw new Exception("Invalid ports accepted: " + ports); }
        catch (ArgumentException) { }
    }
    const string reason = "A copy of winws2 is already running with the same filter";
    var verbose = "Ошибка проверки\n" + string.Concat(Enumerable.Repeat("Loading hostlist\n", 50)) + reason;
    var dialog = ZapretControl.ViewModels.MainViewModel.DialogMessage(verbose);
    Require(dialog.Contains(reason) && dialog.Contains("Ошибка проверки") && !dialog.Contains("Loading hostlist"),
        "Long verification output obscured the error");
    Require(ZapretControl.ViewModels.MainViewModel.DialogMessage(reason) == reason, "Short error changed");
    Console.WriteLine("OK: release selection, localized service status, invalid ports, concise diagnostics");
}

static async Task ExpectDataError(Func<Task> action, string reason)
{
    try { await action(); }
    catch (InvalidDataException ex) when (ex.Message.Contains(reason, StringComparison.OrdinalIgnoreCase)) { return; }
    throw new Exception("Expected rejection: " + reason);
}

static async Task CheckFailuresAsync(TelegramProxyService proxy)
{
    Require(!UpdateService.IsNewer("1.2.1", "1.4.0") && !UpdateService.IsNewer("beta", "1.4.0")
        && UpdateService.IsNewer("1.10.0", "1.9.9"), "Downgrade or non-numeric version");
    using var limited = new HttpClient(new ArchiveHandler(Array.Empty<byte>(), System.Net.HttpStatusCode.TooManyRequests));
    await ExpectDataError(() => new UpdateService(limited).CheckAsync(), "лимит");
    await ExpectDataError(() => new AppUpdateService(limited).CheckAsync(), "лимит");
    await ExpectDataError(() => new TelegramProxyUpdateService(proxy, limited).CheckAsync(), "лимит");

    var metadata = System.Text.Encoding.UTF8.GetBytes(@"{""tag_name"":""v2.0.0"",""assets"":[{""name"":""release.zip""}]}");
    using var incomplete = new HttpClient(new ArchiveHandler(metadata));
    await ExpectDataError(() => new UpdateService(incomplete).CheckAsync(), "SHA-256");
    using var unavailable = new HttpClient(new ArchiveHandler(metadata, second: System.Net.HttpStatusCode.NotFound));
    await ExpectDataError(() => new TelegramProxyUpdateService(proxy, unavailable).CheckAsync(), "не опубликована");
    var truncated = new ReleaseInfo { Version = "2.0.0", Size = metadata.Length + 1, DownloadUrl = "https://example.invalid/release" };
    await ExpectDataError(() => new AppUpdateService(incomplete).PrepareAsync(truncated), "не полностью");
    using var cancelled = new CancellationTokenSource();
    cancelled.Cancel();
    try { await new AppUpdateService(incomplete).PrepareAsync(truncated, cancellationToken: cancelled.Token); throw new Exception("Cancellation ignored"); }
    catch (OperationCanceledException) { }
    Console.WriteLine("OK: version order, rate limits, absent digest, missing proxy release, interrupted download and cancellation");
}

static async Task CheckMigrationAsync(string legacy, string modern, string work)
{
    var destination = Path.Combine(work, "старое ядро");
    var incoming = Path.Combine(work, "новое ядро");
    ZipFile.CreateFromDirectory(legacy, destination + ".zip");
    ZipFile.ExtractToDirectory(destination + ".zip", destination);
    ZipFile.CreateFromDirectory(modern, incoming + ".zip");
    ZipFile.ExtractToDirectory(incoming + ".zip", incoming);
    var engine = new StrategyService(destination);
    var version = new StrategyService(incoming).GetCoreVersion();
    var before = engine.GetCoreVersion();
    var runtime = new TestRuntime(engine);
    var settings = new AppSettings { SelectedStrategy = "general (ALT13).bat", YoutubeWsMode = "ws-fake" };
    engine.EnsureUserLists();
    var lists = new[] { "list-general-user.txt", "list-exclude-user.txt", "ipset-exclude-user.txt" };
    foreach (var list in lists) File.WriteAllText(Path.Combine(engine.ListsPath, list), "keep-" + list);

    async Task ApplyAsync(string label, string tag, bool badPath = false)
    {
        var path = Path.Combine(work, label + ".zip");
        ZipFile.CreateFromDirectory(incoming, path, CompressionLevel.Fastest, false);
        if (badPath)
        {
            using var archive = ZipFile.Open(path, ZipArchiveMode.Update);
            archive.CreateEntry("../escaped.txt");
        }
        var bytes = File.ReadAllBytes(path);
        using var client = new HttpClient(new ArchiveHandler(bytes));
        var release = new ReleaseInfo { Version = tag, DownloadUrl = "https://example.invalid/release",
            Size = bytes.Length, Sha256 = Convert.ToHexString(SHA256.HashData(bytes)) };
        await new UpdateService(client).InstallAsync(release, destination, settings: settings, runtime: runtime);
    }

    await ExpectDataError(() => ApplyAsync("escape", version, true), "небезопасный путь");
    await ExpectDataError(() => ApplyAsync("mismatch", "99.9.9"), "не совпадает");
    var template = Path.Combine(incoming, "general.bat");
    var original = File.ReadAllBytes(template);
    File.WriteAllText(template, File.ReadAllText(template).Replace("%GameFilterTCP%", "%Future_Flag2%"));
    await ExpectDataError(() => ApplyAsync("unknown", version), "%Future_Flag2%");
    File.WriteAllBytes(template, original);
    Require(runtime.Events.Count == 0 && engine.GetCoreVersion() == before, "Failure affected active service");
    await ApplyAsync("migration", version);
    Require(engine.UsesZapret2 && engine.GetCoreVersion() == version && !File.Exists(Path.Combine(engine.BinPath, "winws.exe")), "Old engine mixed with new");
    Require(engine.GetYoutubeWsMode("") == "ws-fake", "WS mode not migrated");
    File.Delete(Path.Combine(incoming, settings.SelectedStrategy));
    runtime.Expected = "general.bat";
    await ApplyAsync("fallback", version);
    Require(runtime.Events.Count == 6, "Upgrade or fallback did not run");
    foreach (var list in lists) Require(File.ReadAllText(Path.Combine(engine.ListsPath, list)) == "keep-" + list, "Lost list " + list);
    Console.WriteLine($"OK: {before} -> {version}, preserved lists, removed strategy fallback, archive traversal, version mismatch, unknown BAT variable");
}

using var report = args.Contains("--log") ? new StreamWriter(Path.Combine(AppContext.BaseDirectory, "test-results.log")) { AutoFlush = true } : null;
if (report != null) Console.SetOut(report);
var work = Path.Combine(Path.GetTempPath(), "ZapretControl проверка " + Guid.NewGuid().ToString("N"));
Directory.CreateDirectory(work);
try
{
    CheckMetadata();
    var log = new LogService(work);
    log.Info("Secret:   sample-secret");
    log.Info("tg://proxy?server=localhost&port=1443&secret=ddsample-secret");
    var saved = File.ReadAllText(Directory.GetFiles(work, "*.log").Single());
    Require(saved.Contains("[скрыто]") && !saved.Contains("sample-secret") && !saved.Contains("tg://"), "Sensitive proxy log");
    var proxy = new TelegramProxyService(log, Path.Combine(work, "test-proxy"));
    Directory.CreateDirectory(proxy.DataPath);
    File.WriteAllText(proxy.ConfigPath, @"{""secret"":""sample"",""fake_tls_domain"":""abc""}");
    Require(proxy.GetTelegramUrl().EndsWith("secret=eesample616263"), "Incorrect Telegram link");
    Console.WriteLine("OK: proxy log redaction and Telegram link");
    var sources = args.Where(a => a is not ("--dry-run" or "--log")).DefaultIfEmpty(Path.Combine(AppContext.BaseDirectory, "engine"));
    await CheckFailuresAsync(proxy);
    var legacy = sources.FirstOrDefault(source => !new StrategyService(source).UsesZapret2);
    var modern = sources.FirstOrDefault(source => new StrategyService(source).UsesZapret2);
    if (legacy != null && modern != null) await CheckMigrationAsync(legacy, modern, work);
    foreach (var source in sources)
    {
        var copy = Path.Combine(work, Guid.NewGuid().ToString("N"));
        ZipFile.CreateFromDirectory(source, copy + ".zip", CompressionLevel.Fastest, true);
        ZipFile.ExtractToDirectory(copy + ".zip", copy);
        var engine = Path.Combine(copy, new DirectoryInfo(source).Name);
        try { await CheckEngineAsync(engine, args.Contains("--dry-run")); }
        catch (Exception ex) { Console.WriteLine(ex); Environment.ExitCode = 1; }
        await CheckUpdateAsync(copy + ".zip", new StrategyService(engine).GetCoreVersion(), copy + "-target");
    }
}
catch (Exception ex) { Console.WriteLine(ex); Environment.ExitCode = 1; }
finally { Directory.Delete(work, true); }

sealed class ArchiveHandler : HttpMessageHandler
{
    private readonly byte[] _bytes;
    private readonly System.Net.HttpStatusCode _first, _next;
    private int _calls;
    public ArchiveHandler(byte[] bytes, System.Net.HttpStatusCode status = System.Net.HttpStatusCode.OK, System.Net.HttpStatusCode? second = null)
    {
        _bytes = bytes;
        _first = status;
        _next = second ?? status;
    }
    protected override Task<HttpResponseMessage> SendAsync(HttpRequestMessage request, CancellationToken token) =>
        token.IsCancellationRequested ? Task.FromCanceled<HttpResponseMessage>(token) :
        Task.FromResult(new HttpResponseMessage(_calls++ == 0 ? _first : _next) { Content = new ByteArrayContent(_bytes) });
}

sealed class TestRuntime : IEngineRuntime
{
    private readonly StrategyService _engine;
    public TestRuntime(StrategyService engine) => _engine = engine;
    public List<string> Events { get; } = new();
    public bool FailVerification, FailStart;
    public string? Expected;
    public Task VerifyAsync(StrategyService engine, StrategyInfo strategy, AppSettings settings)
    {
        Events.Add("verify");
        if (strategy.FileName != (Expected ?? settings.SelectedStrategy)) throw new Exception("Strategy changed");
        if (FailVerification) throw new InvalidDataException("bad command");
        return Task.CompletedTask;
    }
    public Task StopAsync() { Events.Add("stop"); return Task.CompletedTask; }
    public Task StartAsync(StrategyInfo strategy, AppSettings settings)
    {
        Events.Add("start " + _engine.GetCoreVersion());
        if (FailStart)
        {
            FailStart = false;
            throw new InvalidOperationException("failed startup");
        }
        return Task.CompletedTask;
    }
}
