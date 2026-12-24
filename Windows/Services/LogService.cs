using System.Collections.ObjectModel;
using System.IO;
using System.Text.RegularExpressions;
using System.Windows;

namespace ZapretControl.Services;

public sealed class LogService
{
    private readonly string _logFile;
    private static readonly Regex Sensitive = new(@"tg://proxy\?\S+|\bsecret\s*[:=]\s*\S+", RegexOptions.IgnoreCase | RegexOptions.Compiled);

    public LogService(string? directory = null)
    {
        directory ??= Path.Combine(Environment.GetFolderPath(Environment.SpecialFolder.LocalApplicationData), "ZapretControl", "logs");
        Directory.CreateDirectory(directory);
        _logFile = Path.Combine(directory, $"ZapretControl-{DateTime.Now:yyyyMMdd}.log");
    }

    public ObservableCollection<string> Entries { get; } = new();

    public void Info(string message) => Write("INFO", message);
    public void Error(string message) => Write("ERROR", message);

    private void Write(string level, string message)
    {
        message = Sensitive.Replace(message, "[скрыто]");
        var line = $"[{DateTime.Now:HH:mm:ss}] {message}";
        try { File.AppendAllText(_logFile, $"{DateTime.Now:yyyy-MM-dd HH:mm:ss} {level} {message}{Environment.NewLine}"); } catch { }
        var add = () =>
        {
            if (Entries.Count >= 1000) Entries.RemoveAt(0);
            Entries.Add(line);
        };
        if (System.Windows.Application.Current?.Dispatcher.CheckAccess() == true) add();
        else System.Windows.Application.Current?.Dispatcher.BeginInvoke(add);
    }
}
