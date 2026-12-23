using System;
using System.Diagnostics;
using System.IO;
using System.Windows.Forms;

namespace ArcanaTagLauncher
{
    internal static class Program
    {
        [STAThread]
        private static int Main()
        {
            string baseDir = AppDomain.CurrentDomain.BaseDirectory.TrimEnd('\\', '/');
            string[] candidates = new[]
            {
                Path.Combine(baseDir, "应用工程"),
                baseDir,
                Directory.GetParent(baseDir) != null
                    ? Path.Combine(Directory.GetParent(baseDir).FullName, "应用工程")
                    : ""
            };

            string appRoot = "";
            string pythonw = "";
            string entryScript = "";

            foreach (string cand in candidates)
            {
                if (string.IsNullOrEmpty(cand)) continue;
                string pyw = Path.Combine(cand, "PicTagDemo", ".venv", "Scripts", "pythonw.exe");
                if (!File.Exists(pyw))
                {
                    pyw = Path.Combine(cand, "PicTagDemo", ".venv", "Scripts", "python.exe");
                }
                string entry = Path.Combine(cand, "PicTagPC", "desktop_app.py");
                if (File.Exists(pyw) && File.Exists(entry))
                {
                    appRoot = cand;
                    pythonw = pyw;
                    entryScript = entry;
                    break;
                }
            }

            if (string.IsNullOrEmpty(appRoot))
            {
                MessageBox.Show(
                    "未找到运行环境或入口脚本。\n" +
                    "请确认 ArcanaTag桌面端.exe 位于项目根目录或 应用工程 目录。",
                    "ArcanaTag 桌面端 v1.1",
                    MessageBoxButtons.OK,
                    MessageBoxIcon.Error
                );
                return 1;
            }

            try
            {
                var psi = new ProcessStartInfo
                {
                    FileName = pythonw,
                    Arguments = "\"" + entryScript + "\"",
                    WorkingDirectory = appRoot,
                    UseShellExecute = false,
                    CreateNoWindow = true,
                };
                psi.EnvironmentVariables["ARCANA_START_ID"] = Guid.NewGuid().ToString("N");
                psi.EnvironmentVariables["ARCANA_STARTED_UNIX_MS"] =
                    new DateTimeOffset(DateTime.UtcNow).ToUnixTimeMilliseconds().ToString(
                        System.Globalization.CultureInfo.InvariantCulture
                    );
                using (Process.Start(psi)) { }

                return 0;
            }
            catch (Exception ex)
            {
                MessageBox.Show(
                    "启动 ArcanaTag 桌面端失败：\n" + ex.Message,
                    "ArcanaTag 桌面端 v1.1",
                    MessageBoxButtons.OK,
                    MessageBoxIcon.Error
                );
                return 1;
            }
        }
    }
}
