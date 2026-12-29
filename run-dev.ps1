# 开发模式运行：编译打包后以 classpath 方式启动 JavaFX 客户端
# 用法：powershell -ExecutionPolicy Bypass -File run-dev.ps1
$ErrorActionPreference = "Stop"
$root = Split-Path -Parent $MyInvocation.MyCommand.Path
Set-Location $root

mvn -q -DskipTests package
if ($LASTEXITCODE -ne 0) { exit $LASTEXITCODE }

$env:LLMSTACK_WORKDIR = Join-Path $root "run"
$cp = (Join-Path $root "target\classes") + ";" + (Join-Path $root "target\lib\*")
java -Dfile.encoding=UTF-8 -cp $cp com.llmstack.client.Launcher
