@echo off
rem Compila o PocketDeskToken.exe (servico do Windows, x64, .NET Framework 4).
rem Uso: build.cmd [pasta de saida]   (padrao: esta pasta)
set SAIDA=%~dp0
if not "%~1"=="" set SAIDA=%~1\
"%WINDIR%\Microsoft.NET\Framework64\v4.0.30319\csc.exe" /nologo /optimize+ /platform:x64 /target:exe /out:"%SAIDA%PocketDeskToken.exe" /r:System.ServiceProcess.dll "%~dp0PocketDeskToken.cs"
