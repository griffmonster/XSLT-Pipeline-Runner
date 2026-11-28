# Builds a Windows .msi installer (needs WiX Toolset 3.x), or a PORTABLE zip with:
#   $env:PKG_TYPE = 'app-image'; packaging\package.ps1      (no WiX, no admin rights needed)
# Needs: JDK 21+ (with jpackage) and Maven on PATH.
# Run from anywhere:  powershell -ExecutionPolicy Bypass -File packaging\package.ps1
$ErrorActionPreference = 'Stop'
Set-Location (Join-Path $PSScriptRoot '..')

# Find JDK tools on PATH, or via JAVA_HOME, and fail early with a clear message
function Find-JdkTool($name) {
  $cmd = Get-Command $name -ErrorAction SilentlyContinue
  if ($cmd) { return $cmd.Source }
  if ($env:JAVA_HOME) {
    $p = Join-Path $env:JAVA_HOME "bin\$name.exe"
    if (Test-Path $p) { return $p }
  }
  throw "Cannot find '$name'. Install a full JDK 21+ (not just a JRE), e.g. 'winget install EclipseAdoptium.Temurin.21.JDK', then open a NEW terminal. (JAVA_HOME is '$env:JAVA_HOME')"
}
$JDeps    = Find-JdkTool 'jdeps'
$JPackage = Find-JdkTool 'jpackage'
$jv = (& $JPackage --version) -join ''
if ([int]($jv.Split('.')[0]) -lt 18) { throw "JDK 21 or newer is required (found jpackage $jv)." }

$AppName   = if ($env:APP_NAME)  { $env:APP_NAME }  else { 'XSLT Pipeline Runner' }
$Vendor    = if ($env:VENDOR)    { $env:VENDOR }    else { 'Your Name' }
$Type      = if ($env:PKG_TYPE)  { $env:PKG_TYPE }  else { 'msi' }
$MainClass = 'com.example.saxongui.ui.Launcher'

# Read the version from pom.xml directly (PowerShell mangles -Dexpression=project.version)
$Version = ([xml](Get-Content -Raw pom.xml)).project.version.Trim()
$Jar = "saxon-gui-$Version.jar"

Write-Host '==> Building fat jar and licence report'
mvn -B -q -Prelease clean package
if ($LASTEXITCODE -ne 0) { throw 'Maven build failed' }

Write-Host '==> Assembling licence files'
Remove-Item -Recurse -Force target\input, target\app-content -ErrorAction SilentlyContinue
New-Item -ItemType Directory -Force target\input, target\app-content\licenses\third-party | Out-Null
Copy-Item "target\$Jar" target\input\
Copy-Item LICENSE, NOTICE.txt target\app-content\licenses\
Get-ChildItem target -Recurse -Filter THIRD-PARTY.txt | Copy-Item -Destination target\app-content\licenses\third-party\
if (Test-Path target\generated-resources\licenses) {
  Copy-Item target\generated-resources\licenses\* target\app-content\licenses\third-party\ -Recurse -Force
}

Write-Host '==> Working out which Java modules the runtime needs'
$mods  = (& $JDeps --ignore-missing-deps --print-module-deps --multi-release base "target\$Jar" 2>$null)
$extra = 'java.desktop,java.xml,java.logging,java.prefs,java.naming,jdk.unsupported,jdk.xml.dom'
if ($mods) { $mods = "$mods,$extra" } else { $mods = $extra }

Write-Host "==> jpackage ($Type)"
New-Item -ItemType Directory -Force dist | Out-Null
Remove-Item -Recurse -Force "dist\$AppName" -ErrorAction SilentlyContinue
$jpArgs = @(
  '--type', $Type, '--name', $AppName, '--app-version', $Version, '--vendor', $Vendor,
  '--description', 'GUI for XSLT transformations and pipelines, powered by Saxon-HE',
  '--input', 'target\input', '--main-jar', $Jar, '--main-class', $MainClass,
  '--add-modules', $mods, '--app-content', 'target\app-content',
  '--dest', 'dist'
)
if ($Type -ne 'app-image') { $jpArgs += @('--license-file', 'LICENSE') }
if ($Type -eq 'msi' -or $Type -eq 'exe') {
  # Keep this UUID fixed for the life of the product so new versions upgrade old ones.
  $jpArgs += @('--win-menu', '--win-shortcut', '--win-dir-chooser', '--win-upgrade-uuid', '6ac887da-8a95-4292-b649-382c29247ffa')
}
& $JPackage @jpArgs
if ($LASTEXITCODE -ne 0) { throw 'jpackage failed' }
if ($Type -eq 'app-image') {
  $zip = "dist\$($AppName -replace ' ','-')-$Version-portable-win.zip"
  Remove-Item $zip -ErrorAction SilentlyContinue
  Compress-Archive -Path "dist\$AppName" -DestinationPath $zip
}
Write-Host '==> Done:'; Get-ChildItem dist
