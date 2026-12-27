using System.Collections.ObjectModel;
using System.Diagnostics;
using System.IO;
using System.Windows;
using System.Windows.Threading;
using ZapretControl.Models;
using ZapretControl.Services;

namespace ZapretControl.ViewModels;

public sealed class MainViewModel : ViewModelBase
{
    private readonly SettingsService _settingsService = new();
    private readonly StrategyService _strategies = new();
    private readonly LogService _log = new();
    private readonly ZapretService _zapret;
    private readonly UpdateService _updates = new();
    private readonly AppUpdateService _appUpdates = new();
    private readonly TelegramProxyService _telegramProxy;
    private readonly TelegramProxyUpdateService _telegramProxyUpdates;
    private readonly DiagnosticsService _diagnostics;
    private readonly DispatcherTimer _statusTimer;
    private readonly DispatcherTimer _updateTimer;
    private ReleaseInfo? _latestRelease;
    private ReleaseInfo? _latestTelegramProxyRelease;
    private ReleaseInfo? _latestAppRelease;
    private StrategyInfo? _selectedStrategy;
    private UserListDefinition? _selectedList;
    private string _searchText = "";
    private string _listContent = "";
    private int _currentPage;
    private bool _isBusy;
    private string _busyText = "";
    private bool _isRunning;
    private bool _telegramProxyIsRunning;
    private string _currentVersion;
    private string _latestVersion = "—";
    private string _releaseNotes = "Нажмите «Проверить все», чтобы получить информацию о последнем релизе.";
    private string _updateStatus = "Обновления ещё не проверялись.";
    private double _updateProgress;
    private bool _hasUpdate;
    private string _telegramProxyCurrentVersion;
    private string _telegramProxyLatestVersion = "—";
    private string _telegramProxyReleaseNotes = "Нажмите «Проверить все», чтобы получить информацию о последнем релизе Telegram-прокси.";
    private string _telegramProxyUpdateStatus = "Прокси установится автоматически при первом запуске.";
    private double _telegramProxyUpdateProgress;
    private bool _hasTelegramProxyUpdate;
    private string _appCurrentVersion = GetAppVersion();
    private string _appLatestVersion = "—";
    private string _appReleaseNotes = "Нажмите «Проверить все», чтобы получить информацию о новой версии приложения.";
    private string _appUpdateStatus = "Обновления приложения ещё не проверялись.";
    private double _appUpdateProgress;
    private bool _hasAppUpdate;
    private string _youTubeStatus = "Не проверено";
    private string _discordStatus = "Не проверено";

    public MainViewModel()
    {
        Settings = _settingsService.Load();
        if (_strategies.UsesZapret2) Settings.YoutubeWsMode = _strategies.GetYoutubeWsMode(Settings.YoutubeWsMode);
        _zapret = new ZapretService(_strategies, _log);
        _telegramProxy = new TelegramProxyService(_log);
        _telegramProxyUpdates = new TelegramProxyUpdateService(_telegramProxy);
        _diagnostics = new DiagnosticsService(_strategies, _zapret);
        _currentVersion = _strategies.GetCoreVersion();
        _telegramProxyCurrentVersion = _telegramProxy.GetInstalledVersion();
        _latestVersion = Settings.LatestVersion ?? "—";
        _appLatestVersion = Settings.LatestAppVersion ?? "—";
        _telegramProxyLatestVersion = Settings.LatestTelegramProxyVersion ?? "—";
        _appUpdateStatus = PreviousCheck(Settings.LastAppUpdateCheck);
        _updateStatus = PreviousCheck(Settings.LastUpdateCheck);
        if (_telegramProxy.IsInstalled) _telegramProxyUpdateStatus = PreviousCheck(Settings.LastTelegramProxyUpdateCheck);
        Strategies = new ObservableCollection<StrategyInfo>(_strategies.LoadStrategies());
        foreach (var strategy in Strategies) FilteredStrategies.Add(strategy);
        SelectedStrategy = Strategies.FirstOrDefault(x => x.FileName.Equals(Settings.SelectedStrategy, StringComparison.OrdinalIgnoreCase)) ?? Strategies.FirstOrDefault();
        UserLists = new ObservableCollection<UserListDefinition>
        {
            new() { Name = "Домены для обхода", FileName = "list-general-user.txt", Description = "Добавьте домены, которые должны использовать обход. Поддомены учитываются автоматически. Один домен на строку." },
            new() { Name = "Исключённые домены", FileName = "list-exclude-user.txt", Description = "Домены из этого списка не обрабатываются zapret. Полезно, если какой-то сайт стал работать хуже." },
            new() { Name = "Исключённые IP и подсети", FileName = "ipset-exclude-user.txt", Description = "IP-адреса и подсети, которые нужно исключить из обработки. Например: 203.0.113.113/32." }
        };
        SelectedList = UserLists[0];

        StartStopCommand = new AsyncRelayCommand(StartStopAsync, () => !IsBusy);
        StartAllCommand = new AsyncRelayCommand(async () =>
        {
            if (IsRunning && TelegramProxyIsRunning) await ToggleAllAsync();
            else await StartAllAsync();
        }, () => !IsBusy);
        OpenStrategiesCommand = new RelayCommand(() => CurrentPage = 1);
        CheckAllUpdatesCommand = new AsyncRelayCommand(CheckAllUpdatesAsync, () => !IsBusy);
        RestartCommand = new AsyncRelayCommand(RestartAsync, () => !IsBusy && IsRunning);
        ApplyStrategyCommand = new AsyncRelayCommand(ApplyStrategyAsync, () => !IsBusy && SelectedStrategy != null);
        TelegramProxyStartStopCommand = new AsyncRelayCommand(TelegramProxyStartStopAsync, () => !IsBusy);
        OpenInTelegramCommand = new RelayCommand(OpenInTelegram, () => !IsBusy && TelegramProxyIsRunning);
        CheckUpdatesCommand = new AsyncRelayCommand(() => CheckUpdatesAsync(false), () => !IsBusy);
        InstallUpdateCommand = new AsyncRelayCommand(InstallUpdateAsync, () => !IsBusy && HasUpdate);
        CheckAppUpdatesCommand = new AsyncRelayCommand(() => CheckAppUpdatesAsync(false), () => !IsBusy);
        InstallAppUpdateCommand = new AsyncRelayCommand(InstallAppUpdateAsync, () => !IsBusy && HasAppUpdate);
        CheckTelegramProxyUpdatesCommand = new AsyncRelayCommand(() => CheckTelegramProxyUpdatesAsync(false), () => !IsBusy);
        InstallTelegramProxyUpdateCommand = new AsyncRelayCommand(InstallTelegramProxyUpdateAsync, () => !IsBusy && HasTelegramProxyUpdate);
        RunDiagnosticsCommand = new AsyncRelayCommand(RunDiagnosticsAsync, () => !IsBusy);
        SaveSettingsCommand = new AsyncRelayCommand(SaveSettingsAsync, () => !IsBusy);
        SaveUpdatePreferencesCommand = new RelayCommand(() =>
        {
            _settingsService.Save(Settings);
            _log.Info("Настройки автоматических обновлений сохранены.");
        });
        SaveListCommand = new AsyncRelayCommand(SaveListAsync, () => !IsBusy && SelectedList != null);
        UpdateIpSetCommand = new AsyncRelayCommand(UpdateIpSetAsync, () => !IsBusy);
        CheckConnectionsCommand = new AsyncRelayCommand(CheckConnectionsAsync, () => !IsBusy);
        OpenGitHubCommand = new RelayCommand(() => OpenUrl("https://github.com/invayt61/ZapretControl"));
        OpenReleaseCommand = new RelayCommand(() => OpenUrl(_latestRelease?.PageUrl ?? "https://github.com/Flowseal/zapret-discord-youtube/releases/latest"));
        OpenAppReleaseCommand = new RelayCommand(() => OpenUrl(_latestAppRelease?.PageUrl ?? "https://github.com/invayt61/ZapretControl/releases"));
        OpenTelegramProxyGitHubCommand = new RelayCommand(() => OpenUrl("https://github.com/Flowseal/tg-ws-proxy"));
        OpenTelegramProxyReleaseCommand = new RelayCommand(() => OpenUrl(_latestTelegramProxyRelease?.PageUrl ?? "https://github.com/Flowseal/tg-ws-proxy/releases/latest"));
        OpenListsFolderCommand = new RelayCommand(() => Process.Start(new ProcessStartInfo("explorer.exe", _strategies.ListsPath) { UseShellExecute = true }));
        ClearLogCommand = new RelayCommand(_log.Entries.Clear);

        _statusTimer = new DispatcherTimer { Interval = TimeSpan.FromSeconds(2) };
        _statusTimer.Tick += (_, _) => { if (!IsBusy) RefreshRunningStatus(); };
        _updateTimer = new DispatcherTimer { Interval = TimeSpan.FromHours(1) };
        _updateTimer.Tick += async (_, _) => await AutoUpdateAsync();
    }

    public AppSettings Settings { get; }
    public void SaveTheme(string theme)
    {
        Settings.Theme = theme;
        try { _settingsService.Save(Settings); }
        catch (Exception ex) { _log.Error("Не удалось сохранить тему. " + ex.Message); }
    }
    public LogService Log => _log;
    public ObservableCollection<StrategyInfo> Strategies { get; }
    public ObservableCollection<StrategyInfo> FilteredStrategies { get; } = new();
    public ObservableCollection<DiagnosticItem> Diagnostics { get; } = new();
    public ObservableCollection<UserListDefinition> UserLists { get; }
    public event Action? RestartRequested;

    public AsyncRelayCommand StartStopCommand { get; }
    public bool MotionEnabled => SystemParameters.ClientAreaAnimation;
    public string AllAction => IsRunning && TelegramProxyIsRunning ? "Остановить всё" : "Запустить всё";
    public string AllGlyph => IsRunning && TelegramProxyIsRunning ? "\uE71A" : "\uE768";
    public RelayCommand OpenStrategiesCommand { get; }
    public AsyncRelayCommand CheckAllUpdatesCommand { get; }
    public AsyncRelayCommand StartAllCommand { get; }
    public AsyncRelayCommand RestartCommand { get; }
    public AsyncRelayCommand ApplyStrategyCommand { get; }
    public AsyncRelayCommand TelegramProxyStartStopCommand { get; }
    public RelayCommand OpenInTelegramCommand { get; }
    public AsyncRelayCommand CheckUpdatesCommand { get; }
    public AsyncRelayCommand InstallUpdateCommand { get; }
    public AsyncRelayCommand CheckAppUpdatesCommand { get; }
    public AsyncRelayCommand InstallAppUpdateCommand { get; }
    public AsyncRelayCommand CheckTelegramProxyUpdatesCommand { get; }
    public AsyncRelayCommand InstallTelegramProxyUpdateCommand { get; }
    public AsyncRelayCommand RunDiagnosticsCommand { get; }
    public AsyncRelayCommand SaveSettingsCommand { get; }
    public RelayCommand SaveUpdatePreferencesCommand { get; }
    public AsyncRelayCommand SaveListCommand { get; }
    public AsyncRelayCommand UpdateIpSetCommand { get; }
    public AsyncRelayCommand CheckConnectionsCommand { get; }
    public RelayCommand OpenGitHubCommand { get; }
    public RelayCommand OpenReleaseCommand { get; }
    public RelayCommand OpenAppReleaseCommand { get; }
    public RelayCommand OpenTelegramProxyGitHubCommand { get; }
    public RelayCommand OpenTelegramProxyReleaseCommand { get; }
    public RelayCommand OpenListsFolderCommand { get; }
    public RelayCommand ClearLogCommand { get; }

    public int CurrentPage
    {
        get => _currentPage;
        set
        {
            if (_currentPage == 1 && value != 1 && !string.IsNullOrEmpty(SearchText)) SearchText = "";
            SetProperty(ref _currentPage, value);
        }
    }
    public bool IsBusy { get => _isBusy; private set { if (SetProperty(ref _isBusy, value)) RefreshCommands(); } }
    public string BusyText { get => _busyText; private set => SetProperty(ref _busyText, value); }
    public bool IsRunning { get => _isRunning; private set { if (SetProperty(ref _isRunning, value)) { OnPropertyChanged(nameof(StatusText)); OnPropertyChanged(nameof(StatusDescription)); OnPropertyChanged(nameof(StartButtonText)); RefreshCommands(); } } }
    public string StatusText => IsRunning ? "Обход активен" : "Обход выключен";
    public bool UsesZapret2 => _strategies.UsesZapret2;
    public string StatusDescription => IsRunning ? $"Трафик обрабатывает {_zapret.RunningExecutable}" : "Нажмите кнопку, чтобы запустить выбранную стратегию";
    public string StartButtonText => IsRunning ? "Остановить обход" : "Запустить обход";
    public bool TelegramProxyIsRunning
    {
        get => _telegramProxyIsRunning;
        private set
        {
            if (!SetProperty(ref _telegramProxyIsRunning, value)) return;
            OnPropertyChanged(nameof(TelegramProxyStatusText));
            OnPropertyChanged(nameof(TelegramProxyShortStatusText));
            OnPropertyChanged(nameof(TelegramProxyStatusDescription));
            OnPropertyChanged(nameof(TelegramProxyStartButtonText));
            RefreshCommands();
        }
    }
    public string TelegramProxyStatusText => TelegramProxyIsRunning ? "Telegram-прокси активен" : _telegramProxy.IsInstalled ? "Telegram-прокси остановлен" : "Telegram-прокси не установлен";
    public string TelegramProxyShortStatusText => TelegramProxyIsRunning ? "Активен" : _telegramProxy.IsInstalled ? "Выключен" : "Не установлен";
    public string TelegramProxyStatusDescription => TelegramProxyIsRunning ? $"MTProto · 127.0.0.1:{Settings.TelegramProxyPort} · внутри Zapret Control" : "Без отдельного окна и второго значка в трее";
    public string TelegramProxyStartButtonText => TelegramProxyIsRunning ? "Остановить" : !_telegramProxy.IsInstalled ? "Установить и запустить" : !_telegramProxy.IsIntegrated ? "Обновить и запустить" : "Запустить";
    public string CurrentVersion { get => _currentVersion; private set => SetProperty(ref _currentVersion, value); }
    public string LatestVersion { get => _latestVersion; private set => SetProperty(ref _latestVersion, value); }
    public string ReleaseNotes { get => _releaseNotes; private set => SetProperty(ref _releaseNotes, value); }
    public string UpdateStatus { get => _updateStatus; private set => SetProperty(ref _updateStatus, value); }
    public double UpdateProgress { get => _updateProgress; private set => SetProperty(ref _updateProgress, value); }
    public bool HasUpdate { get => _hasUpdate; private set { if (SetProperty(ref _hasUpdate, value)) { OnPropertyChanged(nameof(UpdateButtonText)); RefreshCommands(); } } }
    public string UpdateButtonText => !HasUpdate ? "Обновлений нет" :
        LatestVersion == CurrentVersion ? "Восстановить" : "Обновить";
    public string AppCurrentVersion { get => _appCurrentVersion; private set => SetProperty(ref _appCurrentVersion, value); }
    public string AppLatestVersion { get => _appLatestVersion; private set => SetProperty(ref _appLatestVersion, value); }
    public string AppReleaseNotes { get => _appReleaseNotes; private set => SetProperty(ref _appReleaseNotes, value); }
    public string AppUpdateStatus { get => _appUpdateStatus; private set => SetProperty(ref _appUpdateStatus, value); }
    public double AppUpdateProgress { get => _appUpdateProgress; private set => SetProperty(ref _appUpdateProgress, value); }
    public bool HasAppUpdate
    {
        get => _hasAppUpdate;
        private set
        {
            if (!SetProperty(ref _hasAppUpdate, value)) return;
            OnPropertyChanged(nameof(AppUpdateButtonText));
            RefreshCommands();
        }
    }
    public string AppUpdateButtonText => HasAppUpdate ? "Обновить" : "Обновлений нет";
    public string TelegramProxyCurrentVersion
    {
        get => _telegramProxyCurrentVersion;
        private set
        {
            if (!SetProperty(ref _telegramProxyCurrentVersion, value)) return;
            OnPropertyChanged(nameof(TelegramProxyStatusText));
            OnPropertyChanged(nameof(TelegramProxyShortStatusText));
            OnPropertyChanged(nameof(TelegramProxyStartButtonText));
            OnPropertyChanged(nameof(TelegramProxyUpdateButtonText));
        }
    }
    public string TelegramProxyLatestVersion { get => _telegramProxyLatestVersion; private set => SetProperty(ref _telegramProxyLatestVersion, value); }
    public string TelegramProxyReleaseNotes { get => _telegramProxyReleaseNotes; private set => SetProperty(ref _telegramProxyReleaseNotes, value); }
    public string TelegramProxyUpdateStatus { get => _telegramProxyUpdateStatus; private set => SetProperty(ref _telegramProxyUpdateStatus, value); }
    public double TelegramProxyUpdateProgress { get => _telegramProxyUpdateProgress; private set => SetProperty(ref _telegramProxyUpdateProgress, value); }
    public bool HasTelegramProxyUpdate
    {
        get => _hasTelegramProxyUpdate;
        private set
        {
            if (!SetProperty(ref _hasTelegramProxyUpdate, value)) return;
            OnPropertyChanged(nameof(TelegramProxyUpdateButtonText));
            RefreshCommands();
        }
    }
    public string TelegramProxyUpdateButtonText => HasTelegramProxyUpdate ? _telegramProxy.IsInstalled ? "Обновить" : "Установить" : "Обновлений нет";
    public string YouTubeStatus { get => _youTubeStatus; private set => SetProperty(ref _youTubeStatus, value); }
    public string DiscordStatus { get => _discordStatus; private set => SetProperty(ref _discordStatus, value); }
    public string ListContent { get => _listContent; set => SetProperty(ref _listContent, value); }

    public StrategyInfo? SelectedStrategy
    {
        get => _selectedStrategy;
        set { if (SetProperty(ref _selectedStrategy, value)) RefreshCommands(); }
    }

    public UserListDefinition? SelectedList
    {
        get => _selectedList;
        set
        {
            if (!SetProperty(ref _selectedList, value)) return;
            try
            {
                _strategies.EnsureUserLists();
                ListContent = value == null ? "" : File.ReadAllText(Path.Combine(_strategies.ListsPath, value.FileName));
            }
            catch (Exception ex) { ShowError("Не удалось открыть список", ex); }
        }
    }

    public string SearchText
    {
        get => _searchText;
        set
        {
            if (!SetProperty(ref _searchText, value)) return;
            var selected = SelectedStrategy;
            FilteredStrategies.Clear();
            foreach (var strategy in Strategies.Where(x => string.IsNullOrWhiteSpace(value) || x.Name.Contains(value, StringComparison.OrdinalIgnoreCase))) FilteredStrategies.Add(strategy);
            SelectedStrategy = selected != null && FilteredStrategies.Contains(selected)
                ? selected : FilteredStrategies.FirstOrDefault(x => x.FileName == Settings.SelectedStrategy) ?? FilteredStrategies.FirstOrDefault();
        }
    }

    public async Task InitializeAsync()
    {
        _statusTimer.Start();
        _updateTimer.Start();
        RefreshRunningStatus();
        try
        {
            if (await _zapret.IsServiceInstalledAsync())
            {
                Settings.AutoStart = true;
                var installed = _zapret.GetServiceStrategy();
                var match = Strategies.FirstOrDefault(x => Path.GetFileNameWithoutExtension(x.FileName).Equals(installed, StringComparison.OrdinalIgnoreCase));
                if (match != null) SelectedStrategy = match;
            }
            if (File.Exists(Path.Combine(_strategies.ListsPath, "ipset-all.txt"))) Settings.IpSetMode = _strategies.GetIpSetMode();
            try { await _telegramProxy.ApplyAutoStartAsync(Settings.TelegramProxyAutoStart); }
            catch (Exception ex) { _log.Error("Не удалось настроить автозапуск прокси. " + ex.Message); }
            _log.Info($"Zapret Control {AppCurrentVersion} запущен. Ядро {CurrentVersion}.");
            if (Settings.TelegramProxyAutoStart && !TelegramProxyIsRunning) await TelegramProxyStartStopAsync();
            await AutoUpdateAsync();
        }
        catch (Exception ex) { _log.Error("Инициализация: " + ex.Message); }
    }

    private static string PreviousCheck(DateTime? date) => date.HasValue
        ? $"Последняя проверка {date.Value.ToLocalTime():dd.MM.yyyy в HH:mm}" : "Проверка ещё не выполнялась.";

    private async Task CheckAllUpdatesAsync()
    {
        // A failure in one repository must not prevent checks of the other components.
        await CheckAppUpdatesAsync(true);
        await CheckUpdatesAsync(true);
        await CheckTelegramProxyUpdatesAsync(true);
    }

    private async Task AutoUpdateAsync()
    {
        if (!Settings.CheckForUpdates || IsBusy) return;
        if (!Settings.LastUpdateCheck.HasValue || (DateTime.UtcNow - Settings.LastUpdateCheck.Value).TotalHours >= 6 || _strategies.NeedsRepair() || UpdateService.IsNewer(LatestVersion, CurrentVersion) && LatestVersion != "—" && _latestRelease == null)
        {
            await CheckUpdatesAsync(true);
            if (HasUpdate && Settings.AutoInstallUpdates && !IsBusy) await InstallUpdateAsync();
        }
        if (_telegramProxy.IsInstalled && !IsBusy && (!Settings.LastTelegramProxyUpdateCheck.HasValue ||
            (DateTime.UtcNow - Settings.LastTelegramProxyUpdateCheck.Value).TotalHours >= 6 ||
            _latestTelegramProxyRelease == null && UpdateService.IsNewer(TelegramProxyLatestVersion, TelegramProxyCurrentVersion)))
        {
            await CheckTelegramProxyUpdatesAsync(true);
            if (HasTelegramProxyUpdate && Settings.AutoInstallUpdates && !IsBusy) await InstallTelegramProxyUpdateAsync();
        }
        if (IsBusy) return;
        if (!Settings.LastAppUpdateCheck.HasValue || (DateTime.UtcNow - Settings.LastAppUpdateCheck.Value).TotalHours >= 6 || AppLatestVersion != "—" && UpdateService.IsNewer(AppLatestVersion, AppCurrentVersion) && _latestAppRelease == null)
        {
            await CheckAppUpdatesAsync(true);
            if (HasAppUpdate && Settings.AutoInstallUpdates && !IsBusy) await InstallAppUpdateAsync();
        }
    }

    private async Task StartStopAsync()
    {
        if (IsRunning) await RunBusy("Останавливаем обход…", async () => { await _zapret.StopAsync(); RefreshRunningStatus(); });
        else await StartSelectedAsync();
    }

    private async Task StartSelectedAsync()
    {
        await RunBusy("Запускаем обход…", async () =>
        {
            await StartStrategyAsync();
            RefreshRunningStatus();
        });
        if (IsRunning) _ = RefreshConnectionsAsync();
    }

    internal async Task ToggleAllAsync()
    {
        if (IsBusy) return;
        if (!IsRunning && !TelegramProxyIsRunning)
        {
            await StartAllAsync();
            return;
        }
        await RunBusy("Останавливаем обход и Telegram-прокси…", async () =>
        {
            if (IsRunning) await _zapret.StopAsync();
            if (TelegramProxyIsRunning) await _telegramProxy.StopAsync();
            RefreshRunningStatus();
        });
    }

    private async Task StartAllAsync() => await RunBusy("Запускаем обход и Telegram-прокси…", async () =>
    {
        if (!IsRunning) await StartStrategyAsync();
        else
        {
            ValidateSettings();
            _settingsService.Save(Settings);
        }
        _ = RefreshConnectionsAsync();
        await EnsureTelegramProxyInstalledAsync();
        if (!TelegramProxyIsRunning) await _telegramProxy.StartAsync(Settings);
        RefreshRunningStatus();
    });

    private async Task TelegramProxyStartStopAsync()
    {
        if (TelegramProxyIsRunning)
        {
            await RunBusy("Останавливаем Telegram-прокси…", async () => { await _telegramProxy.StopAsync(); RefreshRunningStatus(); });
            return;
        }
        await RunBusy("Запускаем Telegram-прокси…", async () =>
        {
            await EnsureTelegramProxyInstalledAsync();
            await _telegramProxy.StartAsync(Settings);
            RefreshRunningStatus();
        });
    }

    private async Task EnsureTelegramProxyInstalledAsync()
    {
        if (_telegramProxy.IsInstalled && _telegramProxy.IsIntegrated) return;
        var wasRunning = _telegramProxy.IsRunning;
        TelegramProxyUpdateStatus = "Скачиваем интегрированный движок на основе релиза Flowseal…";
        TelegramProxyUpdateProgress = 0;
        var release = await _telegramProxyUpdates.CheckAsync();
        SetTelegramProxyRelease(release);
        var progress = new Progress<double>(value => TelegramProxyUpdateProgress = value);
        await _telegramProxyUpdates.InstallAsync(release, progress, restartSettings: wasRunning ? Settings : null);
        TelegramProxyCurrentVersion = _telegramProxy.GetInstalledVersion();
        HasTelegramProxyUpdate = false;
        Settings.LastTelegramProxyUpdateCheck = DateTime.UtcNow;
        Settings.LatestTelegramProxyVersion = release.Version;
        _settingsService.Save(Settings);
        TelegramProxyUpdateStatus = $"Интегрированный Telegram-прокси {TelegramProxyCurrentVersion} установлен.";
        _log.Info(TelegramProxyUpdateStatus);
    }

    private void OpenInTelegram()
    {
        try { OpenUrl(_telegramProxy.GetTelegramUrl()); }
        catch (Exception ex) { ShowError("Не удалось подключить Telegram", ex); }
    }

    private async Task RestartAsync() => await RunBusy("Перезапускаем обход…", async () =>
    {
        await StartStrategyAsync();
        RefreshRunningStatus();
    });

    private async Task ApplyStrategyAsync()
    {
        if (SelectedStrategy == null) return;
        CurrentPage = 0;
        await StartSelectedAsync();
    }

    private async Task SaveSettingsAsync() => await RunBusy("Применяем настройки…", async () =>
    {
        var shouldRun = IsRunning || Settings.AutoStart;
        var restartProxy = TelegramProxyIsRunning;
        if (shouldRun) await StartStrategyAsync();
        else
        {
            var selection = ValidateSettings();
            _strategies.ApplySettings(Settings);
            await _zapret.DeleteServiceAsync();
            SaveSelection(selection);
        }
        await _telegramProxy.ApplyAutoStartAsync(Settings.TelegramProxyAutoStart);
        if (restartProxy)
        {
            await _telegramProxy.StopAsync();
            await EnsureTelegramProxyInstalledAsync();
            await _telegramProxy.StartAsync(Settings);
        }
        RefreshRunningStatus();
        OnPropertyChanged(nameof(TelegramProxyStatusDescription));
        _log.Info("Настройки сохранены.");
    });

    private async Task StartStrategyAsync()
    {
        var selection = ValidateSettings();
        await _zapret.StartAsync(selection, Settings);
        // Persist the strategy that actually started, even if the UI changed while waiting.
        SaveSelection(selection);
    }

    private StrategyInfo ValidateSettings()
    {
        if (SelectedStrategy == null) throw new InvalidOperationException(Strategies.Count == 0
            ? "Стратегии не найдены. Проверьте обновления ядра на странице «Обновления»."
            : "Выберите стратегию на странице «Стратегии».");
        StrategyService.ValidatePortRange(Settings.GameTcpPorts);
        StrategyService.ValidatePortRange(Settings.GameUdpPorts);
        if (Settings.TelegramProxyPort is < 1 or > 65535) throw new ArgumentException("Порт Telegram-прокси должен быть от 1 до 65535.");
        return SelectedStrategy;
    }

    private void SaveSelection(StrategyInfo selection)
    {
        Settings.SelectedStrategy = selection.FileName;
        _settingsService.Save(Settings);
    }

    private async Task CheckUpdatesAsync(bool automatic)
    {
        await RunBusy("Проверяем релизы GitHub…", async () =>
        {
            UpdateStatus = "Запрашиваем последний релиз Flowseal…";
            HasUpdate = false;
            UpdateProgress = 0;
            var release = await _updates.CheckAsync();
            _latestRelease = release;
            LatestVersion = release.Version;
            ReleaseNotes = string.IsNullOrWhiteSpace(release.Notes) ? "Автор не добавил описание релиза." : release.Notes;
            var repair = CurrentVersion == release.Version && _strategies.NeedsRepair();
            HasUpdate = repair || UpdateService.IsNewer(release.Version, CurrentVersion);
            Settings.LastUpdateCheck = DateTime.UtcNow;
            Settings.LatestVersion = release.Version;
            _settingsService.Save(Settings);
            UpdateStatus = repair ? "Часть файлов ядра отсутствует. Можно восстановить текущую версию с сохранением списков."
                : HasUpdate ? $"Доступна новая версия {release.Version}." : $"Установлена последняя версия {CurrentVersion}.";
            _log.Info(UpdateStatus);
        }, !automatic, message => UpdateStatus = message);
    }

    private async Task InstallUpdateAsync()
    {
        if (_latestRelease == null || !HasUpdate) return;
        await RunBusy("Обновляем ядро zapret…", async () =>
        {
            var restart = _zapret.IsRunning || Settings.AutoStart;
            var selectedFile = SelectedStrategy?.FileName ?? Settings.SelectedStrategy;
            Settings.SelectedStrategy = selectedFile;
            UpdateStatus = "Скачиваем и проверяем официальный ZIP-релиз…";
            UpdateProgress = 0;
            var progress = new Progress<double>(value => UpdateProgress = value);
            await _updates.InstallAsync(_latestRelease, _strategies.EnginePath, progress,
                settings: Settings, runtime: restart ? _zapret : null);
            CurrentVersion = _strategies.GetCoreVersion();
            OnPropertyChanged(nameof(UsesZapret2));
            OnPropertyChanged(nameof(StatusDescription));
            ReloadStrategies(selectedFile);
            HasUpdate = false;
            UpdateStatus = $"Ядро {CurrentVersion} установлено. Пользовательские списки сохранены.";
            if (SelectedStrategy != null && !string.Equals(selectedFile, SelectedStrategy.FileName, StringComparison.OrdinalIgnoreCase))
                UpdateStatus += $" Стратегия больше не входит в релиз. Выбрана {SelectedStrategy.Name}.";
            if (restart) UpdateStatus += " Обход перезапущен.";
            _log.Info(UpdateStatus);
            RefreshRunningStatus();
        }, true, message => UpdateStatus = message);
    }

    private async Task CheckAppUpdatesAsync(bool automatic)
    {
        await RunBusy("Проверяем обновления приложения…", async () =>
        {
            AppUpdateStatus = "Запрашиваем последний релиз Zapret Control…";
            HasAppUpdate = false;
            AppUpdateProgress = 0;
            var release = await _appUpdates.CheckAsync();
            _latestAppRelease = release;
            AppLatestVersion = release.Version;
            AppReleaseNotes = string.IsNullOrWhiteSpace(release.Notes) ? "Автор не добавил описание релиза." : release.Notes;
            HasAppUpdate = UpdateService.IsNewer(release.Version, AppCurrentVersion);
            Settings.LastAppUpdateCheck = DateTime.UtcNow;
            Settings.LatestAppVersion = release.Version;
            _settingsService.Save(Settings);
            AppUpdateStatus = HasAppUpdate ? "Доступно обновление. Приложение перезапустится."
                : release.Version == AppCurrentVersion ? "Установлена последняя версия." : "Локальная версия новее опубликованной на GitHub.";
            _log.Info("Zapret Control: " + AppUpdateStatus);
        }, !automatic, message => AppUpdateStatus = message);
    }

    private async Task InstallAppUpdateAsync()
    {
        if (_latestAppRelease == null || !HasAppUpdate) return;
        await RunBusy("Обновляем Zapret Control…", async () =>
        {
            AppUpdateStatus = "Скачиваем и проверяем новую версию приложения…";
            AppUpdateProgress = 0;
            var progress = new Progress<double>(value => AppUpdateProgress = value);
            var prepared = await _appUpdates.PrepareAsync(_latestAppRelease, progress);
            AppUpdateStatus = $"Версия {_latestAppRelease.Version} готова. Приложение перезапустится.";
            _appUpdates.StartUpdater(prepared);
            RestartRequested?.Invoke();
        }, true, message => AppUpdateStatus = message);
    }

    private async Task CheckTelegramProxyUpdatesAsync(bool automatic)
    {
        await RunBusy("Проверяем Telegram-прокси…", async () =>
        {
            TelegramProxyUpdateStatus = "Запрашиваем последний релиз tg-ws-proxy…";
            HasTelegramProxyUpdate = false;
            TelegramProxyUpdateProgress = 0;
            var release = await _telegramProxyUpdates.CheckAsync();
            SetTelegramProxyRelease(release);
            HasTelegramProxyUpdate = !_telegramProxy.IsInstalled || !_telegramProxy.IsIntegrated || UpdateService.IsNewer(release.Version, TelegramProxyCurrentVersion);
            Settings.LastTelegramProxyUpdateCheck = DateTime.UtcNow;
            Settings.LatestTelegramProxyVersion = release.Version;
            _settingsService.Save(Settings);
            TelegramProxyUpdateStatus = HasTelegramProxyUpdate ? $"Доступна версия {release.Version}." : $"Установлена последняя версия {TelegramProxyCurrentVersion}.";
            _log.Info("Telegram-прокси: " + TelegramProxyUpdateStatus);
        }, !automatic, message => TelegramProxyUpdateStatus = message);
    }

    private void SetTelegramProxyRelease(ReleaseInfo release)
    {
        _latestTelegramProxyRelease = release;
        TelegramProxyLatestVersion = release.Version;
        TelegramProxyReleaseNotes = string.IsNullOrWhiteSpace(release.Notes) ? "Автор не добавил описание релиза." : release.Notes;
    }

    private async Task InstallTelegramProxyUpdateAsync()
    {
        if (_latestTelegramProxyRelease == null || !HasTelegramProxyUpdate) return;
        await RunBusy("Обновляем Telegram-прокси…", async () =>
        {
            var wasRunning = TelegramProxyIsRunning;
            TelegramProxyUpdateStatus = "Скачиваем и проверяем интегрированный EXE-движок…";
            TelegramProxyUpdateProgress = 0;
            var progress = new Progress<double>(value => TelegramProxyUpdateProgress = value);
            await _telegramProxyUpdates.InstallAsync(_latestTelegramProxyRelease, progress, restartSettings: wasRunning ? Settings : null);
            TelegramProxyCurrentVersion = _telegramProxy.GetInstalledVersion();
            HasTelegramProxyUpdate = false;
            TelegramProxyUpdateStatus = $"Telegram-прокси {TelegramProxyCurrentVersion} установлен. Настройки и секрет сохранены.";
            _log.Info(TelegramProxyUpdateStatus);
            if (wasRunning) TelegramProxyUpdateStatus += " Прокси перезапущен.";
            RefreshRunningStatus();
        }, true, message => TelegramProxyUpdateStatus = message);
    }

    private void ReloadStrategies(string selectedFile)
    {
        SearchText = "";
        Strategies.Clear();
        FilteredStrategies.Clear();
        foreach (var strategy in _strategies.LoadStrategies()) { Strategies.Add(strategy); FilteredStrategies.Add(strategy); }
        SelectedStrategy = Strategies.FirstOrDefault(x => x.FileName.Equals(selectedFile, StringComparison.OrdinalIgnoreCase)) ?? Strategies.FirstOrDefault();
        if (SelectedStrategy != null) Settings.SelectedStrategy = SelectedStrategy.FileName;
        _settingsService.Save(Settings);
    }

    private async Task RunDiagnosticsAsync() => await RunBusy("Выполняем диагностику…", async () =>
    {
        Diagnostics.Clear();
        foreach (var item in await _diagnostics.RunAsync()) Diagnostics.Add(item);
        _log.Info("Диагностика завершена.");
    });

    private Task CheckConnectionsAsync() => RunBusy("Проверяем доступность сервисов…", RefreshConnectionsAsync);

    private async Task RefreshConnectionsAsync()
    {
        YouTubeStatus = DiscordStatus = "Проверка…";
        var youtube = DiagnosticsService.CheckConnectionAsync("YouTube");
        var discord = DiagnosticsService.CheckConnectionAsync("Discord");
        await Task.WhenAll(youtube, discord);
        YouTubeStatus = youtube.Result.Text;
        DiscordStatus = discord.Result.Text;
    }

    private async Task SaveListAsync() => await RunBusy("Сохраняем список…", async () =>
    {
        if (SelectedList == null) return;
        await File.WriteAllTextAsync(Path.Combine(_strategies.ListsPath, SelectedList.FileName), ListContent);
        _log.Info($"Сохранён {SelectedList.FileName}. Перезапустите обход для применения.");
    });

    private async Task UpdateIpSetAsync() => await RunBusy("Обновляем IPSet…", async () =>
    {
        await _strategies.UpdateIpSetAsync();
        Settings.IpSetMode = "loaded";
        _settingsService.Save(Settings);
        OnPropertyChanged(nameof(Settings));
        _log.Info("IPSet обновлён из репозитория. Перезапустите обход для применения.");
    }, true);

    private void RefreshRunningStatus()
    {
        IsRunning = _zapret.IsRunning;
        TelegramProxyIsRunning = _telegramProxy.IsRunning;
    }

    private async Task RunBusy(string text, Func<Task> action, bool showErrors = true, Action<string>? onError = null)
    {
        if (IsBusy) return;
        IsBusy = true;
        BusyText = text;
        try { await action(); }
        catch (Exception ex)
        {
            _log.Error(text + " " + ex.Message);
            onError?.Invoke("Ошибка. " + ex.Message);
            if (showErrors) ShowError("Операция не выполнена", ex);
        }
        finally { IsBusy = false; BusyText = ""; RefreshRunningStatus(); }
    }

    private void RefreshCommands()
    {
        if (StartStopCommand is null) return;
        StartStopCommand.RaiseCanExecuteChanged();
        StartAllCommand.RaiseCanExecuteChanged();
        CheckAllUpdatesCommand.RaiseCanExecuteChanged();
        OnPropertyChanged(nameof(AllAction));
        OnPropertyChanged(nameof(AllGlyph));
        RestartCommand.RaiseCanExecuteChanged();
        ApplyStrategyCommand.RaiseCanExecuteChanged();
        TelegramProxyStartStopCommand.RaiseCanExecuteChanged();
        OpenInTelegramCommand.RaiseCanExecuteChanged();
        CheckUpdatesCommand.RaiseCanExecuteChanged();
        InstallUpdateCommand.RaiseCanExecuteChanged();
        CheckAppUpdatesCommand.RaiseCanExecuteChanged();
        InstallAppUpdateCommand.RaiseCanExecuteChanged();
        CheckTelegramProxyUpdatesCommand.RaiseCanExecuteChanged();
        InstallTelegramProxyUpdateCommand.RaiseCanExecuteChanged();
        RunDiagnosticsCommand.RaiseCanExecuteChanged();
        SaveSettingsCommand.RaiseCanExecuteChanged();
        SaveListCommand.RaiseCanExecuteChanged();
        UpdateIpSetCommand.RaiseCanExecuteChanged();
        CheckConnectionsCommand.RaiseCanExecuteChanged();
    }

    private static string GetAppVersion() => System.Reflection.Assembly.GetEntryAssembly()?.GetName().Version?.ToString(3) ?? "0.0.0";
    private static void OpenUrl(string url) => Process.Start(new ProcessStartInfo(url) { UseShellExecute = true });
    internal static string DialogMessage(string message)
    {
        var lines = message.Split('\n', StringSplitOptions.RemoveEmptyEntries | StringSplitOptions.TrimEntries);
        if (lines.Length <= 8 && message.Length <= 800) return message;
        var first = lines.FirstOrDefault() ?? "";
        var last = lines.LastOrDefault() ?? "";
        var title = first.Length > 220 ? first[..220] + "…" : first;
        var reason = last.Length > 450 ? "…" + last[^450..] : last;
        return $"{title}\n…\n{reason}\n\nПодробности в журнале.";
    }

    private static void ShowError(string title, Exception ex) => System.Windows.MessageBox.Show(DialogMessage(ex.Message), title, System.Windows.MessageBoxButton.OK, System.Windows.MessageBoxImage.Error);
}
