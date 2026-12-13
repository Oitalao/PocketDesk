# Prepara o Windows para o PocketDesk. Chamado pelo instalador (como administrador).
#   configurar.ps1 -Pasta <pasta do programa> [-Lan] [-Token]   instala ou atualiza
#   configurar.ps1 -Pasta <pasta do programa> -Remover           desfaz (desinstalação)
# Liga a Área de Trabalho Remota com NLA, uma sessão por usuário (o celular volta para a mesma
# sessão), regras de firewall só para o Tailscale (e, com -Lan, também para a rede local), a tarefa
# agendada do ajudante e, com -Token, o serviço da ponte do token. Registro em configurar.log.
param([Parameter(Mandatory = $true)][string]$Pasta, [switch]$Lan, [switch]$Token, [switch]$Remover)
$ErrorActionPreference = 'Stop'
$log = Join-Path $Pasta 'configurar.log'
function Registrar($s) { try { Add-Content -Path $log -Value ((Get-Date -Format 'yyyy-MM-dd HH:mm:ss ') + $s) -Encoding UTF8 } catch { } }

$ts = 'HKLM:\SYSTEM\CurrentControlSet\Control\Terminal Server'
$rdpTcp = "$ts\WinStations\RDP-Tcp"
$pol = 'HKLM:\SOFTWARE\Policies\Microsoft\Windows NT\Terminal Services'
$nossa = 'HKLM:\SOFTWARE\PocketDesk'
$tarefa = 'PocketDesk Helper'
$servico = 'PocketDeskToken'
$regraRdp = 'PocketDesk - Remote Desktop (Tailscale)'
$regraLan = 'PocketDesk - Remote Desktop (local network)'
$regraToken = 'PocketDesk - Token (Tailscale)'
$tailscale = '100.64.0.0/10'

function TirarRegra($nome) { Get-NetFirewallRule -DisplayName $nome -ErrorAction SilentlyContinue | Remove-NetFirewallRule }

function TirarServico {
    if (Get-Service $servico -ErrorAction SilentlyContinue) {
        Stop-Service $servico -Force -ErrorAction SilentlyContinue
        & sc.exe delete $servico | Out-Null
        Registrar 'servico do token removido'
    }
    TirarRegra $regraToken
}

if ($Remover) {
    try { Stop-ScheduledTask -TaskName $tarefa -ErrorAction SilentlyContinue } catch { }
    Unregister-ScheduledTask -TaskName $tarefa -Confirm:$false -ErrorAction SilentlyContinue
    Get-Process PocketDeskHelper -ErrorAction SilentlyContinue | Stop-Process -Force -ErrorAction SilentlyContinue
    TirarServico
    TirarRegra $regraRdp
    TirarRegra $regraLan
    # Devolve a Área de Trabalho Remota como estava antes da instalação.
    $antes = Get-ItemProperty $nossa -ErrorAction SilentlyContinue
    if ($antes -and $null -ne $antes.fDenyTSConnectionsAntes) {
        Set-ItemProperty $ts fDenyTSConnections ([int]$antes.fDenyTSConnectionsAntes)
    }
    if ($antes -and $null -ne $antes.fSingleSessionPerUserAntes) {
        Set-ItemProperty $ts fSingleSessionPerUser ([int]$antes.fSingleSessionPerUserAntes)
    }
    Remove-Item $nossa -Recurse -Force -ErrorAction SilentlyContinue
    Registrar 'desinstalado'
    exit 0
}

try {
    # 1. Área de Trabalho Remota. Guarda o estado anterior (só na primeira instalação).
    if (-not (Test-Path $nossa)) {
        New-Item $nossa -Force | Out-Null
        $a = Get-ItemProperty $ts
        New-ItemProperty $nossa fDenyTSConnectionsAntes -Value ([int]$a.fDenyTSConnections) -PropertyType DWord -Force | Out-Null
        $s = if ($null -ne $a.fSingleSessionPerUser) { [int]$a.fSingleSessionPerUser } else { 1 }
        New-ItemProperty $nossa fSingleSessionPerUserAntes -Value $s -PropertyType DWord -Force | Out-Null
    }
    Set-ItemProperty $ts fDenyTSConnections 0 -Type DWord
    Set-ItemProperty $ts fSingleSessionPerUser 1 -Type DWord
    Set-ItemProperty $rdpTcp UserAuthentication 1 -Type DWord
    # Avisos de "ainda estou aqui" a cada minuto: a sessão não cai à toa no celular.
    if (-not (Test-Path $pol)) { New-Item $pol -Force | Out-Null }
    Set-ItemProperty $pol KeepAliveEnable 1 -Type DWord
    Set-ItemProperty $pol KeepAliveInterval 1 -Type DWord
    $porta = [int](Get-ItemProperty $rdpTcp).PortNumber
    if (-not $porta) { $porta = 3389 }
    Registrar "area de trabalho remota ligada (porta $porta)"

    # 2. Firewall: só aparelhos do Tailscale; com -Lan, também a rede local (Wi-Fi de casa).
    TirarRegra $regraRdp
    TirarRegra $regraLan
    foreach ($p in 'TCP', 'UDP') {
        New-NetFirewallRule -DisplayName $regraRdp -Direction Inbound -Protocol $p -LocalPort $porta -RemoteAddress $tailscale -Action Allow -Profile Any | Out-Null
        if ($Lan) { New-NetFirewallRule -DisplayName $regraLan -Direction Inbound -Protocol $p -LocalPort $porta -RemoteAddress LocalSubnet -Action Allow -Profile Private, Domain | Out-Null }
    }
    Registrar ("firewall: tailscale" + $(if ($Lan) { ' + rede local' } else { '' }))

    # 3. Ajudante: abre no logon de qualquer usuário, a cada conexão remota e ao desbloquear;
    #    se fechar, volta em até 5 minutos. Elevado, para alcançar janelas de administrador.
    $exe = Join-Path $Pasta 'PocketDeskHelper.exe'
    $xml = @"
<?xml version="1.0" encoding="UTF-16"?>
<Task version="1.3" xmlns="http://schemas.microsoft.com/windows/2004/02/mit/task">
  <RegistrationInfo><Description>PocketDesk Helper: tells the phone when a text field gets the focus.</Description></RegistrationInfo>
  <Principals>
    <Principal id="Usuarios">
      <GroupId>S-1-5-32-545</GroupId>
      <RunLevel>HighestAvailable</RunLevel>
    </Principal>
  </Principals>
  <Settings>
    <DisallowStartIfOnBatteries>false</DisallowStartIfOnBatteries>
    <StopIfGoingOnBatteries>false</StopIfGoingOnBatteries>
    <ExecutionTimeLimit>PT0S</ExecutionTimeLimit>
    <MultipleInstancesPolicy>IgnoreNew</MultipleInstancesPolicy>
    <RestartOnFailure><Count>999</Count><Interval>PT1M</Interval></RestartOnFailure>
    <StartWhenAvailable>true</StartWhenAvailable>
    <IdleSettings><StopOnIdleEnd>false</StopOnIdleEnd><RestartOnIdle>false</RestartOnIdle></IdleSettings>
  </Settings>
  <Triggers>
    <LogonTrigger><Repetition><Interval>PT5M</Interval></Repetition></LogonTrigger>
    <SessionStateChangeTrigger><StateChange>RemoteConnect</StateChange></SessionStateChangeTrigger>
    <SessionStateChangeTrigger><StateChange>SessionUnlock</StateChange></SessionStateChangeTrigger>
  </Triggers>
  <Actions Context="Usuarios">
    <Exec><Command>$exe</Command></Exec>
  </Actions>
</Task>
"@
    Register-ScheduledTask -TaskName $tarefa -Xml $xml -Force | Out-Null
    Registrar 'tarefa do ajudante registrada'

    # 4. Ponte do token (opcional).
    if ($Token) {
        $segredo = Join-Path $Pasta 'PocketDeskToken.segredo'
        if (-not (Test-Path $segredo)) {
            $b = New-Object byte[] 32
            [Security.Cryptography.RandomNumberGenerator]::Create().GetBytes($b)
            [IO.File]::WriteAllText($segredo, (($b | ForEach-Object { $_.ToString('x2') }) -join ''))
        }
        # Só o sistema e os administradores leem a chave.
        & icacls.exe $segredo /inheritance:r /grant:r '*S-1-5-18:F' '*S-1-5-32-544:F' | Out-Null
        $ini = Join-Path $Pasta 'PocketDeskToken.ini'
        if (-not (Test-Path $ini)) {
            [IO.File]::WriteAllLines($ini, [string[]]@(
                '# PocketDesk Token',
                '# escutar=auto: only on this computer''s Tailscale address',
                'escutar=auto',
                'porta=43893',
                '# permitir=tailscale: any device of your Tailscale network that knows the key;',
                '# or a list of Tailscale addresses separated by commas',
                'permitir=tailscale'))
        }
        $bin = Join-Path $Pasta 'PocketDeskToken.exe'
        if (Get-Service $servico -ErrorAction SilentlyContinue) {
            Stop-Service $servico -Force -ErrorAction SilentlyContinue
            & sc.exe config $servico binPath= "`"$bin`"" DisplayName= 'PocketDesk Token' | Out-Null
        } else {
            New-Service -Name $servico -BinaryPathName "`"$bin`"" -DisplayName 'PocketDesk Token' -Description 'PocketDesk: lets the phone session use the smart card or token plugged into this computer. Listens only on Tailscale.' -StartupType Automatic | Out-Null
            & sc.exe failure $servico reset= 86400 actions= restart/5000/restart/5000/restart/30000 | Out-Null
            & sc.exe failureflag $servico 1 | Out-Null
        }
        TirarRegra $regraToken
        New-NetFirewallRule -DisplayName $regraToken -Direction Inbound -Protocol TCP -LocalPort 43893 -RemoteAddress $tailscale -Action Allow -Profile Any | Out-Null
        Start-Service $servico
        Registrar 'ponte do token instalada'
    } else {
        TirarServico
    }
    Registrar 'pronto'
    exit 0
} catch {
    Registrar ("ERRO: " + $_.Exception.Message)
    exit 1
}
