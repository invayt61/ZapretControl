using System.Diagnostics;
using System.Globalization;
using System.Text;
using System.Text.RegularExpressions;

namespace ZapretControl.Services;

public sealed record ProcessResult(int ExitCode, string Output)
{
    public bool Success => ExitCode == 0;
}

public static class ProcessRunner
{
    static ProcessRunner() => Encoding.RegisterProvider(CodePagesEncodingProvider.Instance);

    // sc.exe query prints TYPE, then STATE. SERVICE_RUNNING is 4 in every locale.
    public static bool ServiceIsRunning(ProcessResult result) => result.Success &&
        Regex.Matches(result.Output, @"(?m)^[ \t]*[^:\r\n]+:[ \t]+(\d+)\b").Skip(1).FirstOrDefault()?.Groups[1].Value == "4";

    public static async Task<ProcessResult> RunAsync(string fileName, params string[] arguments)
    {
        var encoding = Encoding.GetEncoding(CultureInfo.CurrentCulture.TextInfo.OEMCodePage);
        var startInfo = new ProcessStartInfo
        {
            FileName = System.IO.Path.Combine(Environment.SystemDirectory, fileName),
            UseShellExecute = false,
            CreateNoWindow = true,
            RedirectStandardOutput = true,
            RedirectStandardError = true,
            StandardOutputEncoding = encoding,
            StandardErrorEncoding = encoding
        };
        foreach (var argument in arguments) startInfo.ArgumentList.Add(argument);
        using var process = Process.Start(startInfo) ?? throw new InvalidOperationException($"Не удалось запустить {fileName}.");
        var outputTask = process.StandardOutput.ReadToEndAsync();
        var errorTask = process.StandardError.ReadToEndAsync();
        await process.WaitForExitAsync();
        var output = (await outputTask + Environment.NewLine + await errorTask).Trim();
        return new ProcessResult(process.ExitCode, output);
    }
}
