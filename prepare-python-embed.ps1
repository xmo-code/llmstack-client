# 准备嵌入式 Python（Windows，64 位），输出到 target\python-embed
# 用法：powershell -ExecutionPolicy Bypass -File prepare-python-embed.ps1
# 说明：脚本只下载官方 embeddable zip 到 target\_cache 并解压，不改系统环境。
$ErrorActionPreference = "Stop"
$root = Split-Path -Parent $MyInvocation.MyCommand.Path
$version = "3.12.10"
$cache = Join-Path $root "target\_cache"
$out = Join-Path $root "target\python-embed"
$zip = Join-Path $cache "python-$version-embed-amd64.zip"

New-Item -ItemType Directory -Force -Path $cache | Out-Null
if (-not (Test-Path $zip)) {
    $url = "https://www.python.org/ftp/python/$version/python-$version-embed-amd64.zip"
    Write-Host "下载 $url"
    Invoke-WebRequest -Uri $url -OutFile $zip
}
if (Test-Path $out) { Remove-Item $out -Recurse -Force }
New-Item -ItemType Directory -Force -Path $out | Out-Null
Expand-Archive -Path $zip -DestinationPath $out -Force

# 开启 site-packages 支持（如需以后装包）
$pth = Join-Path $out "python312._pth"
if (Test-Path $pth) {
    $content = Get-Content $pth
    if ($content -notcontains "import site") { Add-Content $pth "import site" }
}

Write-Host "Python embed 已就绪: $out"
Get-ChildItem $out | Select-Object Name, Length
