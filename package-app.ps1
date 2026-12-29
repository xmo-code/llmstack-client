# 打包为可独立运行的 app-image（Windows），输出到 target\jpackage\LLMStack Client
# 用法：powershell -ExecutionPolicy Bypass -File package-app.ps1
# 可选：先运行 prepare-python-embed.ps1 生成 target\python-embed，脚本会自动带入。
$ErrorActionPreference = "Stop"
$root = Split-Path -Parent $MyInvocation.MyCommand.Path
Set-Location $root

mvn -q -DskipTests package
if ($LASTEXITCODE -ne 0) { exit $LASTEXITCODE }

Copy-Item "target\llmstack-client.jar" "target\lib\" -Force

$dest = Join-Path $root "target\jpackage"
if (Test-Path $dest) { Remove-Item $dest -Recurse -Force }

# 必须使用 JDK 21 自带的 jpackage（PATH 里可能是 JDK 17 的，会打出不匹配的运行时）
$jpackage = "jpackage"
if ($env:JAVA_HOME) {
    $cand = Join-Path $env:JAVA_HOME "bin\jpackage.exe"
    if (Test-Path $cand) { $jpackage = $cand }
}
Write-Host "使用 jpackage: $jpackage"
$jpVer = & $jpackage --version 2>$null
Write-Host "jpackage 版本: $jpVer"

& $jpackage `
    --type app-image `
    --name "LLMStack Client" `
    --app-version "1.0.0" `
    --input "target\lib" `
    --main-jar "llmstack-client.jar" `
    --main-class com.llmstack.client.Launcher `
    --dest $dest `
    --add-modules java.base,java.desktop,java.logging,java.net.http,java.xml,java.prefs,jdk.unsupported `
    --java-options "-Dfile.encoding=UTF-8"
if ($LASTEXITCODE -ne 0) { exit $LASTEXITCODE }

$appDir = Join-Path $dest "LLMStack Client"
$embed = Join-Path $root "target\python-embed"
if (Test-Path $embed) {
    Copy-Item $embed (Join-Path $appDir "python-embed") -Recurse -Force
    Write-Host "已带入嵌入式 Python"
} else {
    Write-Host "未发现 target\python-embed，运行时将回落到系统 PATH 中的 Python"
}

Write-Host "打包完成: $appDir"
