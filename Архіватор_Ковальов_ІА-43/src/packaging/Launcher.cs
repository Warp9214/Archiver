using System;
using System.Diagnostics;
using System.IO;
using System.Windows.Forms;

internal static class Launcher
{
    [STAThread]
    private static int Main()
    {
        string folder = AppDomain.CurrentDomain.BaseDirectory;
        string java = Path.Combine(folder, "runtime", "bin", "javaw.exe");
        string jar = Path.Combine(folder, "Архіватор.jar");

        if (!File.Exists(java) || !File.Exists(jar))
        {
            MessageBox.Show("Не знайдено файли застосунку. EXE, JAR і runtime мають бути в одній папці.",
                "Архіватор", MessageBoxButtons.OK, MessageBoxIcon.Error);
            return 1;
        }

        try
        {
            var start = new ProcessStartInfo(java, "-jar \"" + jar + "\"");
            start.WorkingDirectory = folder;
            start.UseShellExecute = false;
            start.CreateNoWindow = true;
            Process.Start(start);
            return 0;
        }
        catch (Exception ex)
        {
            MessageBox.Show("Не вдалося запустити архіватор: " + ex.Message,
                "Архіватор", MessageBoxButtons.OK, MessageBoxIcon.Error);
            return 1;
        }
    }
}
