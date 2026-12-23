param([switch]$SkipTests, [switch]$Installer, [switch]$PackageOnly)
$ErrorActionPreference = 'Stop'
$root = (Resolve-Path -LiteralPath (Split-Path $PSScriptRoot -Parent)).Path
$appVersion = '1.17.9'
$toolsDir = Join-Path $env:LOCALAPPDATA 'WaveCove\build-tools'
& "$PSScriptRoot\bootstrap.ps1"
$mavenArgs = @('-B', '-ntp', 'package')
if ($SkipTests) { $mavenArgs += '-DskipTests' }
& "$PSScriptRoot\maven.ps1" @mavenArgs
$stamp = Get-Date -Format 'yyyyMMdd-HHmmss-fff'
$stage = Join-Path $toolsDir "package-$stamp"
$inputDir = Join-Path $stage 'input'
$outputDir = Join-Path $stage 'output'
$destination = Join-Path $root "dist\$stamp"
New-Item -ItemType Directory -Force -Path "$inputDir\lib", $outputDir, $destination | Out-Null
Copy-Item -LiteralPath "$root\client\target\client-1.0.0.jar" -Destination $inputDir
Get-ChildItem -LiteralPath "$root\client\target\lib" -Filter '*.jar' | Copy-Item -Destination "$inputDir\lib"
$jpackage = Join-Path $toolsDir 'jdk-21.0.13+9\bin\jpackage.exe'
& $jpackage --type app-image --icon "$PSScriptRoot\wavecove.ico" --name 'Wave Cove' --app-version $appVersion --vendor 'Wave Cove' --input $inputDir --dest $outputDir --main-jar client-1.0.0.jar --main-class br.com.wavecove.client.Launcher --add-modules 'java.base,java.desktop,java.logging,java.net.http,java.prefs,java.xml,java.sql,jdk.unsupported,jdk.crypto.ec' --java-options '-Dfile.encoding=UTF-8'
if ($LASTEXITCODE -ne 0) { throw 'Falha ao gerar aplicativo Windows.' }
$javaLauncher = Join-Path (Split-Path -Parent $jpackage) 'javaw.exe'
Copy-Item -LiteralPath $javaLauncher -Destination "$outputDir\Wave Cove\runtime\bin\javaw.exe"
Copy-Item -LiteralPath "$PSScriptRoot\Abrir Wave Cove.cmd" -Destination "$outputDir\Wave Cove"
Copy-Item -LiteralPath "$root\docs\COMO-USAR.txt" -Destination "$outputDir\Wave Cove\COMO-USAR.txt"
Copy-Item -LiteralPath "$root\docs\CONEXAO-ONLINE.txt" -Destination "$outputDir\Wave Cove\CONEXAO-ONLINE.txt"
Copy-Item -LiteralPath "$root\docs\CHAMADAS-DE-VOZ.txt" -Destination "$outputDir\Wave Cove\CHAMADAS-DE-VOZ.txt"
Copy-Item -LiteralPath "$root\client\src\main\resources\fonts\OFL.txt" -Destination "$outputDir\Wave Cove\FONTE-LICENCA.txt"
if ($Installer) {
    $oldPath = $env:PATH
    try {
        $env:PATH = "$toolsDir\wix;$oldPath"
        if (!(Get-Command candle.exe -ErrorAction SilentlyContinue)) { throw 'Instalador requer WiX 3 no PATH ou no cache build-tools\wix.' }
        & $jpackage --type msi --name 'Wave Cove' --app-version $appVersion --vendor 'Wave Cove' --app-image "$outputDir\Wave Cove" --dest $destination --win-per-user-install --win-menu --win-shortcut --win-dir-chooser --win-upgrade-uuid 'e867db01-367c-4476-946e-caf47e45309e'
        if ($LASTEXITCODE -ne 0) { throw 'Falha ao gerar instalador MSI.' }
    } finally { $env:PATH = $oldPath }
}
Compress-Archive -LiteralPath "$outputDir\Wave Cove" -DestinationPath "$destination\Wave-Cove-Windows-x64.zip"
Copy-Item -LiteralPath "$outputDir\Wave Cove" -Destination $destination -Recurse
Get-ChildItem -LiteralPath $destination -File | Get-FileHash -Algorithm SHA256 | ForEach-Object { "$($_.Hash)  $([IO.Path]::GetFileName($_.Path))" } | Set-Content -LiteralPath "$destination\SHA256SUMS.txt"
if ($PackageOnly) {
    Write-Output "Pacote Windows pronto: $destination"
    return
}
$appFolder = Join-Path $root 'Wave Cove'
$launcher = Join-Path $appFolder 'Wave Cove.exe'
$portableJava = Join-Path $appFolder 'runtime\bin\javaw.exe'
$stagedApp = (Resolve-Path -LiteralPath (Join-Path $destination 'Wave Cove')).Path
$distributionRoot = (Resolve-Path -LiteralPath (Join-Path $root 'dist')).Path
$releaseFolder = (Resolve-Path -LiteralPath $destination).Path
if ((Split-Path $releaseFolder -Parent) -ne $distributionRoot -or (Split-Path $stagedApp -Parent) -ne $releaseFolder) {
    throw 'O pacote deve ser preparado dentro da pasta dist do projeto.'
}
$backup = Join-Path $releaseFolder 'Wave Cove-anterior'
$backedUp = $false
if (Test-Path -LiteralPath $appFolder) {
    $current = Get-Item -LiteralPath $appFolder -Force
    if ($current.FullName -ne $appFolder -or $current.Attributes.HasFlag([IO.FileAttributes]::ReparsePoint) -or
        !(Test-Path -LiteralPath $launcher -PathType Leaf) -or
        !(Test-Path -LiteralPath (Join-Path $appFolder 'app\Wave Cove.cfg') -PathType Leaf)) {
        throw "A pasta Wave Cove já existe e não foi reconhecida como aplicativo portátil. O novo pacote está em $releaseFolder."
    }
    if (Get-Process -Name 'Wave Cove',javaw -ErrorAction SilentlyContinue | Where-Object { $_.Path -in @($launcher, $portableJava) }) {
        throw "Feche o Wave Cove para atualizar a pasta do projeto. O novo pacote está em $releaseFolder."
    }
    [IO.Directory]::Move($appFolder, $backup)
    $backedUp = $true
}
try {
    [IO.Directory]::Move($stagedApp, $appFolder)
} catch {
    if ($backedUp -and !(Test-Path -LiteralPath $appFolder)) {
        [IO.Directory]::Move($backup, $appFolder)
    }
    throw
}
$shortcut = (New-Object -ComObject WScript.Shell).CreateShortcut((Join-Path $root 'Abrir Wave Cove.lnk'))
$shortcut.TargetPath = $portableJava
$shortcut.Arguments = '-Dfile.encoding=UTF-8 -jar "app\client-1.0.0.jar"'
$shortcut.WorkingDirectory = $appFolder
$shortcut.IconLocation = "$launcher,0"
$shortcut.Description = 'Abrir Wave Cove'
$shortcut.Save()
Write-Output "Pacote Windows pronto: $destination"
Write-Output "Aplicativo portátil: $(Join-Path $appFolder 'Abrir Wave Cove.cmd')"
