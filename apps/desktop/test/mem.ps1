# Memory and CPU of the app and everything it started.
param([string]$name = 'myfileshare-debug')
$p = Get-Process $name -ErrorAction Stop | Select-Object -First 1
$all = Get-CimInstance Win32_Process | Select-Object ProcessId, ParentProcessId
$ids = @($p.Id); $grow = $true
while ($grow) { $more = $all | Where-Object { $ids -contains $_.ParentProcessId -and $ids -notcontains $_.ProcessId } | ForEach-Object { $_.ProcessId }; $grow = [bool]$more; $ids += $more }
$ps = Get-Process -Id $ids -ErrorAction SilentlyContinue
'{0} processes, {1:n1} MB private, app alone {2:n1} MB private / {3:n1} MB working set, app cpu {4:n3} s' -f $ps.Count, (($ps | Measure-Object PrivateMemorySize64 -Sum).Sum / 1MB), ($p.PrivateMemorySize64/1MB), ($p.WorkingSet64/1MB), $p.CPU
