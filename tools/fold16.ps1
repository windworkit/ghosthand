# Starts the test emulator fold16 (unless it runs) and puts its window fully on the main screen, at the right.
# The window is taller than most screens, and the emulator then opens it above the top edge.
param([switch]$ShowOnly)
Add-Type -AssemblyName System.Windows.Forms
Add-Type @'
using System; using System.Text; using System.Runtime.InteropServices;
public class EmuWin {
  public delegate bool P(IntPtr h, IntPtr l);
  [DllImport("user32.dll")] public static extern bool EnumWindows(P p, IntPtr l);
  [DllImport("user32.dll")] public static extern int GetWindowText(IntPtr h, StringBuilder s, int n);
  [DllImport("user32.dll")] public static extern bool IsWindowVisible(IntPtr h);
  [DllImport("user32.dll")] public static extern bool ShowWindow(IntPtr h, int c);
  [DllImport("user32.dll")] public static extern bool GetWindowRect(IntPtr h, out R r);
  [DllImport("user32.dll")] public static extern bool SetWindowPos(IntPtr h, IntPtr a, int x, int y, int w, int t, uint f);
  public struct R { public int L, T, Ri, B; }
  public static IntPtr Find(string title) { IntPtr f = IntPtr.Zero; EnumWindows((h, l) => { var s = new StringBuilder(200); GetWindowText(h, s, 200);
    if (IsWindowVisible(h) && s.ToString().StartsWith(title)) { f = h; return false; } return true; }, IntPtr.Zero); return f; }
}
'@
# The feature keeps the emulator's graphics driver from crashing the game when its descriptor pool runs out.
$sdk = "$env:LOCALAPPDATA\Android\Sdk"
if (-not $ShowOnly -and [EmuWin]::Find('Android Emulator - fold16') -eq [IntPtr]::Zero) {
  Start-Process "$sdk\emulator\emulator.exe" -ArgumentList '-avd fold16 -port 5586 -no-snapshot -no-boot-anim -gpu host -memory 7168 -feature VulkanBatchedDescriptorSetUpdate' -WindowStyle Hidden
}
$h = [IntPtr]::Zero
for ($i = 0; $i -lt 60 -and $h -eq [IntPtr]::Zero; $i++) { $h = [EmuWin]::Find('Android Emulator - fold16'); if ($h -eq [IntPtr]::Zero) { Start-Sleep 1 } }
if ($h -eq [IntPtr]::Zero) { 'No emulator window'; exit 1 }
$a = [System.Windows.Forms.Screen]::PrimaryScreen.WorkingArea
[void][EmuWin]::ShowWindow($h, 4)
$r = New-Object EmuWin+R
# The emulator corrects its own size and place for a moment after opening.
for ($i = 0; $i -lt 3; $i++) {
  [void][EmuWin]::GetWindowRect($h, [ref]$r)
  $t = [Math]::Min($r.B - $r.T, $a.Height - 12); $w = [int](($r.Ri - $r.L) * $t / ($r.B - $r.T))
  # 0x14: neither in front of other windows nor taking the keyboard. 64: room for its button bar.
  [void][EmuWin]::SetWindowPos($h, [IntPtr]::Zero, $a.Right - $w - 64, $a.Top + 4, $w, $t, 0x14)
  Start-Sleep 1
}
[void][EmuWin]::GetWindowRect($h, [ref]$r)
"window $($r.L),$($r.T) to $($r.Ri),$($r.B) on a screen of $($a.Width)x$($a.Height)"
