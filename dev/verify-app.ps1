# 检查已启动的后端与已构建的两端产物。
param([string]$Api='http://127.0.0.1:8080')
$ErrorActionPreference = 'Stop'
$root = Split-Path $PSScriptRoot -Parent
if ((Invoke-RestMethod "$Api/actuator/health" -TimeoutSec 10).status -ne 'UP') {throw '后端不健康'}
if ((Invoke-WebRequest "$Api/swagger-ui/index.html" -TimeoutSec 10).StatusCode -ne 200) {throw 'Swagger 不可访问'}
if (!(Invoke-RestMethod "$Api/v3/api-docs" -TimeoutSec 10).openapi) {throw 'OpenAPI 缺失'}
'PASS 后端健康与接口文档'
if (!(Test-Path "$root/admin-web/dist/index.html")) {throw '请先构建管理端'}
'PASS 运营端入口'
foreach ($mode in 'dev','build') {
    $dir = "$root/miniapp/dist/$mode/mp-weixin"
    $config = Get-Content "$dir/app.json" -Raw -Encoding UTF8 | ConvertFrom-Json
    if ($config.pages.Count -lt 8 -or $config.tabBar.list.Count -ne 3) {throw '小程序页面配置缺失'}
    foreach ($page in $config.pages) {
        foreach ($ext in 'wxml','js','json') {
            if (!(Test-Path "$dir/$page.$ext")) {throw "页面文件缺失 $page.$ext"}
        }
    }
    foreach ($tab in $config.tabBar.list) {
        if ($tab.pagePath -notin $config.pages) {throw "底部入口未注册 $($tab.pagePath)"}
    }
    "PASS $mode 微信端 $($config.pages.Count) 个页面"
}
