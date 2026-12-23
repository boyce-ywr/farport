param([int]$Seconds = 16, [string]$Mode = 'position', [string]$Log = '')
# 远端会话里跑：全屏黑窗，每秒前 300 ms 刷白，同时出 1 kHz 测试音。
# position：画面跟着 waveOut 播放位置翻（对齐到远端音频引擎取走样本的时刻）；clock：按秒表翻（与 PR #49 相同）。
$ErrorActionPreference = 'Stop'
Add-Type -ReferencedAssemblies System.Windows.Forms, System.Drawing -TypeDefinition @'
using System;
using System.Diagnostics;
using System.Drawing;
using System.Runtime.InteropServices;
using System.Threading;
using System.Windows.Forms;
public static class Pulse {
    [StructLayout(LayoutKind.Sequential)] public struct WAVEFORMATEX { public ushort wFormatTag, nChannels; public uint nSamplesPerSec, nAvgBytesPerSec; public ushort nBlockAlign, wBitsPerSample, cbSize; }
    [StructLayout(LayoutKind.Sequential)] public struct WAVEHDR { public IntPtr lpData; public uint dwBufferLength, dwBytesRecorded; public IntPtr dwUser; public uint dwFlags, dwLoops; public IntPtr lpNext, reserved; }
    [StructLayout(LayoutKind.Explicit, Size = 12)] public struct MMTIME { [FieldOffset(0)] public uint wType; [FieldOffset(4)] public uint u; }
    [DllImport("winmm.dll")] static extern int waveOutOpen(out IntPtr h, int dev, ref WAVEFORMATEX f, IntPtr cb, IntPtr inst, int flags);
    [DllImport("winmm.dll")] static extern int waveOutPrepareHeader(IntPtr h, IntPtr hdr, int size);
    [DllImport("winmm.dll")] static extern int waveOutWrite(IntPtr h, IntPtr hdr, int size);
    [DllImport("winmm.dll")] static extern int waveOutGetPosition(IntPtr h, ref MMTIME t, int size);
    [DllImport("winmm.dll")] static extern int waveOutReset(IntPtr h);
    [DllImport("winmm.dll")] static extern int waveOutUnprepareHeader(IntPtr h, IntPtr hdr, int size);
    [DllImport("winmm.dll")] static extern int waveOutClose(IntPtr h);
    [DllImport("winmm.dll")] static extern int timeBeginPeriod(int ms);
    const int Rate = 44100, PulseFrames = 13230;

    static short[] Samples(int seconds) {
        var s = new short[Rate * seconds * 2];
        for (int sec = 1; sec < seconds; sec++)
            for (int i = 0; i < PulseFrames; i++) {
                short v = (short)(12000 * Math.Sin(2 * Math.PI * 1000 * i / Rate));
                int at = (sec * Rate + i) * 2; s[at] = v; s[at + 1] = v;
            }
        return s;
    }

    static Form form;
    static void Paint(bool white) {
        try { using (var g = Graphics.FromHwnd(form.Handle)) g.Clear(white ? Color.White : Color.Black); } catch { }
    }

    public static void Run(int seconds, string mode, string log) {
        timeBeginPeriod(1);
        form = new Form { FormBorderStyle = FormBorderStyle.None, WindowState = FormWindowState.Maximized, BackColor = Color.Black, TopMost = true, ShowInTaskbar = false };
        var worker = new Thread(() => {
            Thread.Sleep(1500);
            var samples = Samples(seconds);
            var flips = new System.Text.StringBuilder();
            var watch = Stopwatch.StartNew();
            if (mode == "clock") {
                var bytes = new byte[44 + samples.Length * 2];
                var wav = new System.IO.MemoryStream(bytes);
                var w = new System.IO.BinaryWriter(wav);
                w.Write(new char[] { 'R', 'I', 'F', 'F' }); w.Write(36 + samples.Length * 2); w.Write(new char[] { 'W', 'A', 'V', 'E', 'f', 'm', 't', ' ' });
                w.Write(16); w.Write((short)1); w.Write((short)2); w.Write(Rate); w.Write(Rate * 4); w.Write((short)4); w.Write((short)16);
                w.Write(new char[] { 'd', 'a', 't', 'a' }); w.Write(samples.Length * 2);
                foreach (var v in samples) w.Write(v);
                wav.Position = 0;
                var player = new System.Media.SoundPlayer(wav); player.Load();
                player.Play(); watch.Restart();
                bool white = false;
                while (watch.ElapsedMilliseconds < seconds * 1000) {
                    long ms = watch.ElapsedMilliseconds;
                    bool want = ms >= 1000 && ms % 1000 < 300;
                    if (want != white) { white = want; Paint(white); flips.AppendLine("flip," + ms + "," + white); }
                    Thread.Sleep(1);
                }
                player.Stop();
            } else {
                var fmt = new WAVEFORMATEX { wFormatTag = 1, nChannels = 2, nSamplesPerSec = Rate, nAvgBytesPerSec = Rate * 4, nBlockAlign = 4, wBitsPerSample = 16 };
                IntPtr h; int r = waveOutOpen(out h, -1, ref fmt, IntPtr.Zero, IntPtr.Zero, 0);
                if (r != 0) { flips.AppendLine("waveOutOpen " + r); }
                var data = Marshal.AllocHGlobal(samples.Length * 2); Marshal.Copy(samples, 0, data, samples.Length);
                var hdr = new WAVEHDR { lpData = data, dwBufferLength = (uint)(samples.Length * 2) };
                int hs = Marshal.SizeOf(typeof(WAVEHDR)); var ph = Marshal.AllocHGlobal(hs); Marshal.StructureToPtr(hdr, ph, false);
                waveOutPrepareHeader(h, ph, hs); waveOutWrite(h, ph, hs); watch.Restart();
                bool white = false; var t = new MMTIME { wType = 2 };
                while (true) {
                    t.wType = 2; waveOutGetPosition(h, ref t, 12);
                    long pos = t.u;
                    if (pos >= (long)Rate * seconds - 100 || watch.ElapsedMilliseconds > seconds * 1000 + 3000) break;
                    bool want = pos >= Rate && pos % Rate < PulseFrames;
                    if (want != white) { white = want; Paint(white); flips.AppendLine("flip," + watch.ElapsedMilliseconds + "," + pos + "," + white); }
                    Thread.Sleep(1);
                }
                waveOutReset(h); waveOutUnprepareHeader(h, ph, hs); waveOutClose(h);
            }
            if (log != "") System.IO.File.WriteAllText(log, flips.ToString());
            form.BeginInvoke(new Action(() => form.Close()));
        });
        form.Shown += (o, e) => worker.Start();
        Application.Run(form);
    }
}
'@
[Pulse]::Run($Seconds, $Mode, $Log)
