# Installs the app as a person would, opens a comic by its file, then a second one, and looks at what happened.
$ErrorActionPreference = 'Stop'
Add-Type -AssemblyName System.Drawing, System.Windows.Forms
New-Item -ItemType Directory -Force shots, comics | Out-Null

function Shot($name) {
  $b = [System.Windows.Forms.Screen]::PrimaryScreen.Bounds; $i = New-Object System.Drawing.Bitmap $b.Width, $b.Height
  $g = [System.Drawing.Graphics]::FromImage($i); $g.CopyFromScreen($b.Location, [System.Drawing.Point]::Empty, $b.Size); $i.Save("$PWD/shots/$name.png")
}
function Check($what, $ok) { if ($ok) { "ok: $what" } else { Shot 'failed'; throw "Failed: $what" } }
function Comic($name, $color) {
  $pages = New-Item -ItemType Directory "comics/$name"
  foreach ($n in 1..3) { $i = New-Object System.Drawing.Bitmap 600, 900; [System.Drawing.Graphics]::FromImage($i).Clear([System.Drawing.Color]::$color); $i.Save("$pages/$n.png") }
  Compress-Archive "$pages/*" "comics/$name.zip"; Move-Item "comics/$name.zip" "comics/$name.cbz"; (Resolve-Path "comics/$name.cbz").Path
}

$setup = Start-Process (Get-Item out/*.exe).FullName -ArgumentList '/quiet' -PassThru
Check 'the installer finishes' ($setup.WaitForExit(180000))
$app = Get-ChildItem $env:LOCALAPPDATA, $env:ProgramFiles -Filter 'FUK READER.exe' -Recurse -Depth 3 -ErrorAction SilentlyContinue | Select-Object -First 1
Check 'the app is installed' ($null -ne $app)
Check '.cbz and .cbr belong to it' ((cmd /c assoc .cbz) -and (cmd /c assoc .cbr))

$first = Comic 'Red 001' 'Red'; $second = Comic 'Blue 001' 'Blue'
Start-Process $first; Start-Sleep 20; Shot '1-first'
$data = "$env:LOCALAPPDATA/app.fukreader/data"
Check 'it keeps its library in AppData' (Test-Path "$data/library.db")
Check 'it is running' (@(Get-Process 'FUK READER' -ErrorAction SilentlyContinue).Count -ge 1)
$window = @(Get-Process 'FUK READER' | Where-Object MainWindowHandle -ne 0)
Check 'it has a window' ($window.Count -eq 1)
Start-Process $second; Start-Sleep 10; Shot '2-second'
$after = @(Get-Process 'FUK READER' | Where-Object MainWindowHandle -ne 0)
Check 'the second comic went to the same window' ($after.Count -eq 1 -and $after[0].Id -eq $window[0].Id)
