using System.ComponentModel;
using System.Windows;
using System.Windows.Controls;
using System.Windows.Input;
using System.Windows.Controls.Primitives;
using System.Windows.Threading;
using System.Windows.Media.Animation;
using ScaleTransform = System.Windows.Media.ScaleTransform;
using TranslateTransform = System.Windows.Media.TranslateTransform;
using ZapretControl.ViewModels;
using Forms = System.Windows.Forms;
using Drawing = System.Drawing;

namespace ZapretControl;

public partial class MainWindow : Window
{
    private readonly MainViewModel _viewModel;
    private Forms.NotifyIcon? _trayIcon;
    private Forms.ContextMenuStrip? _trayMenu;
    private Forms.ToolStripMenuItem? _trayToggleAll;
    private Forms.ToolStripMenuItem? _trayToggleZapret;
    private Forms.ToolStripMenuItem? _trayToggleProxy;
    private Forms.ToolStripMenuItem? _trayConnect;
    private bool _allowClose;
    private bool _trayHintShown;

    private readonly DispatcherTimer _clock = new() { Interval = TimeSpan.FromSeconds(10) };
    private readonly bool _animate;
    private static readonly string[] Titles = { "Zapret Control", "Стратегии", "Списки", "Обновления", "Диагностика", "Настройки", "Журнал", "Telegram" };
    private static readonly string[] Tips =
    {
        "Привет! Нажми на значок, чтобы открыть окно.",
        "Клавиша Esc вернёт тебя на рабочий стол.",
        "Потяни за полосатый заголовок, чтобы сдвинуть окно.",
        "Нажми на имя стратегии, чтобы выбрать другую.",
        "В «Диагностике» можно проверить подключение."
    };
    private int _tip;

    public MainWindow(bool initialize = true, bool enableTray = true)
    {
        _animate = initialize;
        InitializeComponent();
        _viewModel = new MainViewModel();
        DataContext = _viewModel;
        ApplyAppearance(_viewModel.Settings.Theme);
        ShowPage();
        Clock.Text = DateTime.Now.ToString("HH:mm");
        _clock.Tick += (_, _) => Clock.Text = DateTime.Now.ToString("HH:mm");
        IsVisibleChanged += (_, _) => _clock.IsEnabled = IsVisible;
        _viewModel.PropertyChanged += (_, e) =>
        {
            if (e.PropertyName != nameof(MainViewModel.CurrentPage)) return;
            if (_viewModel.CurrentPage == 1 && StrategyList.SelectedItem != null)
                Dispatcher.InvokeAsync(() =>
                {
                    if (StrategyList.SelectedItem != null) StrategyList.ScrollIntoView(StrategyList.SelectedItem);
                });
            ShowPage();
        };
        _viewModel.Log.Entries.CollectionChanged += (_, _) =>
        {
            if (Events.Items.Count > 0 && _viewModel.CurrentPage == 6) Events.ScrollIntoView(Events.Items[^1]);
        };
        AddHandler(System.Windows.Controls.Primitives.ButtonBase.ClickEvent, new RoutedEventHandler(AnimateButton), true);
        _viewModel.RestartRequested += () =>
        {
            _allowClose = true;
            System.Windows.Application.Current.Shutdown();
        };
        if (enableTray) InitializeTray();
        if (initialize) Loaded += async (_, _) => await InitializeAsync();
    }

    internal void ApplyAppearance(string theme)
    {
        if (theme is not ("Light" or "Graphite" or "Lavender")) theme = "Light";
        var resources = System.Windows.Application.Current.Resources.MergedDictionaries;
        var source = new Uri($"Themes/{theme}.xaml", UriKind.Relative);
        if (resources[0].Source != source) resources[0] = new ResourceDictionary { Source = source };
    }

    private void Navigate(object sender, RoutedEventArgs e)
    {
        var value = sender switch
        {
            System.Windows.Controls.Button b => b.CommandParameter,
            System.Windows.Controls.MenuItem m => m.CommandParameter,
            _ => null
        };
        if (!int.TryParse(value?.ToString(), out var page)) return;
        if (_viewModel.CurrentPage == page) ShowPage();
        else _viewModel.CurrentPage = page;
    }

    private void ShowPage()
    {
        int page = _viewModel.CurrentPage;
        if (page < 0 || page >= Titles.Length)
        {
            PanelFrame.Visibility = Visibility.Collapsed;
            return;
        }
        PanelFrame.Visibility = Visibility.Visible;
        Caption.Text = Titles[page];
        PanelFrame.MaxWidth = page is 0 or 7 ? 570 : 970;
        PanelFrame.MaxHeight = page switch { 0 => 254, 7 => 328, _ => 740 };
        PlacePanel();
        if (page == 6 && Events.Items.Count > 0) Events.ScrollIntoView(Events.Items[^1]);
        if (!_animate || !_viewModel.MotionEnabled || !IsVisible) return;
        var zoom = new ScaleTransform();
        var effect = new DoubleAnimation(.91, 1, TimeSpan.FromMilliseconds(190))
        {
            EasingFunction = new CubicEase { EasingMode = EasingMode.EaseOut }, FillBehavior = FillBehavior.Stop
        };
        PanelSurface.RenderTransform = zoom;
        zoom.BeginAnimation(ScaleTransform.ScaleXProperty, effect);
        zoom.BeginAnimation(ScaleTransform.ScaleYProperty, effect);
        PanelFrame.BeginAnimation(OpacityProperty, new DoubleAnimation(.45, 1, TimeSpan.FromMilliseconds(130)) { FillBehavior = FillBehavior.Stop });
    }

    private void DeskResized(object sender, SizeChangedEventArgs e) => PlacePanel();
    private void PlacePanel()
    {
        if (_viewModel == null) return;
        double width = Desk.ActualWidth, height = Desk.ActualHeight;
        bool home = _viewModel.CurrentPage == 0;
        Buddy.Width = Buddy.Height = home && height < 575 ? 50 : 88;
        double left = (width - PanelFrame.MaxWidth) / 2;
        double top = (height - PanelFrame.MaxHeight) / 2;
        // Leave the two icons on the second row accessible at normal window sizes.
        Position.X = home && top < 280 ? Math.Round(Math.Clamp(width * .25 + 67 - left, 0, Math.Max(0,left - 8))) : 0;
        Position.Y = home ? Math.Round(Math.Max(0, 149 - top)) : 0;
    }

    private void MovePanel(object sender, DragDeltaEventArgs e)
    {
        double x = Math.Max(0, (Desk.ActualWidth - PanelFrame.ActualWidth) / 2 - 5);
        double y = Math.Max(0, (Desk.ActualHeight - PanelFrame.ActualHeight) / 2 - 5);
        Position.X = Math.Clamp(Position.X + e.HorizontalChange, -x, x);
        Position.Y = Math.Clamp(Position.Y + e.VerticalChange, -y, y);
    }

    private void CenterPanel(object sender, RoutedEventArgs e) => Position.X = Position.Y = 0;
    private void ClosePanel(object sender, RoutedEventArgs e) => _viewModel.CurrentPage = -1;
    private void Exit_Click(object sender, RoutedEventArgs e) => ExitFromTray();
    private void ChangeWallpaper(object sender, RoutedEventArgs e) =>
        AppearancePicker.SelectedIndex = (AppearancePicker.SelectedIndex + 1) % AppearancePicker.Items.Count;
    private void DesktopKeyDown(object sender, System.Windows.Input.KeyEventArgs e)
    {
        if (e.Key != Key.Escape || e.Handled) return;
        ClosePanel(sender, e);
        e.Handled = true;
    }

    private void NextHint(object sender, RoutedEventArgs e)
    {
        _tip = (_tip + 1) % Tips.Length;
        HintText.Text = Tips[_tip];
        if (!_viewModel.MotionEnabled) return;
        var bounce = new TranslateTransform();
        Buddy.RenderTransform = bounce;
        bounce.BeginAnimation(TranslateTransform.YProperty, new DoubleAnimation(0, -8, TimeSpan.FromMilliseconds(115))
        {
            EasingFunction = new QuadraticEase { EasingMode = EasingMode.EaseOut },
            AutoReverse = true, FillBehavior = FillBehavior.Stop
        });
    }

    private void AppearanceChanged(object sender, SelectionChangedEventArgs e)
    {
        if (!_animate || !IsLoaded || AppearancePicker.SelectedValue is not string theme) return;
        ApplyAppearance(theme);
        _viewModel.SaveTheme(theme);
    }

    private void AnimateButton(object sender, RoutedEventArgs e)
    {
        if (!_viewModel.MotionEnabled || e.OriginalSource is not System.Windows.Controls.Button button) return;
        var transform = new ScaleTransform();
        button.RenderTransformOrigin = new System.Windows.Point(.5, .5);
        button.RenderTransform = transform;
        var spring = new DoubleAnimation(.95, 1, TimeSpan.FromMilliseconds(240))
        {
            EasingFunction = new BackEase { Amplitude = .5, EasingMode = EasingMode.EaseOut }, FillBehavior = FillBehavior.Stop
        };
        transform.BeginAnimation(ScaleTransform.ScaleXProperty, spring);
        transform.BeginAnimation(ScaleTransform.ScaleYProperty, spring);
    }

    private Task? _initialization;
    internal Task InitializeAsync() => _initialization ??= _viewModel.InitializeAsync();

    private void InitializeTray()
    {
        _trayMenu = new Forms.ContextMenuStrip();
        _trayMenu.Items.Add("Открыть Zapret Control", null, (_, _) => RestoreFromTray());
        _trayMenu.Items.Add(new Forms.ToolStripSeparator());

        _trayToggleAll = new Forms.ToolStripMenuItem();
        _trayToggleAll.Click += async (_, _) => await _viewModel.ToggleAllAsync();
        _trayMenu.Items.Add(_trayToggleAll);
        _trayToggleZapret = new Forms.ToolStripMenuItem();
        _trayToggleZapret.Click += (_, _) => _viewModel.StartStopCommand.Execute(null);
        _trayMenu.Items.Add(_trayToggleZapret);
        _trayToggleProxy = new Forms.ToolStripMenuItem();
        _trayToggleProxy.Click += (_, _) => _viewModel.TelegramProxyStartStopCommand.Execute(null);
        _trayMenu.Items.Add(_trayToggleProxy);
        _trayConnect = new Forms.ToolStripMenuItem("Подключить Telegram");
        _trayConnect.Click += (_, _) => _viewModel.OpenInTelegramCommand.Execute(null);
        _trayMenu.Items.Add(_trayConnect);

        _trayMenu.Items.Add(new Forms.ToolStripSeparator());
        _trayMenu.Items.Add("Закрыть полностью", null, (_, _) => ExitFromTray());
        _trayMenu.Opening += (_, _) => UpdateTrayMenu();
        var processPath = Environment.ProcessPath;
        var icon = processPath == null ? Drawing.SystemIcons.Application : Drawing.Icon.ExtractAssociatedIcon(processPath) ?? Drawing.SystemIcons.Application;
        _trayIcon = new Forms.NotifyIcon
        {
            Icon = icon,
            Text = "Zapret Control — обход и Telegram-прокси",
            ContextMenuStrip = _trayMenu,
            Visible = true
        };
        _trayIcon.DoubleClick += (_, _) => RestoreFromTray();
        UpdateTrayMenu();
    }

    private void UpdateTrayMenu()
    {
        if (_trayToggleAll == null || _trayToggleZapret == null || _trayToggleProxy == null || _trayConnect == null) return;
        _trayToggleAll.Text = _viewModel.IsRunning || _viewModel.TelegramProxyIsRunning ? "Остановить всё" : "Запустить всё";
        _trayToggleZapret.Text = _viewModel.IsRunning ? "Остановить обход" : "Запустить обход";
        _trayToggleProxy.Text = _viewModel.TelegramProxyIsRunning ? "Остановить Telegram-прокси" : "Запустить Telegram-прокси";
        _trayToggleAll.Enabled = _trayToggleZapret.Enabled = _trayToggleProxy.Enabled = !_viewModel.IsBusy;
        _trayConnect.Enabled = !_viewModel.IsBusy && _viewModel.TelegramProxyIsRunning;
    }

    internal void RestoreFromTray()
    {
        if (!IsVisible) Show();
        if (WindowState == WindowState.Minimized) WindowState = WindowState.Normal;
        Activate();
        Topmost = true;
        Topmost = false;
        Focus();
    }

    private void HideToTray()
    {
        if (_trayIcon == null) return;
        Hide();
        if (_trayHintShown) return;
        _trayHintShown = true;
        _trayIcon.ShowBalloonTip(4000, "Zapret Control свёрнут в трей", "Для полного выхода нажмите правой кнопкой по значку в трее и выберите «Закрыть полностью».", Forms.ToolTipIcon.Info);
    }

    internal void ExitFromTray()
    {
        if (!_allowClose && _viewModel.IsBusy)
        {
            RestoreFromTray();
            return;
        }
        _allowClose = true;
        Close();
    }

    private void TitleBar_MouseLeftButtonDown(object sender, MouseButtonEventArgs e)
    {
        if (e.ClickCount == 2) WindowState = WindowState == WindowState.Maximized ? WindowState.Normal : WindowState.Maximized;
        else DragMove();
    }

    private void Minimize_Click(object sender, RoutedEventArgs e) => WindowState = WindowState.Minimized;
    private void Maximize_Click(object sender, RoutedEventArgs e) => WindowState = WindowState == WindowState.Maximized ? WindowState.Normal : WindowState.Maximized;
    private void Close_Click(object sender, RoutedEventArgs e) => Close();

    protected override void OnClosing(CancelEventArgs e)
    {
        if (!_allowClose && _viewModel.IsBusy)
        {
            System.Windows.MessageBox.Show("Дождитесь завершения текущей операции.", "Zapret Control", System.Windows.MessageBoxButton.OK, System.Windows.MessageBoxImage.Information);
            e.Cancel = true;
            return;
        }
        if (!_allowClose && _trayIcon != null)
        {
            e.Cancel = true;
            HideToTray();
            return;
        }
        base.OnClosing(e);
    }

    protected override void OnClosed(EventArgs e)
    {
        if (_trayIcon != null)
        {
            _trayIcon.Visible = false;
            _trayIcon.Dispose();
        }
        _clock.Stop();
        _trayMenu?.Dispose();
        base.OnClosed(e);
    }
}
