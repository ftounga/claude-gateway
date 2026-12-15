# F-303 / SF-303-03 — Joindre une PERSONNE de l'annuaire Teams quand la liste des conversations ne la montre pas :
# « Nouveau message » → champ « À : » → suggestions → la personne. Rien n'est tapé dans la zone de message, RIEN n'est
# envoyé : aucune touche Entrée (la frappe la refuse), seuls « Nouveau message » et UNE option de suggestion sont
# actionnés.
# Mesuré le 2026-12-15 sur le poste EDENRED : bouton « Nouveau message » (Button, Invoke, sans AutomationId) ; champ
# « À : » = ComboBox « people-picker-input » dont ValuePattern.SetValue déclenche la recherche ; suggestions = List
# « picker-listbox… », options ListItem « fluent-option… » (Invoke) ; une personne a au moins 2 textes (nom, puis
# organisation / alias / fonction), une conversation de groupe un seul. Personne avec un tête-à-tête : Teams y bascule
# (titre = son nom). Sinon le titre reste « Nouveau message » et une pastille « recipient-line-entry-… » porte le nom.
# Resélectionner la conversation d'origine referme le « Nouveau message » sans rien laisser.
# Entrée : $CgParams (base64 du JSON {query, words:[…], option?}) posé en tête par le runner. « words » : les mots du
# destinataire, normalisés (minuscules, sans accents) ; « option » : le nom EXACT d'une option choisie par l'utilisateur.
# Sortie : « CGUIA:<base64 UTF-8 du JSON {status:"opened"|"choose"|"none", mode:"chat"|"new", display, option, title,
# options:[{name, display}], ms}> », ou « CGERR:<code>:<message> ».
$ErrorActionPreference = 'Stop'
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
Add-Type @"
using System;
using System.Runtime.InteropServices;
public static class CgDirKeys {
  [StructLayout(LayoutKind.Sequential)] public struct KEYBDINPUT { public ushort wVk; public ushort wScan; public uint dwFlags; public uint time; public IntPtr dwExtraInfo; }
  [StructLayout(LayoutKind.Sequential)] public struct MOUSEINPUT { public int dx; public int dy; public uint mouseData; public uint dwFlags; public uint time; public IntPtr dwExtraInfo; }
  [StructLayout(LayoutKind.Explicit)] public struct U { [FieldOffset(0)] public KEYBDINPUT ki; [FieldOffset(0)] public MOUSEINPUT mi; }
  [StructLayout(LayoutKind.Sequential)] public struct INPUT { public uint type; public U u; }
  [DllImport("user32.dll", SetLastError=true)] static extern uint SendInput(uint n, INPUT[] inputs, int size);
  [DllImport("user32.dll")] public static extern IntPtr GetForegroundWindow();
  static INPUT K(ushort vk, ushort scan, uint flags) { INPUT i = new INPUT(); i.type = 1; i.u.ki.wVk = vk; i.u.ki.wScan = scan; i.u.ki.dwFlags = flags; return i; }
  // La touche Entrée (0x0D) enverrait un message : elle est refusée ici, quoi qu'on demande.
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
}
"@
$VK_CONTROL = 0x11; $VK_N = 0x4E; $VK_ESCAPE = 0x1B
$serializer = New-Object System.Web.Script.Serialization.JavaScriptSerializer
$params = @{}
if ($CgParams) {
  try { $params = $serializer.DeserializeObject([Text.Encoding]::UTF8.GetString([Convert]::FromBase64String($CgParams))) } catch { $params = @{} }
}
$query = [string]$params['query']
$words = @()
if ($params['words']) { $words = @($params['words'] | ForEach-Object { [string]$_ } | Where-Object { $_.Length -ge 2 }) }
$wanted = [string]$params['option']
if (-not $query -or $words.Count -eq 0) { Fail 'invalid_input' 'destinataire manquant' }

$procs = @(Get-Process -Name 'ms-teams', 'Teams' -ErrorAction SilentlyContinue | Where-Object { $_.MainWindowHandle -ne [IntPtr]::Zero })
if ($procs.Count -eq 0) { Fail 'teams_closed' 'aucune fenêtre ms-teams ou Teams' }
$proc = $procs[0]
$hwnd = $proc.MainWindowHandle
$walker = [System.Windows.Automation.TreeWalker]::RawViewWalker
$AE = [System.Windows.Automation.AutomationElement]
try { $root = $AE::FromHandle($hwnd) } catch { Fail 'uia_failed' ("fenêtre Teams illisible : " + $_.Exception.Message) }
function Title() { try { return [string](Get-Process -Id $proc.Id).MainWindowTitle } catch { return '' } }
# Même normalisation que le runner : sans accents, minuscules, tout ce qui n'est ni lettre ni chiffre devient espace.
function Plain([string]$s) {
  if (-not $s) { return '' }
  $d = $s.Normalize([Text.NormalizationForm]::FormD)
  $b = New-Object Text.StringBuilder
  foreach ($ch in $d.ToCharArray()) { if ([Globalization.CharUnicodeInfo]::GetUnicodeCategory($ch) -ne 'NonSpacingMark') { [void]$b.Append($ch) } }
  return (($b.ToString().ToLowerInvariant() -replace '[^\p{L}\p{N}]+', ' ').Trim())
}
function HasAllWords([string]$s) {
  $set = @{}
  foreach ($w in (Plain $s).Split(' ')) { if ($w) { $set[$w] = 1 } }
  foreach ($w in $words) { if (-not $set.ContainsKey($w)) { return $false } }
  return $true
}
function FindAll($element, [scriptblock]$pred, [int]$max, [int]$limit) {
  $out = New-Object System.Collections.Generic.List[object]
  $q = New-Object System.Collections.Queue; $q.Enqueue(@($element, 0))
  while ($q.Count -gt 0 -and $out.Count -lt $limit) {
    $p = $q.Dequeue()
    try { $c = $p[0].Current } catch { continue }
    if (& $pred $c) { $out.Add($p[0]) }
    if ($p[1] -ge $max) { continue }
    try { $ch = $walker.GetFirstChild($p[0]) } catch { $ch = $null }
    while ($null -ne $ch) { $q.Enqueue(@($ch, ($p[1] + 1))); try { $ch = $walker.GetNextSibling($ch) } catch { $ch = $null } }
  }
  return ,$out
}
function FindFirst($element, [scriptblock]$pred, [int]$max) { $r = FindAll $element $pred $max 1; if ($r.Count -gt 0) { return $r[0] }; return $null }
function ToField() { return FindFirst $root { param($c) [string]$c.AutomationId -eq 'people-picker-input' } 90 }

$watch = [Diagnostics.Stopwatch]::StartNew()

# 1) L'origine : la conversation affichée, pour y revenir si le parcours abandonne. Mesuré le 15/12 : IsSelected
#    est toujours faux dans cette liste ; on la reconnaît à son nom, qui contient le titre court de la fenêtre.
$origin = $null; $originAid = ''
$titleBefore = Title
$short = (($titleBefore -split '\s+[|]\s+') | Where-Object { $_ -and $_ -ne 'Microsoft Teams' -and $_ -ne 'Teams' -and $_ -ne 'Conversation' -and $_ -ne 'Chat' }) -join ' | '
$tree = FindFirst $root { param($c) $c.ControlType.ProgrammaticName -eq 'ControlType.Tree' } 60
if ($null -ne $tree -and $short) {
  $items = FindAll $tree { param($c) $c.ControlType.ProgrammaticName -eq 'ControlType.TreeItem' } 12 400
  foreach ($it in $items) {
    $n = ''; try { $n = [string]$it.Current.Name } catch {}
    if (($n.StartsWith('Conversation') -or $n.StartsWith('Message non lu')) -and $n.Contains($short)) { $origin = $it; break }
  }
  if ($null -eq $origin) { foreach ($it in $items) { $n = ''; try { $n = [string]$it.Current.Name } catch {}; if ($n.Contains($short)) { $origin = $it; break } } }
  if ($null -ne $origin) { try { $originAid = [string]$origin.Current.AutomationId } catch {} }
}

# Abandon propre : « À : » vidé, retour sur l'origine (ce qui referme le « Nouveau message »), à défaut Échap.
function Cleanup() {
  $to = ToField
  if ($null -ne $to) { try { $to.GetCurrentPattern([System.Windows.Automation.ValuePattern]::Pattern).SetValue('') } catch {} }
  $back = $origin
  if ($null -ne $back -and $originAid -and $null -ne $tree) {
    try { [void]$back.Current.Name } catch { $back = FindFirst $tree { param($c) [string]$c.AutomationId -eq $originAid } 12 }
  }
  if ($null -ne $back) {
    try {
      $back.GetCurrentPattern([System.Windows.Automation.SelectionItemPattern]::Pattern).Select()
      $d = $watch.ElapsedMilliseconds + 4000
      while ($watch.ElapsedMilliseconds -lt $d -and (Title) -ne $titleBefore) { Start-Sleep -Milliseconds 150 }
      return
    } catch {}
  }
  if ([CgDirKeys]::GetForegroundWindow() -eq $hwnd) { [void][CgDirKeys]::Key($VK_ESCAPE); Start-Sleep -Milliseconds 200; [void][CgDirKeys]::Key($VK_ESCAPE) }
}

# Les options de la liste de suggestions (personne = au moins 2 textes, et pas « X, +3 »).
function Options() {
  $out = New-Object System.Collections.Generic.List[object]
  $list = FindFirst $root { param($c) ([string]$c.AutomationId).StartsWith('picker-listbox') } 90
  if ($null -eq $list) { return ,$out }
  foreach ($o in (FindAll $list { param($c) $c.ControlType.ProgrammaticName -eq 'ControlType.ListItem' -and ([string]$c.AutomationId).StartsWith('fluent-option') } 3 60)) {
    try { $name = [string]$o.Current.Name } catch { continue }
    $texts = FindAll $o { param($c) $c.ControlType.ProgrammaticName -eq 'ControlType.Text' } 3 6
    $display = $(if ($texts.Count -gt 0) { ([string]$texts[0].Current.Name).Trim() } else { ($name -split ',')[0].Trim() })
    $person = $texts.Count -ge 2 -and -not ($name -match ',\s*\+\d+\s*$')
    $out.Add(@{ el = $o; name = $name.Trim(); display = $display; person = $person })
  }
  return ,$out
}
# 2) « Nouveau message » (Invoke, sans clavier) ; à défaut Ctrl+N, seulement si Teams est déjà au premier plan.
$newMessage = $null
foreach ($b in (FindAll $root { param($c) $c.ControlType.ProgrammaticName -eq 'ControlType.Button' -and (@('nouveau message', 'new message', 'nouvelle conversation', 'new chat') -contains (Plain ([string]$c.Name))) } 60 5)) {
  $ip = $null
  if ($b.TryGetCurrentPattern([System.Windows.Automation.InvokePattern]::Pattern, [ref]$ip)) { $newMessage = $ip; break }
}
if ($null -ne $newMessage) {
  $newMessage.Invoke()
} elseif ([CgDirKeys]::GetForegroundWindow() -eq $hwnd) {
  [void][CgDirKeys]::Combo($VK_CONTROL, $VK_N)
} else {
  Fail 'no_new_message' 'bouton « Nouveau message » introuvable : rien n''a bougé'
}

# 3) Le champ « À : ».
$to = $null; $d = $watch.ElapsedMilliseconds + 5000
while ($null -eq $to -and $watch.ElapsedMilliseconds -lt $d) { Start-Sleep -Milliseconds 250; $to = ToField }
if ($null -eq $to) { Cleanup; Fail 'no_to_field' 'champ « À : » introuvable' }
# Le champ vide propose déjà des suggestions par défaut (mesuré : ~20) : on les note pour reconnaître la réponse à
# la recherche (sinon on conclurait sur la liste par défaut).
Start-Sleep -Milliseconds 400
$baseline = (@(Options | ForEach-Object { $_.name }) -join "`n")
$asked = $watch.ElapsedMilliseconds
try { $to.GetCurrentPattern([System.Windows.Automation.ValuePattern]::Pattern).SetValue($query) } catch { Cleanup; Fail 'no_to_field' ("champ « À : » non modifiable : " + $_.Exception.Message) }

# 4) Les suggestions : les personnes qui portent tous les mots (ou l'option exacte choisie). L'annuaire répond en
#    ~3 s : on ne conclut qu'après 2,5 s, sur une liste différente de celle par défaut (ou passé 5 s), et stable 1,2 s.
$matched = @(); $key = $null; $since = 0; $seen = 0
$d = $asked + 8000
while ($watch.ElapsedMilliseconds -lt $d) {
  Start-Sleep -Milliseconds 300
  $all = Options
  $seen = $all.Count
  $answered = (@($all | ForEach-Object { $_.name }) -join "`n") -ne $baseline
  $now = @($all | Where-Object { $_.person -and $(if ($wanted) { $_.name -ceq $wanted.Trim() } else { HasAllWords $_.display }) })
  $k = (@($now | ForEach-Object { $_.name }) -join "`n")
  if ($k -ne $key) { $key = $k; $since = $watch.ElapsedMilliseconds; $matched = $now; continue }
  $matched = $now
  $waited = $watch.ElapsedMilliseconds - $asked
  if ($waited -ge 2500 -and ($answered -or $waited -ge 5000) -and ($watch.ElapsedMilliseconds - $since) -ge 1200) { break }
}

if ($wanted -and $matched.Count -ne 1) { Cleanup; Fail 'directory_changed' 'la personne choisie n''est plus proposée par l''annuaire Teams : réessayez' }
if ($matched.Count -ne 1) {
  Cleanup
  $options = @($matched | Select-Object -First 10 | ForEach-Object { @{ name = $_.name; display = $_.display } })
  $status = $(if ($matched.Count -eq 0) { 'none' } else { 'choose' })
  $result = @{ status = $status; options = $options; total = $matched.Count; seen = $seen; ms = $watch.ElapsedMilliseconds }
  [Console]::Out.WriteLine('CGUIA:' + [Convert]::ToBase64String([Text.Encoding]::UTF8.GetBytes($serializer.Serialize($result))))
  exit 0
}

# 5) La personne : Invoke, puis vérification — bascule sur son tête-à-tête (titre) ou pastille unique dans « À : ».
$pick = $matched[0]
$ip = $null
if (-not $pick.el.TryGetCurrentPattern([System.Windows.Automation.InvokePattern]::Pattern, [ref]$ip)) { Cleanup; Fail 'open_failed' 'suggestion non actionnable' }
$ip.Invoke()
$picked = $watch.ElapsedMilliseconds
$mode = $null; $tag = ''
$want = Plain $pick.display
$d = $watch.ElapsedMilliseconds + 7000
while ($null -eq $mode -and $watch.ElapsedMilliseconds -lt $d) {
  Start-Sleep -Milliseconds 300
  if ((Plain (Title)).Contains($want)) { $mode = 'chat'; break }
  if (($watch.ElapsedMilliseconds - $picked) -lt 3000) { continue }
  $tags = FindAll $root { param($c) $c.ControlType.ProgrammaticName -eq 'ControlType.ListItem' -and ([string]$c.AutomationId).StartsWith('recipient-line-entry-') } 90 3
  if ($tags.Count -eq 1) {
    $tag = [string]$tags[0].Current.Name
    if ((Plain $tag).Contains($want)) { $mode = 'new' }
  }
}
if ($null -eq $mode) { Cleanup; Fail 'open_failed' ("la conversation de « " + $pick.display + " » ne s'est pas ouverte (fenêtre : « " + (Title) + " »)") }
if ($mode -eq 'new') {
  # La liste des suggestions reste ouverte après le choix : on la referme, sans clavier.
  $to = ToField
  if ($null -ne $to) { try { $to.GetCurrentPattern([System.Windows.Automation.ExpandCollapsePattern]::Pattern).Collapse() } catch {} }
}
$watch.Stop()
$result = @{ status = 'opened'; mode = $mode; display = $pick.display; option = $pick.name; tag = $tag; title = (Title); ms = $watch.ElapsedMilliseconds }
[Console]::Out.WriteLine('CGUIA:' + [Convert]::ToBase64String([Text.Encoding]::UTF8.GetBytes($serializer.Serialize($result))))
