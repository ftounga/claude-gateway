# F-303 / SF-303-01 — Déposer un BROUILLON dans la conversation Teams ouverte, sans JAMAIS l'envoyer.
# Mesuré le 2026-12-14 sur le poste EDENRED (cadrage F-303) : la zone de saisie (Edit « new-message-<uuid> », CKEditor)
# ignore ValuePattern.SetValue mais accepte un collage simulé (presse-papiers + Ctrl+V par SendInput) avec ses sauts
# de ligne ; « ␣@nom » tapé ouvre la liste « Suggestions » (autocomplete-picker-list, options ListItem Invoke).
# GARANTIES : aucune touche Entrée (la frappe la refuse), aucun bouton actionné hormis une option de la liste des
# suggestions ; le focus et le premier plan sont vérifiés avant chaque touche ; un brouillon déjà présent n'est jamais
# touché ; le presse-papiers est restauré (tous ses formats lisibles) dans un finally.
# Entrée : $CgParams (base64 du JSON {label, text, mentions:[{name, query}], newChat?}) posé en tête par le runner ; la
# conversation a déjà été ouverte (teams-uia-select.ps1) et la fenêtre doit montrer « label ». SF-303-03 : avec
# newChat (personne jointe par l'annuaire, sans conversation existante — teams-uia-directory.ps1), le titre reste
# « Nouveau message » : c'est alors l'unique pastille du champ « À : » qui doit porter « label ».
# Sortie : « CGUIA:<base64 UTF-8 du JSON {title, deposited, mentions:[{name, resolved, reason}], ms}> »,
# ou « CGERR:<code>:<message> ».
$ErrorActionPreference = 'Stop'
function Fail([string]$code, [string]$message) {
  [Console]::Out.WriteLine('CGERR:' + $code + ':' + $message)
  exit 2
}
try {
  Add-Type -AssemblyName UIAutomationClient, UIAutomationTypes
  Add-Type -AssemblyName System.Web.Extensions
  Add-Type -AssemblyName System.Windows.Forms
} catch {
  Fail 'uia_failed' ("UI Automation indisponible : " + $_.Exception.Message)
}
if ([Threading.Thread]::CurrentThread.GetApartmentState() -ne 'STA') { Fail 'uia_failed' 'presse-papiers inaccessible (PowerShell hors STA)' }
Add-Type @"
using System;
using System.Runtime.InteropServices;
public static class CgKeys {
  [StructLayout(LayoutKind.Sequential)] public struct KEYBDINPUT { public ushort wVk; public ushort wScan; public uint dwFlags; public uint time; public IntPtr dwExtraInfo; }
  [StructLayout(LayoutKind.Sequential)] public struct MOUSEINPUT { public int dx; public int dy; public uint mouseData; public uint dwFlags; public uint time; public IntPtr dwExtraInfo; }
  [StructLayout(LayoutKind.Explicit)] public struct U { [FieldOffset(0)] public KEYBDINPUT ki; [FieldOffset(0)] public MOUSEINPUT mi; }
  [StructLayout(LayoutKind.Sequential)] public struct INPUT { public uint type; public U u; }
  [DllImport("user32.dll", SetLastError=true)] static extern uint SendInput(uint n, INPUT[] inputs, int size);
  [DllImport("user32.dll")] public static extern IntPtr GetForegroundWindow();
  static INPUT K(ushort vk, ushort scan, uint flags) { INPUT i = new INPUT(); i.type = 1; i.u.ki.wVk = vk; i.u.ki.wScan = scan; i.u.ki.dwFlags = flags; return i; }
  // La touche Entrée (0x0D) enverrait le message : elle est refusée ici, quoi qu'on demande.
  static void Guard(ushort vk) { if (vk == 0x0D) throw new InvalidOperationException("touche interdite"); }
  public static uint Combo(ushort mod, ushort vk) {
    Guard(mod); Guard(vk);
    INPUT[] a = new INPUT[] { K(mod,0,0), K(vk,0,0), K(vk,0,2), K(mod,0,2) };
    return SendInput((uint)a.Length, a, Marshal.SizeOf(typeof(INPUT)));
  }
  public static uint Key(ushort vk) {
    Guard(vk);
    INPUT[] a = new INPUT[] { K(vk,0,0), K(vk,0,2) };
    return SendInput((uint)a.Length, a, Marshal.SizeOf(typeof(INPUT)));
  }
  public static uint Text(string s) {
    uint n = 0;
    foreach (char c in s) {
      if (c == '\r' || c == '\n') continue;
      INPUT[] a = new INPUT[] { K(0,(ushort)c,4), K(0,(ushort)c,6) };
      n += SendInput(2, a, Marshal.SizeOf(typeof(INPUT)));
      System.Threading.Thread.Sleep(30);
    }
    return n;
  }
}
"@
$VK_CONTROL = 0x11; $VK_V = 0x56; $VK_END = 0x23; $VK_BACK = 0x08; $VK_ESCAPE = 0x1B
$serializer = New-Object System.Web.Script.Serialization.JavaScriptSerializer
$params = @{}
if ($CgParams) {
  try { $params = $serializer.DeserializeObject([Text.Encoding]::UTF8.GetString([Convert]::FromBase64String($CgParams))) } catch { $params = @{} }
}
$label = [string]$params['label']
$newChat = [bool]$params['newChat']
$text = [string]$params['text']
$mentions = @()
if ($params['mentions']) { $mentions = @($params['mentions']) }
if (-not $label -or -not $text) { Fail 'invalid_input' 'conversation ou texte manquant' }

$procs = @(Get-Process -Name 'ms-teams', 'Teams' -ErrorAction SilentlyContinue | Where-Object { $_.MainWindowHandle -ne [IntPtr]::Zero })
if ($procs.Count -eq 0) { Fail 'teams_closed' 'aucune fenêtre ms-teams ou Teams' }
$proc = $procs[0]
$hwnd = $proc.MainWindowHandle
$walker = [System.Windows.Automation.TreeWalker]::RawViewWalker
$AE = [System.Windows.Automation.AutomationElement]
try { $root = $AE::FromHandle($hwnd) } catch { Fail 'uia_failed' ("fenêtre Teams illisible : " + $_.Exception.Message) }
function Title() { try { return [string](Get-Process -Id $proc.Id).MainWindowTitle } catch { return '' } }
function Plain([string]$s) {
  $d = $s.Normalize([Text.NormalizationForm]::FormD)
  $b = New-Object Text.StringBuilder
  foreach ($ch in $d.ToCharArray()) { if ([Globalization.CharUnicodeInfo]::GetUnicodeCategory($ch) -ne 'NonSpacingMark') { [void]$b.Append($ch) } }
  return ($b.ToString().ToLowerInvariant() -replace '\s+', ' ').Trim()
}
function FindFirst($element, [scriptblock]$pred, [int]$max) {
  $q = New-Object System.Collections.Queue; $q.Enqueue(@($element, 0))
  while ($q.Count -gt 0) {
    $p = $q.Dequeue()
    try { $c = $p[0].Current } catch { continue }
    if (& $pred $c) { return $p[0] }
    if ($p[1] -ge $max) { continue }
    try { $ch = $walker.GetFirstChild($p[0]) } catch { $ch = $null }
    while ($null -ne $ch) { $q.Enqueue(@($ch, ($p[1] + 1))); try { $ch = $walker.GetNextSibling($ch) } catch { $ch = $null } }
  }
  return $null
}
function Editor() { return FindFirst $root { param($c) $c.ControlType.ProgrammaticName -eq 'ControlType.Edit' -and ([string]$c.AutomationId).StartsWith('new-message-') } 80 }
function EditorText($ed) {
  try { $t = $ed.GetCurrentPattern([System.Windows.Automation.TextPattern]::Pattern).DocumentRange.GetText(20000) } catch { return '' }
  $t = ([string]$t).Trim()
  if ($t -eq 'Taper un message') { return '' }
  return $t
}
# Avant chaque touche : Teams au premier plan ET la zone de saisie focalisée (une liste de suggestions ouverte prend le
# focus : Échap la ferme et rend la main à la zone).
function EnsureFocus($ed) {
  for ($i = 0; $i -lt 2; $i++) {
    try { $ed.SetFocus() } catch {}
    Start-Sleep -Milliseconds 250
    $f = $null; try { $f = $AE::FocusedElement } catch {}
    $same = $false
    try { $same = ($null -ne $f) -and ([string]$f.Current.AutomationId -eq [string]$ed.Current.AutomationId) } catch {}
    if ([CgKeys]::GetForegroundWindow() -eq $hwnd -and $same) { return $true }
    if ([CgKeys]::GetForegroundWindow() -eq $hwnd) { [void][CgKeys]::Key($VK_ESCAPE); Start-Sleep -Milliseconds 250 }
  }
  return $false
}
function Erase($ed, [int]$count) {
  if (-not (EnsureFocus $ed)) { return $false }
  [void][CgKeys]::Combo($VK_CONTROL, $VK_END)
  for ($k = 0; $k -lt $count; $k++) { [void][CgKeys]::Key($VK_BACK); Start-Sleep -Milliseconds 15 }
  return $true
}

$watch = [Diagnostics.Stopwatch]::StartNew()
$title = Title
if ($newChat) {
  $tags = New-Object System.Collections.Generic.List[string]
  $q = New-Object System.Collections.Queue; $q.Enqueue(@($root, 0))
  while ($q.Count -gt 0 -and $tags.Count -lt 3) {
    $p = $q.Dequeue()
    try { $c = $p[0].Current } catch { continue }
    if ($c.ControlType.ProgrammaticName -eq 'ControlType.ListItem' -and ([string]$c.AutomationId).StartsWith('recipient-line-entry-')) { $tags.Add([string]$c.Name) }
    if ($p[1] -ge 90) { continue }
    try { $ch = $walker.GetFirstChild($p[0]) } catch { $ch = $null }
    while ($null -ne $ch) { $q.Enqueue(@($ch, ($p[1] + 1))); try { $ch = $walker.GetNextSibling($ch) } catch { $ch = $null } }
  }
  if ($tags.Count -ne 1 -or -not (Plain $tags[0]).Contains((Plain $label))) { Fail 'title_mismatch' ("le champ « À : » ne montre pas « " + $label + " » seul") }
} elseif (-not (Plain $title).Contains((Plain $label))) { Fail 'title_mismatch' ("la fenêtre montre « " + $title + " »") }
$ed = Editor
if ($null -eq $ed) { Start-Sleep -Seconds 1; $ed = Editor }
if ($null -eq $ed) { Fail 'no_editor' 'zone de saisie introuvable' }
if ((EditorText $ed) -ne '') { Fail 'draft_present' 'un brouillon est déjà en cours dans cette conversation' }
if (-not (EnsureFocus $ed)) { Fail 'focus_lost' 'Teams n''a pas le focus clavier' }

# Le presse-papiers de l'utilisateur : tous ses formats lisibles, restaurés quoi qu'il arrive.
$saved = $null
try {
  $current = [System.Windows.Forms.Clipboard]::GetDataObject()
  if ($null -ne $current) {
    $saved = New-Object System.Windows.Forms.DataObject
    foreach ($format in $current.GetFormats($false)) { try { $v = $current.GetData($format, $false); if ($null -ne $v) { $saved.SetData($format, $v) } } catch {} }
  }
} catch { $saved = $null }

$results = New-Object System.Collections.Generic.List[object]
$deposited = $false
$partial = $false
try {
  # 1) Les mentions d'abord, en tête : « @nom » choisi dans la liste de Teams.
  $first = $true
  foreach ($m in $mentions) {
    $name = [string]$m['name']; $query = [string]$m['query']
    if (-not $name -or -not $query) { continue }
    $words = @((Plain $name).Split(' ') | Where-Object { $_.Length -ge 2 })
    $before = EditorText $ed
    if (-not (EnsureFocus $ed)) { $results.Add(@{ name = $name; resolved = $false; reason = 'focus perdu' }); continue }
    [void][CgKeys]::Combo($VK_CONTROL, $VK_END)
    $typed = $(if ($first) { '@' + $query } else { ' @' + $query })
    $partial = $true
    [void][CgKeys]::Text($typed)
    $pick = $null; $d = $watch.ElapsedMilliseconds + 3000
    while ($null -eq $pick -and $watch.ElapsedMilliseconds -lt $d) {
      Start-Sleep -Milliseconds 250
      $pick = FindFirst $root { param($c) $c.AutomationId -eq 'autocomplete-picker-list' } 90
    }
    $chosen = $null; $reason = 'aucune suggestion de Teams'
    if ($null -ne $pick) {
      $d = $watch.ElapsedMilliseconds + 3000
      while ($watch.ElapsedMilliseconds -lt $d) {
        Start-Sleep -Milliseconds 400
        $found = New-Object System.Collections.Generic.List[object]
        try { $o = $walker.GetFirstChild($pick) } catch { $o = $null }
        $queue = New-Object System.Collections.Queue
        if ($null -ne $o) { $queue.Enqueue(@($o, 0)) }
        while ($queue.Count -gt 0) {
          $p = $queue.Dequeue(); $el = $p[0]
          try { $c = $el.Current } catch { $c = $null }
          if ($null -ne $c -and $c.ControlType.ProgrammaticName -eq 'ControlType.ListItem') {
            $n = Plain ([string]$c.Name)
            $all = $words.Count -gt 0
            foreach ($w in $words) { if (-not $n.Contains($w)) { $all = $false } }
            if ($all) { $found.Add($el) }
          }
          if ($p[1] -lt 3) { try { $k = $walker.GetFirstChild($el) } catch { $k = $null }; if ($null -ne $k) { $queue.Enqueue(@($k, ($p[1] + 1))) } }
          try { $s = $walker.GetNextSibling($el) } catch { $s = $null }
          if ($null -ne $s) { $queue.Enqueue(@($s, $p[1])) }
        }
        if ($found.Count -eq 1) { $chosen = $found[0]; break }
        if ($found.Count -gt 1) { $reason = 'plusieurs personnes correspondent'; break }
        $reason = 'personne absente des suggestions (seuls les participants sont proposés)'
      }
    }
    $resolved = $false
    if ($null -ne $chosen) {
      $pat = $null
      if ($chosen.TryGetCurrentPattern([System.Windows.Automation.InvokePattern]::Pattern, [ref]$pat)) { $pat.Invoke() }
      elseif ($chosen.TryGetCurrentPattern([System.Windows.Automation.SelectionItemPattern]::Pattern, [ref]$pat)) { $pat.Select() }
      Start-Sleep -Milliseconds 700
      $after = EditorText $ed
      $resolved = -not $after.Contains('@' + $query) -and $after.Length -gt $before.Length
      if (-not $resolved) { $reason = 'Teams n''a pas inséré la mention' }
    }
    if (-not $resolved) {
      # Retirer ce qui a été tapé : la zone revient à l'état d'avant.
      [void](Erase $ed ((EditorText $ed).Length - $before.Length))
      if ((EditorText $ed) -ne $before) { Fail 'mention_cleanup' ("la mention « " + $name + " » n'a pas pu être retirée : vérifiez la zone de saisie") }
    } else {
      $first = $false
    }
    $results.Add(@{ name = $name; resolved = $resolved; reason = $(if ($resolved) { $null } else { $reason }) })
  }

  # 2) Le texte, collé (sauts de ligne conservés ; Teams ôte l'espace final).
  if (-not (EnsureFocus $ed)) { Fail 'focus_lost' 'Teams n''a plus le focus clavier : rien n''a été collé' }
  [void][CgKeys]::Combo($VK_CONTROL, $VK_END)
  if (-not $first) { [void][CgKeys]::Text(' ') }
  $clip = ($text -replace "`r`n", "`n") -replace "`n", "`r`n"
  [System.Windows.Forms.Clipboard]::SetText($clip)
  if (-not (EnsureFocus $ed)) { Fail 'focus_lost' 'Teams n''a plus le focus clavier : rien n''a été collé' }
  $partial = $true
  [void][CgKeys]::Combo($VK_CONTROL, $VK_V)
  $probe = (($text -split "`n")[0]).Trim()
  if ($probe.Length -gt 40) { $probe = $probe.Substring(0, 40) }
  $d = $watch.ElapsedMilliseconds + 3000
  while ($watch.ElapsedMilliseconds -lt $d -and -not $deposited) {
    Start-Sleep -Milliseconds 300
    $deposited = (Plain (EditorText $ed)).Contains((Plain $probe))
  }
  if (-not $deposited) { Fail 'paste_failed' 'le texte n''est pas apparu dans la zone de saisie' }
} finally {
  try {
    if ($null -ne $saved -and $saved.GetFormats().Count -gt 0) { [System.Windows.Forms.Clipboard]::SetDataObject($saved, $true) }
    else { [System.Windows.Forms.Clipboard]::Clear() }
  } catch {}
}
$watch.Stop()
$result = @{ title = (Title); deposited = $deposited; mentions = $results.ToArray(); ms = $watch.ElapsedMilliseconds }
[Console]::Out.WriteLine('CGUIA:' + [Convert]::ToBase64String([Text.Encoding]::UTF8.GetBytes($serializer.Serialize($result))))
