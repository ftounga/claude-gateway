# F-285 / SF-285-03 — La bulle « à valider » du raccourci Teams, sur le poste.
# Lancée par le runner après un appui : « Teams → sujet · N messages de …, à valider ». Valider (bouton par
# défaut : Entrée ou clic) ou Plus tard (Échap) ; fermée seule après 60 s (= plus tard : la carte attend dans le
# sujet). Le texte arrive encodé en Base64 (UTF-8) : rien de ce texte n'est interprété par PowerShell.
# Sortie : « VALIDATE », « LATER » ou « CGERR:<code>:<message> ».
$ErrorActionPreference = 'Stop'
try {
  Add-Type -AssemblyName System.Windows.Forms
  Add-Type -AssemblyName System.Drawing
  $Text = [System.Text.Encoding]::UTF8.GetString([System.Convert]::FromBase64String('__TEXT__'))
  [System.Windows.Forms.Application]::EnableVisualStyles()

  # Charte (DESIGN_SYSTEM.md) : navy #0B1020, navy 2 #141D33, orange #E07B39, blanc.
  $Navy = [System.Drawing.Color]::FromArgb(11, 16, 32)
  $Navy2 = [System.Drawing.Color]::FromArgb(20, 29, 51)
  $Orange = [System.Drawing.Color]::FromArgb(224, 123, 57)
  $White = [System.Drawing.Color]::White

  $form = New-Object System.Windows.Forms.Form
  $form.Text = 'Forge — Teams'
  $form.FormBorderStyle = [System.Windows.Forms.FormBorderStyle]::FixedToolWindow
  $form.TopMost = $true
  $form.ShowInTaskbar = $true
  $form.StartPosition = [System.Windows.Forms.FormStartPosition]::Manual
  $form.ClientSize = New-Object System.Drawing.Size(400, 120)
  $form.BackColor = $Navy
  $form.Font = New-Object System.Drawing.Font('Segoe UI', 10)
  $area = [System.Windows.Forms.Screen]::PrimaryScreen.WorkingArea
  $form.Location = New-Object System.Drawing.Point(($area.Right - $form.Width - 16), ($area.Bottom - $form.Height - 16))

  $label = New-Object System.Windows.Forms.Label
  $label.Text = $Text
  $label.ForeColor = $White
  $label.Location = New-Object System.Drawing.Point(16, 12)
  $label.Size = New-Object System.Drawing.Size(368, 56)
  $label.UseMnemonic = $false
  $form.Controls.Add($label)

  $later = New-Object System.Windows.Forms.Button
  $later.Text = 'Plus tard'
  $later.FlatStyle = [System.Windows.Forms.FlatStyle]::Flat
  $later.FlatAppearance.BorderColor = $Navy2
  $later.BackColor = $Navy2
  $later.ForeColor = $White
  $later.Size = New-Object System.Drawing.Size(104, 32)
  $later.Location = New-Object System.Drawing.Point(164, 76)
  $later.DialogResult = [System.Windows.Forms.DialogResult]::Cancel
  $form.Controls.Add($later)

  $ok = New-Object System.Windows.Forms.Button
  $ok.Text = 'Valider'
  $ok.FlatStyle = [System.Windows.Forms.FlatStyle]::Flat
  $ok.FlatAppearance.BorderColor = $Orange
  $ok.BackColor = $Orange
  $ok.ForeColor = $Navy
  $ok.Font = New-Object System.Drawing.Font('Segoe UI', 10, [System.Drawing.FontStyle]::Bold)
  $ok.Size = New-Object System.Drawing.Size(104, 32)
  $ok.Location = New-Object System.Drawing.Point(280, 76)
  $ok.DialogResult = [System.Windows.Forms.DialogResult]::OK
  $form.Controls.Add($ok)

  $form.AcceptButton = $ok
  $form.CancelButton = $later

  $timer = New-Object System.Windows.Forms.Timer
  $timer.Interval = 60000
  $timer.Add_Tick({ $timer.Stop(); $form.DialogResult = [System.Windows.Forms.DialogResult]::Cancel; $form.Close() })
  $form.Add_Shown({ $form.Activate(); $ok.Focus(); $timer.Start() })

  $result = $form.ShowDialog()
  $timer.Dispose()
  if ($result -eq [System.Windows.Forms.DialogResult]::OK) {
    [Console]::Out.WriteLine('VALIDATE')
  } else {
    [Console]::Out.WriteLine('LATER')
  }
} catch {
  [Console]::Out.WriteLine('CGERR:bubble_failed:' + $_.Exception.Message)
  exit 2
}
