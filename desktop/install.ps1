$ErrorActionPreference = "Stop"

$ScriptDir = Split-Path -Parent $MyInvocation.MyCommand.Path
$RootDir = Split-Path -Parent $ScriptDir
$InstallDir = Join-Path $env:LOCALAPPDATA "MidiLAN"

New-Item -ItemType Directory -Force -Path (Join-Path $InstallDir "assets") | Out-Null
Copy-Item "$ScriptDir\*.py" $InstallDir -Force
Copy-Item "$RootDir\assets\midilan-icon.*" (Join-Path $InstallDir "assets") -Force -ErrorAction SilentlyContinue

Write-Host "Installing python-rtmidi for Windows MIDI output..."
python -m pip install --user -r (Join-Path $ScriptDir "requirements.txt")

$WshShell = New-Object -ComObject WScript.Shell
$ShortcutPath = Join-Path ([Environment]::GetFolderPath("Desktop")) "MidiLAN Receiver.lnk"
$Shortcut = $WshShell.CreateShortcut($ShortcutPath)
$Shortcut.TargetPath = "pythonw.exe"
$Shortcut.Arguments = "`"$InstallDir\midilan_server.py`""
$Shortcut.WorkingDirectory = $InstallDir
$IconPath = Join-Path $InstallDir "assets\midilan-icon.ico"
if (Test-Path $IconPath) { $Shortcut.IconLocation = $IconPath }
$Shortcut.Save()

Write-Host "Installed MidiLAN Receiver to $InstallDir"
Write-Host "Desktop shortcut created at $ShortcutPath"
Write-Host "Tip: Install Tobias Erichsen's loopMIDI on Windows so DAWs can receive virtual MIDI."
