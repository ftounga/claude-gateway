# F-283 / SF-283-02 — Lire la conversation Teams ouverte par l'accessibilité Windows (UI Automation).
# LECTURE SEULE : ne clique rien, n'envoie rien, n'écrit aucun fichier. Lancé à la demande par le runner.
# Sortie : une ligne « CGUIA:<base64 UTF-8 du JSON> », ou « CGERR:<code>:<message> ».
# Le runner (Java) structure les nœuds : ce script ne fait que les relever (forme vérifiée le 2026-12-06).
$ErrorActionPreference = 'Stop'
$MaxNodes = 20000
$MaxDepth = 80
$MaxName = 4000
function Fail([string]$code, [string]$message) {
  [Console]::Out.WriteLine('CGERR:' + $code + ':' + $message)
  exit 2
}
try {
  Add-Type -AssemblyName UIAutomationClient, UIAutomationTypes
} catch {
  Fail 'uia_failed' ("UI Automation indisponible : " + $_.Exception.Message)
}
$procs = @(Get-Process -Name 'ms-teams', 'Teams' -ErrorAction SilentlyContinue |
    Where-Object { $_.MainWindowHandle -ne [IntPtr]::Zero })
if ($procs.Count -eq 0) { Fail 'teams_closed' 'aucune fenêtre ms-teams ou Teams' }
$proc = $procs[0]

$walker = [System.Windows.Automation.TreeWalker]::RawViewWalker
$valueProperty = [System.Windows.Automation.ValuePattern]::ValueProperty
$nodes = New-Object System.Collections.Generic.List[object]

function Walk($element, [int]$depth) {
  if ($nodes.Count -ge $MaxNodes -or $depth -gt $MaxDepth) { return }
  try {
    $current = $element.Current
    $name = [string]$current.Name
    if ($name.Length -gt $MaxName) { $name = $name.Substring(0, $MaxName) }
    $type = $current.ControlType.ProgrammaticName -replace '^ControlType\.', ''
    $node = @{ d = $depth; t = $type; n = $name; i = [string]$current.AutomationId; c = [string]$current.ClassName }
    if ($type -eq 'Hyperlink') {
      try {
        $value = $element.GetCurrentPropertyValue($valueProperty)
        if ($value -is [string] -and $value.Length -gt 0) { $node.v = $value }
      } catch { }
    }
    $nodes.Add($node)
  } catch { return }
  try { $child = $walker.GetFirstChild($element) } catch { $child = $null }
  while ($null -ne $child) {
    Walk $child ($depth + 1)
    try { $child = $walker.GetNextSibling($child) } catch { $child = $null }
  }
}

try {
  $root = [System.Windows.Automation.AutomationElement]::FromHandle($proc.MainWindowHandle)
} catch {
  Fail 'uia_failed' ("fenêtre Teams illisible : " + $_.Exception.Message)
}
$watch = [Diagnostics.Stopwatch]::StartNew()
Walk $root 0
# WebView2 n'active son arbre d'accessibilité qu'à la première interrogation : second passage si l'arbre est maigre.
if ($nodes.Count -lt 300) {
  Start-Sleep -Seconds 2
  $nodes.Clear()
  $watch.Restart()
  Walk $root 0
}
$watch.Stop()

$result = @{ window = [string]$proc.MainWindowTitle; process = [string]$proc.ProcessName; ms = $watch.ElapsedMilliseconds; nodes = $nodes.ToArray() }
try {
  Add-Type -AssemblyName System.Web.Extensions
  $serializer = New-Object System.Web.Script.Serialization.JavaScriptSerializer
  $serializer.MaxJsonLength = 67108864
  $serializer.RecursionLimit = 16
  $json = $serializer.Serialize($result)
} catch {
  $json = ConvertTo-Json -InputObject $result -Depth 5 -Compress
}
[Console]::Out.WriteLine('CGUIA:' + [Convert]::ToBase64String([Text.Encoding]::UTF8.GetBytes($json)))
