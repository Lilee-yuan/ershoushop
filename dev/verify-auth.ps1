# 仅复用本机的独立阶段三测试库。两个服务共享测试 JWT 密钥和 Redis 数据库 12。
$ErrorActionPreference='Stop'
Set-Location (Split-Path $PSScriptRoot -Parent)
if (!(Test-Path .local/admin-password)) {throw '请先启动本机开发环境'}
if (Get-NetTCPConnection -State Listen -LocalPort 18083,18084 -ErrorAction SilentlyContinue) {throw '测试端口已占用'}
$env:MYSQL_PWD='mall_local'
$mysqlArgs=@('--no-defaults','-h','127.0.0.1','-P13306','-umall','stage3_check')
'SELECT 1' | mysql @mysqlArgs | Out-Null
if ($LASTEXITCODE -ne 0) {throw '需提前准备专用 stage3_check 测试库'}
Copy-Item backend/mall-boot/target/mall-boot-1.0-SNAPSHOT.jar .local/test3.jar -Force
$env:SPRING_PROFILES_ACTIVE='local'
$env:WX_MOCK='true'
$env:DEMO_ADMIN_PASSWORD=Get-Content .local/admin-password
$env:JWT_SECRET=[guid]::NewGuid().ToString('N')
$env:SPRING_DATA_REDIS_DATABASE='12'
$env:DB_URL='jdbc:mysql://127.0.0.1:13306/stage3_check?allowPublicKeyRetrieval=true&sslMode=DISABLED'
$env:REDIS_PORT='16379'
$env:SERVER_ADDRESS='127.0.0.1'
$env:DB_USER='mall'
$env:DB_PASSWORD='mall_local'
$servers=@()
$java = if ($env:JAVA_HOME) {
    Join-Path $env:JAVA_HOME 'bin/java.exe'
} else {
    (Get-Command java.exe -CommandType Application -ErrorAction Stop).Source
}
if (!(Test-Path -LiteralPath $java)) { throw '请配置 JAVA_HOME 或将 JDK 17 的 bin 目录加入 PATH' }
try {
    foreach($port in 18083,18084){
        $env:WX_MOCK_ACCOUNT="test$port"
        $env:SERVER_PORT="$port"
        $server=Start-Process -FilePath $java -ArgumentList '-jar .local/test3.jar' -WindowStyle Hidden -PassThru -RedirectStandardOutput "$PWD/.local/$port.log" -RedirectStandardError "$PWD/.local/$port.err"
        $servers+=$server
        for($i=0;$i -lt 60;$i++){
            if($server.HasExited){throw "服务退出，请检查 .local/$port.log"}
            try {
                if((Invoke-RestMethod "http://127.0.0.1:$port/actuator/health" -TimeoutSec 2).status -eq 'UP'){break}
            } catch {}
            Start-Sleep 1
        }
        if($i -eq 60){throw "等待端口 $port 超时"}
    }
    Start-Sleep 2
    "INSERT INTO admin_account(username,password_hash,role_code,development) SELECT 'local-operator',password_hash,'OPERATOR',TRUE FROM admin_account WHERE username='local-admin' ON DUPLICATE KEY UPDATE password_hash=VALUES(password_hash);" | mysql @mysqlArgs
    if ($LASTEXITCODE -ne 0) {throw '测试账号准备失败'}
    node dev/verify-auth.mjs
    if ($LASTEXITCODE -ne 0) {throw '认证回归测试失败，限流窗口为 60 秒'}
} finally {
    foreach($server in $servers){if(!$server.HasExited){Stop-Process -InputObject $server}}
}
