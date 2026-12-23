# What is on the clipboard: formats, text, files. And ways to put things there like other programs do.
param([string]$what, [string]$value)
Add-Type -AssemblyName System.Windows.Forms, System.Drawing
switch ($what) {
  'formats' { [Windows.Forms.Clipboard]::GetDataObject().GetFormats($false) -join ', ' }
  'text' { [Windows.Forms.Clipboard]::GetText() }
  'files' { [Windows.Forms.Clipboard]::GetFileDropList() -join "`n" }
  'image' { $i = [Windows.Forms.Clipboard]::GetImage(); if ($i) { "$($i.Width)x$($i.Height)"; if ($value) { $i.Save($value) } } else { 'none' } }
  'set' { [Windows.Forms.Clipboard]::SetDataObject($value, $true, 10, 50) }
  'secret' { $d = New-Object Windows.Forms.DataObject; $d.SetText($value); $d.SetData('ExcludeClipboardContentFromMonitorProcessing', $true); [Windows.Forms.Clipboard]::SetDataObject($d, $true, 10, 50) }
  'nocloud' { $d = New-Object Windows.Forms.DataObject; $d.SetText($value); $d.SetData('CanUploadToCloudClipboard', (New-Object IO.MemoryStream(,[byte[]](0,0,0,0)))); [Windows.Forms.Clipboard]::SetDataObject($d, $true, 10, 50) }
  'setimage' { $b = [Drawing.Image]::FromFile($value); [Windows.Forms.Clipboard]::SetImage($b) }
  'setfiles' { $l = New-Object Collections.Specialized.StringCollection; [void]$l.Add($value); [Windows.Forms.Clipboard]::SetFileDropList($l) }
}
