# Installs the app as a person would, opens a comic by its file, then a second one, and looks at what happened.
$ErrorActionPreference = 'Stop'
Add-Type -AssemblyName System.Drawing, System.Windows.Forms
New-Item -ItemType Directory -Force shots, comics | Out-Null

function Shot($name) {
  $b = [System.Windows.Forms.Screen]::PrimaryScreen.Bounds; $i = New-Object System.Drawing.Bitmap $b.Width, $b.Height
  $g = [System.Drawing.Graphics]::FromImage($i); $g.CopyFromScreen($b.Location, [System.Drawing.Point]::Empty, $b.Size); $i.Save("$PWD/shots/$name.png")
}
$failed = @()
function Check($what, $ok) { if ($ok) { Write-Host "ok: $what" } else { Write-Host "::error::Failed: $what"; $script:failed += $what } }
function Comic($name, $color) {
  $pages = New-Item -ItemType Directory "comics/$name"
  foreach ($n in 1..3) { $i = New-Object System.Drawing.Bitmap 600, 900; [System.Drawing.Graphics]::FromImage($i).Clear([System.Drawing.Color]::$color); $i.Save("$pages/$n.png") }
  Compress-Archive "$pages/*" "comics/$name.zip"; Move-Item "comics/$name.zip" "comics/$name.cbz"; (Resolve-Path "comics/$name.cbz").Path
}

$setup = Start-Process (Get-Item out/*.exe).FullName -ArgumentList '/quiet' -PassThru
Check 'the installer finishes' ($setup.WaitForExit(180000))
$app = Get-ChildItem $env:LOCALAPPDATA, $env:ProgramFiles -Filter 'FUK READER.exe' -Recurse -Depth 3 -ErrorAction SilentlyContinue | Select-Object -First 1
Check 'the app is installed' ($null -ne $app)
# "assoc" only knows what is registered for everybody; this is installed for one person.
foreach ($e in '.cbz', '.cbr') {
  $kind = (Get-ItemProperty "HKCU:/Software/Classes/$e" -ErrorAction SilentlyContinue).'(default)'
  $command = if ($kind) { (Get-ItemProperty "HKCU:/Software/Classes/$kind/shell/open/command" -ErrorAction SilentlyContinue).'(default)' }
  Write-Host "$e -> $kind -> $command"; Check "$e belongs to it" ($command -like '*FUK READER.exe*%1*')
}
(New-Object -ComObject Shell.Application).MinimizeAll(); Start-Sleep 1

$first = Comic 'Red 001' 'Red'; $second = Comic 'Blue 001' 'Blue'
try { Start-Process $first } catch { Check "opening a comic by its file: $_" $false; Start-Process $app.FullName -ArgumentList "`"$first`"" }
Start-Sleep 20; Shot '1-first'
$data = "$env:LOCALAPPDATA/app.fukreader/data"
Check 'it keeps its library in AppData' (Test-Path "$data/library.db")
Check 'it is running' (@(Get-Process 'FUK READER' -ErrorAction SilentlyContinue).Count -ge 1)
$window = @(Get-Process 'FUK READER' | Where-Object MainWindowHandle -ne 0)
Check 'it has a window' ($window.Count -eq 1)
try { Start-Process $second } catch { Start-Process $app.FullName -ArgumentList "`"$second`"" }
Start-Sleep 10; Shot '2-second'
$after = @(Get-Process 'FUK READER' | Where-Object MainWindowHandle -ne 0)
Check 'the second comic went to the same window' ($after.Count -eq 1 -and $after[0].Id -eq $window[0].Id)
if ($failed) { exit 1 }
