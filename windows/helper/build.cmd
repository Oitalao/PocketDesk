@echo off
rem Compila o PocketDeskHelper.exe com o compilador C# que vem no Windows (.NET Framework 4).
rem Uso: build.cmd [pasta de saida]   (padrao: esta pasta)
set SAIDA=%~dp0
if not "%~1"=="" set SAIDA=%~1\
set G=%WINDIR%\Microsoft.NET\assembly\GAC_MSIL
set CSC=%WINDIR%\Microsoft.NET\Framework64\v4.0.30319\csc.exe
"%CSC%" /nologo /target:winexe /optimize+ /win32icon:"%~dp0pocketdesk.ico" /out:"%SAIDA%PocketDeskHelper.exe" ^
 /r:"%G%\UIAutomationClient\v4.0_4.0.0.0__31bf3856ad364e35\UIAutomationClient.dll" ^
 /r:"%G%\UIAutomationTypes\v4.0_4.0.0.0__31bf3856ad364e35\UIAutomationTypes.dll" ^
 /r:"%G%\WindowsBase\v4.0_4.0.0.0__31bf3856ad364e35\WindowsBase.dll" ^
 "%~dp0PocketDeskHelper.cs"
