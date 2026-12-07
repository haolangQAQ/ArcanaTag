using System;
using System.Diagnostics;
using System.IO;
using System.Windows.Forms;

namespace PicTagLauncher
{
    internal static class Program
    {
        [STAThread]
        private static int Main()
        {
            string baseDir = AppDomain.CurrentDomain.BaseDirectory.TrimEnd('\\', '/');
            string pythonw = Path.Combine(baseDir, "PicTagDemo", ".venv", "Scripts", "pythonw.exe");
            if (!File.Exists(pythonw))
            {
                pythonw = Path.Combine(baseDir, "PicTagDemo", ".venv", "Scripts", "python.exe");
            }
            string entryScript = Path.Combine(baseDir, "PicTagPC", "desktop_app.py");

            if (!File.Exists(pythonw) || !File.Exists(entryScript))
            {
                MessageBox.Show(
                    "未找到运行环境或入口脚本：\n" +
                    pythonw + "\n" + entryScript +
                    "\n\n请确认 PicTag电脑打标端.exe 位于 pictag 根目录。",
                    "PicTag 电脑打标端",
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
                    WorkingDirectory = baseDir,
                    UseShellExecute = false,
                    CreateNoWindow = true,
                };
                Process.Start(psi);
                return 0;
            }
            catch (Exception ex)
            {
                MessageBox.Show(
                    "启动 PicTag 电脑打标端失败：\n" + ex.Message,
                    "PicTag 电脑打标端",
                    MessageBoxButtons.OK,
                    MessageBoxIcon.Error
                );
                return 1;
            }
        }
    }
}
