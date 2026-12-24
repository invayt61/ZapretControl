using ZapretControl.ViewModels;

namespace ZapretControl.Models;

public sealed class AppSettings : ViewModelBase
{
    private string _gameFilter = "all";
    private string _ipSetMode = "loaded";
    private bool _autoStart;
    private bool _checkForUpdates = true;
    private bool _autoInstallUpdates = true;

    public string SelectedStrategy { get; set; } = "general.bat";
    public string Theme { get; set; } = "Light";
    public string GameFilter { get => _gameFilter; set => SetProperty(ref _gameFilter, value); }
    public string GameTcpPorts { get; set; } = "1024-65535";
    public string GameUdpPorts { get; set; } = "1024-65535";
    public string IpSetMode { get => _ipSetMode; set => SetProperty(ref _ipSetMode, value); }
    public string YoutubeWsMode { get; set; } = "ws-disorder";
    public bool AutoStart { get => _autoStart; set => SetProperty(ref _autoStart, value); }
    public int TelegramProxyPort { get; set; } = 1443;
    public bool TelegramProxyAutoStart { get; set; }
    public bool CheckForUpdates { get => _checkForUpdates; set => SetProperty(ref _checkForUpdates, value); }
    public bool AutoInstallUpdates { get => _autoInstallUpdates; set => SetProperty(ref _autoInstallUpdates, value); }
    public DateTime? LastUpdateCheck { get; set; }
    public string? LatestVersion { get; set; }
    public DateTime? LastTelegramProxyUpdateCheck { get; set; }
    public string? LatestTelegramProxyVersion { get; set; }
    public DateTime? LastAppUpdateCheck { get; set; }
    public string? LatestAppVersion { get; set; }
}
