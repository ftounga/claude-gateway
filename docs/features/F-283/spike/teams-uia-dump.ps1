# F-283 — Essai : Teams est-il lisible par l'accessibilité Windows (UI Automation) ?
# Lecture seule. Ne clique rien, n'envoie rien, n'écrit qu'un fichier texte local.
# Usage (PowerShell, session utilisateur, Teams ouvert sur une conversation) :
#   powershell -ExecutionPolicy Bypass -File teams-uia-dump.ps1 -Needle "un mot d'un message visible"
param(
  [string]$Needle = "",
  [int]$MaxDepth = 60,
  [int]$MaxNodes = 30000,
  [string]$Out = "$env:USERPROFILE\Desktop\teams-uia.txt"
)
Add-Type -AssemblyName UIAutomationClient, UIAutomationTypes

$procs = Get-Process -Name 'ms-teams','Teams' -ErrorAction SilentlyContinue |
         Where-Object { $_.MainWindowHandle -ne 0 }
if (-not $procs) { Write-Host "ECHEC : aucune fenêtre Teams (processus ms-teams ou Teams) trouvée."; exit 1 }
$proc = $procs[0]

$walker = [System.Windows.Automation.TreeWalker]::RawViewWalker
$script:lines = New-Object System.Collections.Generic.List[string]
$script:count = 0

function Walk($el, [int]$d) {
  if ($script:count -ge $MaxNodes -or $d -gt $MaxDepth) { return }
  $script:count++
  try {
    $c = $el.Current
    $name = [string]$c.Name
    if ($name.Length -gt 400) { $name = $name.Substring(0, 400) + '…' }
    $type = $c.ControlType.ProgrammaticName -replace '^ControlType\.', ''
    $script:lines.Add(('{0}{1} | name="{2}" | id={3} | class={4}' -f ('  ' * $d), $type, ($name -replace "`r?`n", ' ⏎ '), $c.AutomationId, $c.ClassName))
  } catch { }
  $ch = $walker.GetFirstChild($el)
  while ($ch) { Walk $ch ($d + 1); $ch = $walker.GetNextSibling($ch) }
}

$root = [System.Windows.Automation.AutomationElement]::FromHandle($proc.MainWindowHandle)
$sw = [Diagnostics.Stopwatch]::StartNew()
Walk $root 0
# WebView2 n'active son arbre d'accessibilité qu'à la première interrogation : 2e passage si l'arbre est maigre.
if ($script:count -lt 300) {
  Start-Sleep -Seconds 3
  $script:lines.Clear(); $script:count = 0
  $sw.Restart(); Walk $root 0
}
$sw.Stop()

$header = @(
  "Processus : $($proc.ProcessName) $($proc.MainModule.FileVersionInfo.FileVersion)",
  "Fenêtre   : $($proc.MainWindowTitle)",
  "Noeuds    : $($script:count)   Durée : $($sw.ElapsedMilliseconds) ms",
  "Needle    : '$Needle' -> " + $(if ($Needle -and ($script:lines | Where-Object { $_ -like "*$Needle*" })) { 'TROUVÉ' } elseif ($Needle) { 'ABSENT' } else { '(non fourni)' }),
  "----"
)
($header + $script:lines) | Set-Content -Path $Out -Encoding UTF8
$header | ForEach-Object { Write-Host $_ }
Write-Host "Arbre complet : $Out"
