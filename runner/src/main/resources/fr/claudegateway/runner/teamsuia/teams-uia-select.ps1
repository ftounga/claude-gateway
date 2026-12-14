# F-299 / SF-299-01 — Ouvrir une conversation de la liste de Teams par l'accessibilité Windows
# (SelectionItemPattern.Select), puis attendre que la fenêtre ait changé de titre ET que la liste des messages montre
# une autre conversation. Aucun clic souris, aucune frappe, aucune écriture. Effets de bord mesurés le 2026-12-14 :
# Teams passe au premier plan ; une conversation non lue ouverte passe « lue ». Lancé seulement par le geste
# « Toutes mes conversations non lues » de l'utilisateur.
# Entrée : $CgParams (base64 du JSON {aid, label}) posé en tête par le runner : l'élément est cherché par son
# AutomationId, à défaut par le premier élément « Conversation… » dont le nom contient le libellé.
# Sortie : « CGUIA:<base64 UTF-8 du JSON {before, title, changed, ms, name}> », ou « CGERR:<code>:<message> ».
$ErrorActionPreference = 'Stop'
$MaxDepth = 60
$MaxItemDepth = 12
$WaitMs = 5000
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
$params = @{}
if ($CgParams) {
  try { $params = $serializer.DeserializeObject([Text.Encoding]::UTF8.GetString([Convert]::FromBase64String($CgParams))) } catch { $params = @{} }
}
$wantedAid = [string]$params['aid']
$wantedLabel = [string]$params['label']
if (-not $wantedAid -and -not $wantedLabel) { Fail 'invalid_input' 'conversation à ouvrir non précisée' }

$procs = @(Get-Process -Name 'ms-teams', 'Teams' -ErrorAction SilentlyContinue |
    Where-Object { $_.MainWindowHandle -ne [IntPtr]::Zero })
if ($procs.Count -eq 0) { Fail 'teams_closed' 'aucune fenêtre ms-teams ou Teams' }
$proc = $procs[0]
$walker = [System.Windows.Automation.TreeWalker]::RawViewWalker
$selectionItem = [System.Windows.Automation.SelectionItemPattern]::Pattern
try {
  $root = [System.Windows.Automation.AutomationElement]::FromHandle($proc.MainWindowHandle)
} catch {
  Fail 'uia_failed' ("fenêtre Teams illisible : " + $_.Exception.Message)
}
function WindowTitle() { try { return [string](Get-Process -Id $proc.Id).MainWindowTitle } catch { return '' } }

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
$script:byAid = $null
$script:byLabel = $null
function FindItem($element, [int]$depth) {
  if ($null -ne $script:byAid -or $depth -gt $MaxItemDepth) { return }
  try { $child = $walker.GetFirstChild($element) } catch { $child = $null }
  while ($null -ne $child) {
    try { $current = $child.Current } catch { $current = $null }
    if ($null -ne $current -and $current.ControlType.ProgrammaticName -eq 'ControlType.TreeItem') {
      $name = [string]$current.Name
      if ($wantedAid -and [string]$current.AutomationId -eq $wantedAid) { $script:byAid = $child; return }
      if ($null -eq $script:byLabel -and $wantedLabel -and $name.Contains($wantedLabel) -and
          ($name.StartsWith('Conversation') -or $name.StartsWith('Message non lu'))) { $script:byLabel = $child }
    }
    FindItem $child ($depth + 1)
    if ($null -ne $script:byAid) { return }
    try { $child = $walker.GetNextSibling($child) } catch { $child = $null }
  }
}

# L'identifiant du premier message de la liste affichée : il change quand une autre conversation est chargée.
$script:list = $null
function FindList($element, [int]$depth) {
  if ($null -ne $script:list -or $depth -gt 80) { return }
  try { $aid = $element.Current.AutomationId } catch { return }
  if ($aid -eq 'chat-pane-list') { $script:list = $element; return }
  try { $child = $walker.GetFirstChild($element) } catch { $child = $null }
  while ($null -ne $child) {
    FindList $child ($depth + 1)
    if ($null -ne $script:list) { return }
    try { $child = $walker.GetNextSibling($child) } catch { $child = $null }
  }
}
function ListKey() {
  $script:list = $null
  FindList $root 0
  if ($null -eq $script:list) { return '' }
  $ids = New-Object System.Collections.Generic.List[string]
  try { $child = $walker.GetFirstChild($script:list) } catch { $child = $null }
  $n = 0
  while ($null -ne $child -and $n -lt 60) {
    $n++
    $queue = New-Object System.Collections.Queue
    $queue.Enqueue(@($child, 0))
    while ($queue.Count -gt 0) {
      $pair = $queue.Dequeue()
      try { $aid = [string]$pair[0].Current.AutomationId } catch { continue }
      if ($aid.StartsWith('message-body-')) { $ids.Add($aid.Substring(13)); break }
      if ($pair[1] -ge 4) { continue }
      try { $c = $walker.GetFirstChild($pair[0]) } catch { $c = $null }
      while ($null -ne $c) { $queue.Enqueue(@($c, ($pair[1] + 1))); try { $c = $walker.GetNextSibling($c) } catch { $c = $null } }
    }
    try { $child = $walker.GetNextSibling($child) } catch { $child = $null }
  }
  return ($ids -join ',')
}

$watch = [Diagnostics.Stopwatch]::StartNew()
FindTree $root 0
if ($null -eq $script:tree) { Start-Sleep -Seconds 2; FindTree $root 0 }
if ($null -eq $script:tree) { Fail 'no_list' 'liste des conversations introuvable' }
FindItem $script:tree 0
$item = if ($null -ne $script:byAid) { $script:byAid } else { $script:byLabel }
if ($null -eq $item) { Fail 'not_found' 'conversation introuvable dans la liste' }
$name = [string]$item.Current.Name
$pattern = $null
if (-not $item.TryGetCurrentPattern($selectionItem, [ref]$pattern)) { Fail 'not_selectable' 'conversation non sélectionnable' }

$before = WindowTitle
$keyBefore = ListKey
$pattern.Select()
$title = $before
$changed = $false
$deadline = $watch.ElapsedMilliseconds + $WaitMs
# 1) le titre de la fenêtre change ; 2) la liste des messages montre une autre conversation (sinon on relèverait
# l'ancienne). Une conversation déjà ouverte (retour à l'origine) ne change ni l'un ni l'autre : on rend la main.
while ($watch.ElapsedMilliseconds -lt $deadline) {
  Start-Sleep -Milliseconds 150
  $title = WindowTitle
  if ($title -ne $before) { break }
}
if ($title -ne $before) {
  while ($watch.ElapsedMilliseconds -lt $deadline) {
    $key = ListKey
    if ($key -ne '' -and $key -ne $keyBefore) { $changed = $true; break }
    Start-Sleep -Milliseconds 200
  }
}
$watch.Stop()
$result = @{ before = $before; title = $title; changed = $changed; ms = $watch.ElapsedMilliseconds; name = $name }
[Console]::Out.WriteLine('CGUIA:' + [Convert]::ToBase64String([Text.Encoding]::UTF8.GetBytes($serializer.Serialize($result))))
