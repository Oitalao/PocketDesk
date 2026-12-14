# Builds the Windows part of PocketDesk: PocketDeskHelper.exe, PocketDeskToken.exe and the
# installer dist\PocketDesk-<version>-setup.exe (plus a copy named PocketDesk-setup.exe).
# Needs only Windows (the C# compiler of .NET Framework 4 comes with it) and Inno Setup 6.
#   powershell -ExecutionPolicy Bypass -File windows\build-windows.ps1 [-Versao 1.6.0]
param([string]$Versao = "1.6.0")
$ErrorActionPreference = 'Stop'
$aqui = $PSScriptRoot
$raiz = Split-Path $aqui -Parent
$dist = Join-Path $raiz 'dist'
$saida = Join-Path $dist 'windows'
if (Test-Path $saida) { Remove-Item -Recurse -Force $saida }
New-Item -ItemType Directory -Force $saida | Out-Null

& cmd.exe /c "`"$aqui\helper\build.cmd`" `"$saida`""
if (-not (Test-Path "$saida\PocketDeskHelper.exe")) { throw 'helper build failed' }
& cmd.exe /c "`"$aqui\token\build.cmd`" `"$saida`""
if (-not (Test-Path "$saida\PocketDeskToken.exe")) { throw 'token service build failed' }

# PowerShell 5.1 reads scripts without BOM as ANSI: save configurar.ps1 as UTF-8 with BOM.
$texto = [IO.File]::ReadAllText("$aqui\installer\configurar.ps1", [Text.Encoding]::UTF8)
[IO.File]::WriteAllText("$saida\configurar.ps1", $texto, (New-Object Text.UTF8Encoding $true))
Copy-Item (Join-Path $raiz 'LICENSE') "$saida\LICENSE.txt"
Copy-Item (Join-Path $raiz 'NOTICE') "$saida\NOTICE.txt"

$iscc = @($env:ISCC, "$env:LOCALAPPDATA\Programs\Inno Setup 6\ISCC.exe", "${env:ProgramFiles(x86)}\Inno Setup 6\ISCC.exe", "$env:ProgramFiles\Inno Setup 6\ISCC.exe") |
    Where-Object { $_ -and (Test-Path $_) } | Select-Object -First 1
if (-not $iscc) { throw 'Inno Setup 6 not found (https://jrsoftware.org/isinfo.php)' }
& $iscc /Q "/DVersao=$Versao" "/DOrigem=$saida" "$aqui\installer\PocketDesk.iss"
if ($LASTEXITCODE -ne 0) { throw 'ISCC failed' }
Copy-Item "$dist\PocketDesk-$Versao-setup.exe" "$dist\PocketDesk-setup.exe" -Force
Get-ChildItem $dist -File | Select-Object Name, Length
