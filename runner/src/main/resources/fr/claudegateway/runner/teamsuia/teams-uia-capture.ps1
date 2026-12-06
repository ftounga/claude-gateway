# F-283 / SF-283-02 — Capture de la fenêtre Teams (pour les images d'un message, illisibles par l'accessibilité).
# LECTURE SEULE : ne clique rien, ne met pas Teams au premier plan, n'écrit aucun fichier.
# Sortie : « CGIMG:<largeur>:<hauteur>:<base64 JPEG> », ou « CGERR:<code>:<message> ».
$ErrorActionPreference = 'Stop'
$MaxWidth = 1600
$MaxBytes = 614400
function Fail([string]$code, [string]$message) {
  [Console]::Out.WriteLine('CGERR:' + $code + ':' + $message)
  exit 2
}
try {
  Add-Type -AssemblyName System.Drawing
} catch {
  Fail 'uia_failed' ("System.Drawing indisponible : " + $_.Exception.Message)
}
$procs = @(Get-Process -Name 'ms-teams', 'Teams' -ErrorAction SilentlyContinue |
    Where-Object { $_.MainWindowHandle -ne [IntPtr]::Zero })
if ($procs.Count -eq 0) { Fail 'teams_closed' 'aucune fenêtre ms-teams ou Teams' }
$handle = $procs[0].MainWindowHandle

$native = $true
try {
  Add-Type -ErrorAction Stop -TypeDefinition @'
using System;
using System.Runtime.InteropServices;
public static class CgTeamsWindow {
  [StructLayout(LayoutKind.Sequential)] public struct RECT { public int Left; public int Top; public int Right; public int Bottom; }
  [DllImport("user32.dll")] public static extern bool GetWindowRect(IntPtr hWnd, out RECT rect);
  [DllImport("user32.dll")] public static extern bool IsIconic(IntPtr hWnd);
  [DllImport("user32.dll")] public static extern bool PrintWindow(IntPtr hWnd, IntPtr hdc, uint flags);
}
'@
} catch { $native = $false }

if ($native) {
  if ([CgTeamsWindow]::IsIconic($handle)) { Fail 'teams_minimized' 'fenêtre Teams réduite' }
  $rect = New-Object CgTeamsWindow+RECT
  [void][CgTeamsWindow]::GetWindowRect($handle, [ref]$rect)
  $left = $rect.Left; $top = $rect.Top; $width = $rect.Right - $rect.Left; $height = $rect.Bottom - $rect.Top
} else {
  # Repli sans compilation (politique du poste) : le rectangle donné par l'accessibilité.
  Add-Type -AssemblyName UIAutomationClient, UIAutomationTypes
  $box = [System.Windows.Automation.AutomationElement]::FromHandle($handle).Current.BoundingRectangle
  $left = [int]$box.Left; $top = [int]$box.Top; $width = [int]$box.Width; $height = [int]$box.Height
}
if ($width -le 0 -or $height -le 0 -or $left -le -30000) { Fail 'teams_minimized' 'fenêtre Teams réduite ou hors écran' }

$bitmap = New-Object System.Drawing.Bitmap $width, $height
$graphics = [System.Drawing.Graphics]::FromImage($bitmap)
$printed = $false
if ($native) {
  $hdc = $graphics.GetHdc()
  try { $printed = [CgTeamsWindow]::PrintWindow($handle, $hdc, 2) } finally { $graphics.ReleaseHdc($hdc) }
}
if (-not $printed) {
  $graphics.CopyFromScreen($left, $top, 0, 0, $bitmap.Size)
}
$graphics.Dispose()

if ($width -gt $MaxWidth) {
  $scaledHeight = [int]([double]$height * $MaxWidth / $width)
  $scaled = New-Object System.Drawing.Bitmap $bitmap, $MaxWidth, $scaledHeight
  $bitmap.Dispose()
  $bitmap = $scaled
}
$codec = [System.Drawing.Imaging.ImageCodecInfo]::GetImageEncoders() | Where-Object { $_.MimeType -eq 'image/jpeg' }
$bytes = $null
foreach ($quality in 80, 65, 50, 35) {
  $parameters = New-Object System.Drawing.Imaging.EncoderParameters 1
  $parameters.Param[0] = New-Object System.Drawing.Imaging.EncoderParameter ([System.Drawing.Imaging.Encoder]::Quality), ([long]$quality)
  $stream = New-Object System.IO.MemoryStream
  $bitmap.Save($stream, $codec, $parameters)
  $bytes = $stream.ToArray()
  $stream.Dispose()
  if ($bytes.Length -le $MaxBytes) { break }
}
$outWidth = $bitmap.Width; $outHeight = $bitmap.Height
$bitmap.Dispose()
if ($bytes.Length -gt $MaxBytes) { Fail 'capture_too_large' 'capture trop lourde' }
[Console]::Out.WriteLine('CGIMG:' + $outWidth + ':' + $outHeight + ':' + [Convert]::ToBase64String($bytes))
