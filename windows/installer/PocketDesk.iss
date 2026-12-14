; Instalador do PocketDesk para Windows (Inno Setup 6). Gerado por build-windows.ps1.
; Precisa de administrador: liga a Área de Trabalho Remota, cria regras de firewall, a tarefa do
; ajudante e (opcional) o serviço da ponte do token. O trabalho fica em configurar.ps1.

#define Nome "PocketDesk"
#ifndef Versao
  #define Versao "1.6.0"
#endif
#ifndef Origem
  #define Origem "..\..\dist\windows"
#endif

[Setup]
AppId={{5D3B8C2E-7A41-4F09-B6E2-0C9A4D71E3F5}
AppName={#Nome}
AppVersion={#Versao}
AppVerName={#Nome} {#Versao}
AppPublisher=Oitalao
AppPublisherURL=https://github.com/Oitalao/PocketDesk
AppSupportURL=https://github.com/Oitalao/PocketDesk/issues
AppUpdatesURL=https://github.com/Oitalao/PocketDesk/releases
VersionInfoVersion={#Versao}
VersionInfoDescription={#Nome} Setup
DefaultDirName={autopf}\{#Nome}
DisableDirPage=yes
DisableProgramGroupPage=yes
PrivilegesRequired=admin
ArchitecturesAllowed=x64compatible
ArchitecturesInstallIn64BitMode=x64compatible
MinVersion=10.0.17763
OutputDir={#Origem}\..
OutputBaseFilename={#Nome}-{#Versao}-setup
SetupIconFile=..\helper\pocketdesk.ico
UninstallDisplayIcon={app}\PocketDeskHelper.exe
UninstallDisplayName={#Nome}
WizardStyle=modern
Compression=lzma2/ultra64
SolidCompression=yes
CloseApplications=no
RestartApplications=no
ShowLanguageDialog=no
LanguageDetectionMethod=uilanguage

[Languages]
Name: "en"; MessagesFile: "compiler:Default.isl"
Name: "pt"; MessagesFile: "compiler:Languages\BrazilianPortuguese.isl"

[CustomMessages]
en.SemHome=PocketDesk needs Windows 10 or 11 Pro, Enterprise or Education.%n%nThis computer has Windows Home, which cannot receive Remote Desktop connections, so PocketDesk would not work here. Nothing was installed.
pt.SemHome=O PocketDesk precisa do Windows 10 ou 11 Pro, Enterprise ou Education.%n%nEste computador tem o Windows Home, que não aceita conexões de Área de Trabalho Remota; o PocketDesk não funcionaria aqui. Nada foi instalado.
en.TarefaLan=Also allow connections from the local network (home Wi-Fi), not only through Tailscale
pt.TarefaLan=Aceitar também conexões da rede local (Wi-Fi de casa), não só pelo Tailscale
en.TarefaToken=Token bridge: use a smart card or USB token plugged into this computer inside the phone session (advanced)
pt.TarefaToken=Ponte do token: usar no celular o token ou cartão inteligente plugado neste computador (avançado)
en.Configurando=Setting up Remote Desktop, firewall and the helper...
pt.Configurando=Preparando a Área de Trabalho Remota, o firewall e o ajudante...
en.FalhouConfigurar=Setup could not finish preparing Windows. Details are in configurar.log, in the program folder (%1).
pt.FalhouConfigurar=Não deu para terminar de preparar o Windows. Os detalhes estão em configurar.log, na pasta do programa (%1).
en.Pronto=PocketDesk is ready on this computer.%n%nNow install the PocketDesk app on your Android phone and add this computer: its Tailscale address, your Windows user name (for a Microsoft account, the e-mail) and your Windows password (not the PIN).
pt.Pronto=O PocketDesk está pronto neste computador.%n%nAgora instale o app PocketDesk no celular Android e adicione este computador: o endereço dele no Tailscale, o seu usuário do Windows (com conta Microsoft, o e-mail) e a sua senha do Windows (não o PIN).
en.ChaveToken=Token key (in the app: Edit computer > Token key). Select it and copy:
pt.ChaveToken=Chave do token (no app: Editar computador > Chave do token). Selecione e copie:

[Tasks]
Name: "lan"; Description: "{cm:TarefaLan}"; Flags: unchecked
Name: "token"; Description: "{cm:TarefaToken}"; Flags: unchecked

[Files]
Source: "{#Origem}\PocketDeskHelper.exe"; DestDir: "{app}"; Flags: ignoreversion
Source: "{#Origem}\PocketDeskToken.exe"; DestDir: "{app}"; Flags: ignoreversion
Source: "{#Origem}\configurar.ps1"; DestDir: "{app}"; Flags: ignoreversion
Source: "{#Origem}\LICENSE.txt"; DestDir: "{app}"; Flags: ignoreversion
Source: "{#Origem}\NOTICE.txt"; DestDir: "{app}"; Flags: ignoreversion

[Icons]
; O ajudante não tem janela; o atalho serve para abri-lo de novo pelo Iniciar, se precisar.
Name: "{autoprograms}\{#Nome}"; Filename: "{app}\PocketDeskHelper.exe"

[Run]
; O ajudante sobe sozinho pela tarefa agendada; aqui só abre já, sem esperar o próximo logon.
Filename: "{app}\PocketDeskHelper.exe"; Flags: nowait runasoriginaluser skipifdoesntexist

[UninstallRun]
Filename: "powershell.exe"; Parameters: "-NoProfile -ExecutionPolicy Bypass -File ""{app}\configurar.ps1"" -Pasta ""{app}"" -Remover"; Flags: runhidden waituntilterminated; RunOnceId: "Remover"

[UninstallDelete]
Type: files; Name: "{app}\configurar.log"
Type: files; Name: "{app}\PocketDeskToken.log"
Type: files; Name: "{app}\PocketDeskToken.log.1"
Type: files; Name: "{app}\PocketDeskToken.ini"
Type: files; Name: "{app}\PocketDeskToken.segredo"

[Code]
function EhWindowsHome(): Boolean;
var
  Edicao: String;
begin
  Result := False;
  if RegQueryStringValue(HKLM, 'SOFTWARE\Microsoft\Windows NT\CurrentVersion', 'EditionID', Edicao) then
    Result := Pos('core', Lowercase(Edicao)) = 1;
end;

function InitializeSetup(): Boolean;
begin
  Result := True;
  if EhWindowsHome() then
  begin
    SuppressibleMsgBox(CustomMessage('SemHome'), mbCriticalError, MB_OK, IDOK);
    Result := False;
  end;
end;

// Fecha o ajudante e para o serviço do token antes de trocar os arquivos.
function PrepareToInstall(var NeedsRestart: Boolean): String;
var
  R: Integer;
begin
  Exec('taskkill.exe', '/IM PocketDeskHelper.exe /F', '', SW_HIDE, ewWaitUntilTerminated, R);
  Exec('sc.exe', 'stop PocketDeskToken', '', SW_HIDE, ewWaitUntilTerminated, R);
  Sleep(1500);
  Result := '';
end;

var
  Configurado: Boolean;

procedure CurStepChanged(CurStep: TSetupStep);
var
  R: Integer;
  Args: String;
begin
  if CurStep = ssPostInstall then
  begin
    WizardForm.StatusLabel.Caption := CustomMessage('Configurando');
    Args := '-NoProfile -ExecutionPolicy Bypass -File "' + ExpandConstant('{app}\configurar.ps1') + '" -Pasta "' + ExpandConstant('{app}') + '"';
    if WizardIsTaskSelected('lan') then Args := Args + ' -Lan';
    if WizardIsTaskSelected('token') then Args := Args + ' -Token';
    Configurado := Exec('powershell.exe', Args, '', SW_HIDE, ewWaitUntilTerminated, R) and (R = 0);
    if not Configurado then
      SuppressibleMsgBox(FmtMessage(CustomMessage('FalhouConfigurar'), [ExpandConstant('{app}')]), mbError, MB_OK, IDOK);
  end;
end;

procedure CurPageChanged(CurPageID: Integer);
var
  Chave: AnsiString;
  Rotulo: TNewStaticText;
  Caixa: TNewEdit;
begin
  if CurPageID <> wpFinished then Exit;
  if Configurado then
    WizardForm.FinishedLabel.Caption := CustomMessage('Pronto');
  if WizardIsTaskSelected('token') and LoadStringFromFile(ExpandConstant('{app}\PocketDeskToken.segredo'), Chave) then
  begin
    Rotulo := TNewStaticText.Create(WizardForm);
    Rotulo.Parent := WizardForm.FinishedPage;
    Rotulo.Left := WizardForm.FinishedLabel.Left;
    Rotulo.Top := WizardForm.FinishedLabel.Top + WizardForm.FinishedLabel.Height + ScaleY(16);
    Rotulo.Width := WizardForm.FinishedLabel.Width;
    Rotulo.WordWrap := True;
    Rotulo.Caption := CustomMessage('ChaveToken');
    Caixa := TNewEdit.Create(WizardForm);
    Caixa.Parent := WizardForm.FinishedPage;
    Caixa.Left := Rotulo.Left;
    Caixa.Top := Rotulo.Top + Rotulo.Height + ScaleY(6);
    Caixa.Width := WizardForm.FinishedLabel.Width;
    Caixa.ReadOnly := True;
    Caixa.Text := Trim(String(Chave));
  end;
end;
