# F-299 / SF-299-01 — Lire la liste des conversations du panneau gauche de Teams par l'accessibilité Windows.
# Lecture seule : ne sélectionne rien, ne clique rien, ne tape rien, ne met pas Teams au premier plan.
# Mesuré le 2026-12-14 sur le poste EDENRED : le panneau est un Tree « Teams » (fui-Tree) ; chaque conversation est un
# TreeItem dont le nom porte le type, le titre, la présence et le non-lu (« Message non lu », « Non lu(e)s », « Mention »).
# Sortie : une ligne « CGUIA:<base64 UTF-8 du JSON {window, items:[{n, a, d, o}]}> », ou « CGERR:<code>:<message> ».
$ErrorActionPreference = 'Stop'
$MaxDepth = 60
$MaxItemDepth = 12
$MaxItems = 400
function Fail([string]$code, [string]$message) {
  [Console]::Out.WriteLine('CGERR:' + $code + ':' + $message)
  exit 2
}
try {
  Add-Type -AssemblyName UIAutomationClient, UIAutomationTypes
  Add-Type -AssemblyName System.Web.Extensions
} catch {
  Fail 'uia_failed' ("UI Automation indisponible : " + $_.Exception.Message)
}
$serializer = New-Object System.Web.Script.Serialization.JavaScriptSerializer
$serializer.MaxJsonLength = 16777216

$procs = @(Get-Process -Name 'ms-teams', 'Teams' -ErrorAction SilentlyContinue |
    Where-Object { $_.MainWindowHandle -ne [IntPtr]::Zero })
if ($procs.Count -eq 0) { Fail 'teams_closed' 'aucune fenêtre ms-teams ou Teams' }
$proc = $procs[0]
$walker = [System.Windows.Automation.TreeWalker]::RawViewWalker
try {
  $root = [System.Windows.Automation.AutomationElement]::FromHandle($proc.MainWindowHandle)
} catch {
  Fail 'uia_failed' ("fenêtre Teams illisible : " + $_.Exception.Message)
}

$script:tree = $null
function FindTree($element, [int]$depth) {
  if ($null -ne $script:tree -or $depth -gt $MaxDepth) { return }
  try { $current = $element.Current } catch { return }
  if ($current.ControlType.ProgrammaticName -eq 'ControlType.Tree') { $script:tree = $element; return }
  try { $child = $walker.GetFirstChild($element) } catch { $child = $null }
  while ($null -ne $child) {
    FindTree $child ($depth + 1)
    if ($null -ne $script:tree) { return }
    try { $child = $walker.GetNextSibling($child) } catch { $child = $null }
  }
}

$items = New-Object System.Collections.Generic.List[object]
function Items($element, [int]$depth) {
  if ($depth -gt $MaxItemDepth -or $items.Count -ge $MaxItems) { return }
  try { $child = $walker.GetFirstChild($element) } catch { $child = $null }
  while ($null -ne $child) {
    try { $current = $child.Current } catch { $current = $null }
    if ($null -ne $current -and $current.ControlType.ProgrammaticName -eq 'ControlType.TreeItem') {
      $items.Add(@{ n = [string]$current.Name; a = [string]$current.AutomationId; d = $depth; o = [bool]$current.IsOffscreen })
    }
    Items $child ($depth + 1)
    try { $child = $walker.GetNextSibling($child) } catch { $child = $null }
  }
}

$watch = [Diagnostics.Stopwatch]::StartNew()
FindTree $root 0
if ($null -eq $script:tree) {
  # WebView2 n'active son arbre d'accessibilité qu'à la première interrogation.
  Start-Sleep -Seconds 2
  FindTree $root 0
}
if ($null -eq $script:tree) { Fail 'no_list' 'liste des conversations introuvable' }
Items $script:tree 0
$watch.Stop()
$result = @{ window = [string]$proc.MainWindowTitle; ms = $watch.ElapsedMilliseconds; items = $items.ToArray() }
$json = $serializer.Serialize($result)
[Console]::Out.WriteLine('CGUIA:' + [Convert]::ToBase64String([Text.Encoding]::UTF8.GetBytes($json)))
