# Builds EgloLamp.exe with the C# compiler that ships with Windows. Nothing to install.
$net = "$env:windir\Microsoft.NET\Framework64\v4.0.30319"; $wm = "$env:windir\System32\WinMetadata"
& "$net\csc.exe" /nologo /out:"$PSScriptRoot\EgloLamp.exe" `
    /r:"$net\System.Runtime.dll" /r:"$net\System.Runtime.WindowsRuntime.dll" /r:"$net\System.Runtime.InteropServices.WindowsRuntime.dll" `
    /r:"$wm\Windows.Foundation.winmd" /r:"$wm\Windows.Devices.winmd" /r:"$wm\Windows.Storage.winmd" "$PSScriptRoot\EgloLamp.cs"
if ($LASTEXITCODE -eq 0) { "Ready: $PSScriptRoot\EgloLamp.exe" }
