# Installs SpoX with its setup wizard, starts it, closes it and uninstalls it again, and writes
# down every program that was started meanwhile. For a throwaway test machine only.
param([string]$Setup, [string]$Out, [switch]$NoChecks)
$ErrorActionPreference = 'Stop'
New-Item -ItemType Directory -Force $Out | Out-Null
$log = Join-Path $Out 'tryout.txt'
$bad = @()
function Say($t) { $t | Tee-Object -FilePath $log -Append }
function Check($what, $ok) { Say ("{0}  {1}" -f $(if ($ok) { 'ok  ' } else { 'FAIL' }), $what); if (-not $ok) { $script:bad += $what } }
$run = 'HKCU:\Software\Microsoft\Windows\CurrentVersion\Run'
function RunEntry { (Get-ItemProperty $run -ErrorAction SilentlyContinue).SpoX }
$dir = Join-Path $env:LOCALAPPDATA 'Programs\SpoX'
$exe = Join-Path $dir 'SpoX.exe'

# Discord + Join on, so the start does as much as it can; no Soloist key, so no music part
$cfg = Join-Path $env:APPDATA 'SpoX'
New-Item -ItemType Directory -Force $cfg | Out-Null
'{"discord":true,"discord_join":true,"cfg_version":8,"on_close":"quit"}' | Set-Content (Join-Path $cfg 'config.json')

Register-CimIndicationEvent -ClassName Win32_ProcessStartTrace -SourceIdentifier started
Start-Process (Resolve-Path $Setup) -Wait -ArgumentList '/VERYSILENT', '/SUPPRESSMSGBOXES', '/NORESTART', "/LOG=$((Resolve-Path $Out).Path)\setup.log"
Check 'SpoX.exe installed' (Test-Path $exe)
Check 'Start menu shortcut' ((Get-ChildItem (Join-Path $env:APPDATA 'Microsoft\Windows\Start Menu\Programs') -Recurse -Filter 'SpoX.lnk').Count -gt 0)
Check 'not set to start with Windows' ($null -eq (RunEntry))

# the test machine has no graphics card: lend it Mesa's software OpenGL (from MSYS2), next to the exe
$mesa = 'C:\msys64\mingw64\bin'
Copy-Item "$mesa\opengl32.dll" $dir
$env:PATH = "$mesa;$env:PATH"; $env:GALLIUM_DRIVER = 'llvmpipe'
$p = Start-Process $exe -PassThru -RedirectStandardError (Join-Path $Out 'stderr.txt')
Start-Sleep 12
$p.Refresh()
Say "running after 12 s: $(-not $p.HasExited)  window: '$(if (-not $p.HasExited) { $p.MainWindowTitle })'  exit code: $(if ($p.HasExited) { $p.ExitCode })"
Add-Type -AssemblyName System.Drawing, System.Windows.Forms
$b = [System.Windows.Forms.Screen]::PrimaryScreen.Bounds
$img = New-Object System.Drawing.Bitmap $b.Width, $b.Height
[System.Drawing.Graphics]::FromImage($img).CopyFromScreen($b.Location, [System.Drawing.Point]::Empty, $b.Size)
$img.Save((Join-Path (Resolve-Path $Out) 'screen.png'))
Check 'still not set to start with Windows' ($null -eq (RunEntry))
if (-not $p.HasExited) {
  $kids = Get-CimInstance Win32_Process -Filter "ParentProcessId=$($p.Id)" | ForEach-Object Name
  Say "programs under SpoX now: $($kids -join ', ')"
  $null = $p.CloseMainWindow()
  if (-not $p.WaitForExit(8000)) { Say 'had to stop it'; $p.Kill() }
}

if (-not (Test-Path $run)) { New-Item $run -Force | Out-Null }
# as if "Start with Windows" had been switched on inside SpoX
Set-ItemProperty $run -Name SpoX -Value "`"$exe`" --tray"
Start-Process (Join-Path $dir 'unins000.exe') -Wait -ArgumentList '/VERYSILENT', '/SUPPRESSMSGBOXES', '/NORESTART'
Start-Sleep 3
Check 'SpoX.exe removed' (-not (Test-Path $exe))
Check 'start entry removed with it' ($null -eq (RunEntry))

$ev = Get-Event -SourceIdentifier started | ForEach-Object { $_.SourceEventArgs.NewEvent }
$names = @{}; foreach ($e in $ev) { $names[[uint32]$e.ProcessID] = $e.ProcessName }
Say 'programs started by setup, SpoX or the uninstaller:'
$mine = foreach ($e in $ev) { $by = $names[[uint32]$e.ParentProcessID]; if ($by -match 'spox|old|unins|_iu') { "  $by started $($e.ProcessName)" } }
$mine | ForEach-Object { Say $_ }
Check 'no command-line tools' (-not ($mine -match 'started (reg|cmd|powershell|taskkill|rundll32|conhost)\.exe'))
if ($bad.Count -and -not $NoChecks) { throw "failed: $($bad -join '; ')" }
exit 0
