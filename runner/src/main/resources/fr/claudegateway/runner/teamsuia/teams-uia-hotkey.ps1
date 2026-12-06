# F-283 / SF-283-04 — Raccourci clavier global « envoyer la conversation Teams au sujet ».
# Lancé et supervisé par le runner. N'écoute QUE la combinaison demandée (RegisterHotKey) : aucun autre
# appui n'est vu, rien n'est enregistré. Sortie : « READY », « HOTKEY » à chaque appui, « ALIVE » toutes les
# 30 s (si le runner est parti, l'écriture échoue et le script s'arrête), ou « CGERR:<code>:<message> ».
$ErrorActionPreference = 'Stop'
$Modifiers = __MODIFIERS__
$Key = __KEY__
try {
  Add-Type -ErrorAction Stop -TypeDefinition @'
using System;
using System.Runtime.InteropServices;
public static class CgTeamsHotkey {
  [StructLayout(LayoutKind.Sequential)]
  public struct MSG { public IntPtr hwnd; public uint message; public IntPtr wParam; public IntPtr lParam; public uint time; public int x; public int y; }
  [DllImport("user32.dll")] public static extern bool RegisterHotKey(IntPtr hWnd, int id, uint modifiers, uint vk);
  [DllImport("user32.dll")] public static extern bool UnregisterHotKey(IntPtr hWnd, int id);
  [DllImport("user32.dll")] public static extern bool PeekMessage(out MSG msg, IntPtr hWnd, uint min, uint max, uint remove);
}
'@
} catch {
  [Console]::Out.WriteLine('CGERR:hotkey_failed:compilation refusée par le poste')
  exit 2
}
# MOD_NOREPEAT (0x4000) : un appui maintenu ne déclenche qu'une fois.
if (-not [CgTeamsHotkey]::RegisterHotKey([IntPtr]::Zero, 283, [uint32]($Modifiers -bor 0x4000), [uint32]$Key)) {
  [Console]::Out.WriteLine('CGERR:hotkey_taken:combinaison déjà prise par une autre application')
  exit 2
}
try {
  [Console]::Out.WriteLine('READY')
  [Console]::Out.Flush()
  $msg = New-Object CgTeamsHotkey+MSG
  $watch = [Diagnostics.Stopwatch]::StartNew()
  while ($true) {
    while ([CgTeamsHotkey]::PeekMessage([ref]$msg, [IntPtr]::Zero, 0x0312, 0x0312, 1)) {
      [Console]::Out.WriteLine('HOTKEY')
      [Console]::Out.Flush()
    }
    if ($watch.ElapsedMilliseconds -ge 30000) {
      [Console]::Out.WriteLine('ALIVE')
      [Console]::Out.Flush()
      $watch.Restart()
    }
    Start-Sleep -Milliseconds 50
  }
} finally {
  [void][CgTeamsHotkey]::UnregisterHotKey([IntPtr]::Zero, 283)
}
