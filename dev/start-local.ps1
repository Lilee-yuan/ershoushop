# 当前 Windows 工作区的开发预览，复用独立测试库，不触碰系统 MySQL 服务。
$ErrorActionPreference = 'Stop'
Set-Location (Split-Path $PSScriptRoot -Parent)
if (!(Test-Path '.local/db-root') -or !(Test-Path '.local/data/auto.cnf')) {
    throw '本地测试库未准备好。新工作区请按 README 使用 Compose 或已有数据库。'
}
function Test-LocalPort([int]$Port) {
    $socket = [System.Net.Sockets.TcpClient]::new()
    try { $socket.Connect('127.0.0.1', $Port); return $true }
    catch { return $false }
    finally { $socket.Dispose() }
}
function Confirm-LocalService([string]$Name, [int]$Port) {
    if (!(Test-LocalPort $Port)) { return $false }
    $ownerId = (Get-NetTCPConnection -LocalPort $Port -State Listen | Select-Object -First 1).OwningProcess
    $parentId = (Get-CimInstance Win32_Process -Filter "ProcessId=$ownerId").ParentProcessId
    if (!(Test-Path ".local/$Name.pid") -or [int](Get-Content ".local/$Name.pid") -notin @($ownerId,$parentId)) {
        throw "端口 $Port 已被其他服务使用，未连接。"
    }
    return $true
}
if (!(Confirm-LocalService mysql 13306)) {
    $link = Get-Content .local/junction
    $target = (Resolve-Path .local/data).Path
    if (!(Test-Path -LiteralPath $link)) {
        New-Item -ItemType Junction -Path $link -Target $target | Out-Null
    }
    if ((Get-Item -LiteralPath $link).Target -ne $target) { throw '请核对本地数据库目录' }
    $server = Start-Process mysqld -WindowStyle Hidden -PassThru -ArgumentList "--no-defaults --datadir=$link --port=13306 --bind-address=127.0.0.1 --mysqlx=0 --console" -RedirectStandardError "$PWD/.local/mysql.log"
    $server.Id | Set-Content .local/mysql.pid
}
if (!(Confirm-LocalService redis 16379)) {
    $redis = (Get-ChildItem .local/redis -Filter redis-server.exe -Recurse | Select-Object -First 1).FullName
    $server = Start-Process $redis -WindowStyle Hidden -PassThru -ArgumentList '--bind 127.0.0.1 --port 16379' -WorkingDirectory "$PWD/.local"
    $server.Id | Set-Content .local/redis.pid
}
for ($i=0; $i -lt 30; $i++) {
    if ((Confirm-LocalService mysql 13306) -and (Confirm-LocalService redis 16379)) {break}
    Start-Sleep 1
}
if ($i -eq 30) {throw '存储服务未启动，请检查 .local/mysql.log'}
$env:DB_URL = 'jdbc:mysql://127.0.0.1:13306/secondhand_mall?serverTimezone=Asia/Shanghai&allowPublicKeyRetrieval=true&sslMode=DISABLED'
$env:DB_USER = 'mall'
$env:DB_PASSWORD = 'mall_local'
$env:SERVER_ADDRESS = '127.0.0.1'
$env:SERVER_PORT = '18081'
$env:REDIS_HOST = '127.0.0.1'
$env:REDIS_PORT = '16379'
if (!(Test-LocalPort 18081)) {
    $env:SPRING_PROFILES_ACTIVE = 'local'
    $env:WX_MOCK = 'true'
    $env:AI_MOCK = 'true'
    if (!(Test-Path .local/admin-password)) { [guid]::NewGuid().ToString("N") | Set-Content .local/admin-password }
    $env:DEMO_ADMIN_PASSWORD = Get-Content .local/admin-password
    Copy-Item backend/mall-boot/target/mall-boot-1.0-SNAPSHOT.jar .local/preview.jar -Force
    java -jar .local/preview.jar
} else {
    Write-Output '端口 18081 已占用，未重复启动 Java。'
}
