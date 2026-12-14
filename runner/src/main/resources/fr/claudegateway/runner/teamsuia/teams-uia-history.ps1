# F-298 / SF-298-01 — Remonter l'historique de la conversation Teams ouverte par l'accessibilité Windows (UI Automation).
# Ne clique rien, ne tape rien, n'écrit aucun fichier, ne met pas Teams au premier plan. Seul effet visible : la liste
# des messages défile vers le haut puis est REMISE EN BAS (bloc finally), même en cas d'erreur.
# Mesuré le 2026-12-14 sur le poste EDENRED : la liste « chat-pane-list » n'a que ScrollItemPattern ; son 2e ancêtre
# porte ScrollPattern. Teams garde ≈ 7 écrans de messages chargés autour de la vue : on remonte de 3 hauteurs de vue
# par pas (SetScrollPercent relatif), ce qui recouvre toujours le pas précédent. Le saut direct en haut (0 %) a été
# écarté : quand Teams a déjà chargé l'historique, il saute au plus ancien et laisse un trou (mesuré le 2026-12-14).
# Entrée : $CgParams (base64 du JSON {knownIds, maxMessages, maxSteps, maxSeconds, today, floorDays, floorAlways}) posé
# en tête par le runner. F-299 : floorAlways applique le plancher même avec des identifiants connus (relevé des non lues).
# Sortie : une ligne « CGUIA:<base64 UTF-8 du JSON> », ou « CGERR:<code>:<message> ».
$ErrorActionPreference = 'Stop'
$MaxDepth = 80
$MaxName = 4000
$MaxChunkNodes = 3000
$PageFactor = 3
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
$serializer.MaxJsonLength = 67108864
$serializer.RecursionLimit = 16

$params = @{}
if ($CgParams) {
  try { $params = $serializer.DeserializeObject([Text.Encoding]::UTF8.GetString([Convert]::FromBase64String($CgParams))) } catch { $params = @{} }
}
function GetParam([string]$name, $default) { if ($params -and $params.ContainsKey($name) -and $null -ne $params[$name]) { return $params[$name] } return $default }
$known = New-Object 'System.Collections.Generic.HashSet[string]'
foreach ($k in @(GetParam 'knownIds' @())) { [void]$known.Add([string]$k) }
$maxMessages = [int](GetParam 'maxMessages' 100)
$maxSteps = [int](GetParam 'maxSteps' 30)
$maxSeconds = [int](GetParam 'maxSeconds' 60)
$floor = [long]0
if ([bool](GetParam 'today' $false)) {
  $floor = ([DateTimeOffset](Get-Date).Date).ToUnixTimeMilliseconds()
} elseif ([int](GetParam 'floorDays' 0) -gt 0 -and ($known.Count -eq 0 -or [bool](GetParam 'floorAlways' $false))) {
  $floor = ([DateTimeOffset](Get-Date).Date.AddDays(-[int](GetParam 'floorDays' 0))).ToUnixTimeMilliseconds()
}

$procs = @(Get-Process -Name 'ms-teams', 'Teams' -ErrorAction SilentlyContinue |
    Where-Object { $_.MainWindowHandle -ne [IntPtr]::Zero })
if ($procs.Count -eq 0) { Fail 'teams_closed' 'aucune fenêtre ms-teams ou Teams' }
$proc = $procs[0]
$walker = [System.Windows.Automation.TreeWalker]::RawViewWalker
$valueProperty = [System.Windows.Automation.ValuePattern]::ValueProperty
$scrollPatternId = [System.Windows.Automation.ScrollPattern]::Pattern
$scrollItemPatternId = [System.Windows.Automation.ScrollItemPattern]::Pattern
$noScroll = [System.Windows.Automation.ScrollPattern]::NoScroll

try {
  $root = [System.Windows.Automation.AutomationElement]::FromHandle($proc.MainWindowHandle)
} catch {
  Fail 'uia_failed' ("fenêtre Teams illisible : " + $_.Exception.Message)
}

$script:list = $null
function FindList($element, [int]$depth) {
  if ($null -ne $script:list -or $depth -gt $MaxDepth) { return }
  try { $aid = $element.Current.AutomationId } catch { return }
  if ($aid -eq 'chat-pane-list') { $script:list = $element; return }
  try { $child = $walker.GetFirstChild($element) } catch { $child = $null }
  while ($null -ne $child) {
    FindList $child ($depth + 1)
    if ($null -ne $script:list) { return }
    try { $child = $walker.GetNextSibling($child) } catch { $child = $null }
  }
}
function LocateList($from) {
  $script:list = $null
  FindList $from 0
  return $script:list
}

# Classe réduite aux jetons que le runner lit (fui-ChatMyMessage…, fui-ChatMessage…, *__reactions).
function ShortClass([string]$class) {
  $kept = @()
  foreach ($token in ($class -split '\s+')) {
    if ($token.StartsWith('fui-') -or $token.EndsWith('__reactions')) { $kept += $token }
  }
  return ($kept -join ' ')
}

# Sous-arbre d'un enfant de la liste, profondeur relative (0 = l'enfant), et l'identifiant de son message.
function Chunk($element) {
  $nodes = New-Object System.Collections.Generic.List[object]
  $script:chunkId = $null
  ChunkWalk $element 0 $nodes
  return @{ id = $script:chunkId; nodes = $nodes.ToArray() }
}
function ChunkWalk($element, [int]$depth, $nodes) {
  if ($nodes.Count -ge $MaxChunkNodes -or $depth -gt $MaxDepth) { return }
  try {
    $current = $element.Current
    $name = [string]$current.Name
    if ($name.Length -gt $MaxName) { $name = $name.Substring(0, $MaxName) }
    $aid = [string]$current.AutomationId
    $type = $current.ControlType.ProgrammaticName -replace '^ControlType\.', ''
    $node = @{ d = $depth; t = $type; n = $name; i = $aid; c = (ShortClass ([string]$current.ClassName)) }
    if ($type -eq 'Hyperlink') {
      try {
        $value = $element.GetCurrentPropertyValue($valueProperty)
        if ($value -is [string] -and $value.Length -gt 0) { $node.v = $value }
      } catch { }
    }
    if ($null -eq $script:chunkId -and $aid.StartsWith('message-body-')) { $script:chunkId = $aid.Substring(13) }
    $nodes.Add($node)
  } catch { return }
  try { $child = $walker.GetFirstChild($element) } catch { $child = $null }
  while ($null -ne $child) {
    ChunkWalk $child ($depth + 1) $nodes
    try { $child = $walker.GetNextSibling($child) } catch { $child = $null }
  }
}

# L'identifiant du message porté par un enfant de la liste : recherche bornée (message-body-<id> est à 1 ou 2 niveaux).
function MessageIdOf($element) {
  $queue = New-Object System.Collections.Queue
  $queue.Enqueue(@($element, 0))
  while ($queue.Count -gt 0) {
    $pair = $queue.Dequeue()
    try { $aid = [string]$pair[0].Current.AutomationId } catch { continue }
    if ($aid.StartsWith('message-body-')) { return $aid.Substring(13) }
    if ($pair[1] -ge 4) { continue }
    try { $c = $walker.GetFirstChild($pair[0]) } catch { $c = $null }
    while ($null -ne $c) {
      $queue.Enqueue(@($c, ($pair[1] + 1)))
      try { $c = $walker.GetNextSibling($c) } catch { $c = $null }
    }
  }
  return $null
}
# Identifiants des messages chargés, dans l'ordre d'affichage (relevé léger, pour attendre la stabilisation).
function LoadedIds($listElement) {
  $ids = New-Object System.Collections.Generic.List[string]
  try { $child = $walker.GetFirstChild($listElement) } catch { $child = $null }
  while ($null -ne $child) {
    $id = MessageIdOf $child
    if ($null -ne $id) { $ids.Add($id) }
    try { $child = $walker.GetNextSibling($child) } catch { $child = $null }
  }
  return ,$ids
}
# Relève les messages chargés : identifiants (ordre d'affichage) et fragment complet des seuls nouveaux.
$chunks = @{}
function Harvest($listElement) {
  $ids = New-Object System.Collections.Generic.List[string]
  try { $child = $walker.GetFirstChild($listElement) } catch { $child = $null }
  while ($null -ne $child) {
    $id = MessageIdOf $child
    if ($null -ne $id) {
      $ids.Add($id)
      if (-not $chunks.ContainsKey($id)) {
        $chunk = Chunk $child
        if ($null -ne $chunk.id) { $chunks[$chunk.id] = $chunk.nodes }
      }
    }
    try { $child = $walker.GetNextSibling($child) } catch { $child = $null }
  }
  return ,$ids
}
function OldestOf($ids) {
  $oldest = $null
  foreach ($id in $ids) {
    $n = [long]0
    if ([long]::TryParse($id, [ref]$n) -and ($null -eq $oldest -or $n -lt $oldest)) { $oldest = $n }
  }
  return $oldest
}

$watch = [Diagnostics.Stopwatch]::StartNew()
$list = LocateList $root
if ($null -eq $list) {
  # WebView2 n'active son arbre d'accessibilité qu'à la première interrogation.
  Start-Sleep -Seconds 2
  $list = LocateList $root
}
if ($null -eq $list) { Fail 'no_conversation' 'liste des messages introuvable' }

# Le conteneur défilant : le premier ancêtre de la liste qui porte ScrollPattern.
$scroller = $null
$scrollHost = $null
$ancestor = $walker.GetParent($list)
# Borné à 4 niveaux : plus haut, c'est la page entière (RootWebArea), pas la liste.
for ($k = 0; $k -lt 4 -and $null -ne $ancestor; $k++) {
  $pattern = $null
  if ($ancestor.TryGetCurrentPattern($scrollPatternId, [ref]$pattern)) { $scroller = $pattern; $scrollHost = $ancestor; break }
  $ancestor = $walker.GetParent($ancestor)
}

$previousIds = Harvest $list
$stop = 'max'
$steps = 0
$scrolled = $false
$restored = $true
$errorText = $null
$quiet = 0
$method = if ($null -ne $scroller) { 'scroll_pattern' } else { 'scroll_item' }
# Deux pas sans rien de neuf avec ScrollPattern (Teams peut tarder à charger) ; un seul avec le repli.
$quietLimit = if ($null -ne $scroller) { 2 } else { 1 }

function Reached($ids) {
  foreach ($id in $ids) { if ($known.Contains($id)) { return 'known' } }
  if ($floor -gt 0) {
    $oldest = OldestOf $ids
    if ($null -ne $oldest -and $oldest -le $floor) { return 'floor' }
  }
  if ($chunks.Count -ge $maxMessages) { return 'max' }
  return $null
}

$reason = Reached $previousIds
if ($null -eq $reason -and $null -ne $scroller -and -not $scroller.Current.VerticallyScrollable) {
  $reason = 'top' # toute la conversation tient à l'écran : rien à remonter
}
if ($null -ne $reason) {
  $stop = $reason
} else {
  try {
    while ($true) {
      if ($steps -ge $maxSteps) { $stop = 'steps'; break }
      if ($watch.Elapsed.TotalSeconds -ge $maxSeconds) { $stop = 'time'; break }
      if ($null -ne $scroller) {
        $now = $scroller.Current.VerticalScrollPercent
        $view = $scroller.Current.VerticalViewSize
        $scroller.SetScrollPercent($noScroll, [Math]::Max(0, $now - $PageFactor * $view))
      } else {
        # Repli : amener à l'écran le plus ancien message chargé (ScrollItemPattern), ce qui fait charger les précédents.
        $oldestChild = $walker.GetFirstChild($list)
        $item = $null
        if ($null -eq $oldestChild -or -not $oldestChild.TryGetCurrentPattern($scrollItemPatternId, [ref]$item)) { $stop = 'no_scroll'; break }
        $item.ScrollIntoView()
      }
      $scrolled = $true
      $steps++
      # Stabilisation : mêmes identifiants deux relevés légers de suite, puis un seul relevé complet des nouveaux.
      $before = $chunks.Count
      $lastKey = ''
      for ($w = 0; $w -lt 10; $w++) {
        Start-Sleep -Milliseconds 300
        $current = $null
        if ($null -ne $scrollHost) { $current = LocateList $scrollHost }
        if ($null -eq $current) { $current = LocateList $root }
        if ($null -eq $current) { continue }
        $list = $current
        $key = ((LoadedIds $list) -join ',')
        if ($key -eq $lastKey) { break }
        $lastKey = $key
      }
      $ids = Harvest $list
      $overlap = $false
      foreach ($id in $ids) { if ($previousIds.Contains($id)) { $overlap = $true; break } }
      $previousIds = $ids
      if ($chunks.Count -eq $before) {
        $quiet++
        if ($quiet -ge $quietLimit) { $stop = 'top'; break }
      } else {
        $quiet = 0
      }
      if (-not $overlap -and $ids.Count -gt 0) { $stop = 'gap'; break }
      $reason = Reached $ids
      if ($null -ne $reason) { $stop = $reason; break }
    }
  } catch {
    $stop = 'error'
    $errorText = $_.Exception.Message
  } finally {
    if ($scrolled) {
      # Remettre la vue en bas, quoi qu'il arrive.
      try {
        if ($null -ne $scroller) {
          $scroller.SetScrollPercent($noScroll, 100)
          Start-Sleep -Milliseconds 800
          $scroller.SetScrollPercent($noScroll, 100)
          Start-Sleep -Milliseconds 300
          $restored = $scroller.Current.VerticalScrollPercent -ge 99
        } else {
          $lastChild = $walker.GetLastChild($list)
          $item = $null
          if ($null -ne $lastChild -and $lastChild.TryGetCurrentPattern($scrollItemPatternId, [ref]$item)) { $item.ScrollIntoView() }
          $restored = $true
        }
      } catch {
        $restored = $false
      }
    }
  }
}
$watch.Stop()

$ordered = New-Object System.Collections.Generic.List[object]
foreach ($id in $chunks.Keys) { $ordered.Add(@{ id = $id; nodes = $chunks[$id] }) }
$history = @{ steps = $steps; stop = $stop; scrolled = $scrolled; restored = $restored; method = $method; floor = $floor; ms = $watch.ElapsedMilliseconds }
if ($null -ne $errorText) { $history.error = $errorText }
$result = @{ window = [string]$proc.MainWindowTitle; process = [string]$proc.ProcessName; ms = $watch.ElapsedMilliseconds; chunks = $ordered.ToArray(); history = $history }
try {
  $json = $serializer.Serialize($result)
} catch {
  $json = ConvertTo-Json -InputObject $result -Depth 8 -Compress
}
[Console]::Out.WriteLine('CGUIA:' + [Convert]::ToBase64String([Text.Encoding]::UTF8.GetBytes($json)))
