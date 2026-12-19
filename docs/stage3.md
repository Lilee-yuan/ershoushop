# 阶段三 · 会员与后台鉴权

## 本机体验

- 运营端 http://127.0.0.1:15173/ 。账号为 local-admin，随机密码保存在被 Git 忽略的 .local/admin-password。可用 PowerShell 的 `Get-Content .local/admin-password` 查看。页面刷新后需重新登录。管理员能查看、停用和启用会员，OPERATOR 仅可查看。
- 微信开发者工具导入 miniapp/dist/dev/mp-weixin。使用测试号，本地调试允许访问本机 HTTP 后端。在「我的」选择「本地体验登录」，进入个人资料或收货地址。开发环境变量位于 miniapp/.env.development.local，设置 VITE_LOCAL_LOGIN=true 和 VITE_API_BASE_URL=http://127.0.0.1:18081。手机上的 127.0.0.1 指向手机自身，真机请配置可达的 HTTPS 后端。
- 本机开发服务启用 local 和 WX_MOCK=true。WX_MOCK_ACCOUNT 默认 demo-a，对应 demo 下的固定会员。临时登录码不会改变模拟账号。切勿将此模式公开部署。
- 手动启动本地后端时设置 SPRING_PROFILES_ACTIVE=local、WX_MOCK=true，另设至少 16 位的 DEMO_ADMIN_PASSWORD 启用本地管理账号。dev/start-local.ps1 已处理本机配置。Compose 的 app 配置也仅用于本地模拟，需传入 DEMO_ADMIN_PASSWORD 才创建管理账号。
- 真实模式关闭 WX_MOCK，设置 WX_APPID、WX_SECRET 和随机 JWT_SECRET（至少 32 位），生产使用 prod 并关闭前端 VITE_LOCAL_LOGIN。配置小程序 AppID，重新构建。真实模式下不使用开发账号，管理员由受控流程提供 BCrypt 哈希。密钥不得写入版本库。真实微信请求和商户身份未联调。

## 接口约定

[Swagger](http://127.0.0.1:18081/swagger-ui/index.html) 中先 POST /api/auth/login 传入 `{"code":"local"}`，然后将 data.token 填入 Authorize。管理端使用独立登录令牌。除两个登录入口外，/api 下默认拒绝无权限访问。地址 ID 和会员 ID 使用字符串。

| 方法 | 路径 | 说明 |
|---|---|---|
| POST | /api/auth/login | 微信 code 交换，或本地稳定身份 |
| POST | /api/auth/logout | 撤销当前会话 |
| GET | /api/member/me | 个人资料与订单数 |
| PUT | /api/member/profile | nickname、avatar（HTTPS 或空） |
| GET / POST | /api/member/address | 查询本人地址或新增 |
| GET / PUT / DELETE | /api/member/address/{id} | 单项详情、编辑或删除 |
| PUT | /api/member/address/{id}/default | 设为默认 |
| POST | /api/admin/login | username 和 password |
| GET | /api/admin/members?page=1 | 每页 20 名，ADMIN 和 OPERATOR 可读 |
| PUT | /api/admin/members/{id}/status | ADMIN 可提交 ACTIVE 或 DISABLED |

收货地址使用 recipient、phone、region、detail、isDefault。首条自动设为默认。切换默认地址时对会员行加锁，删除默认地址后选最近新增的剩余地址。非本人记录统一返回 404。

会员 JWT 有效期 7 天，管理令牌 8 小时。Redis 保存会话和微信 session_key。未设置本地 JWT_SECRET 时重启将使旧令牌失效。停用和启用均增加 auth_version。模拟与真实登录接口按来源地址分别对会员和管理入口计数，60 秒内前 10 次允许，第 11 次返回 429。反代部署时需另行配置可信代理来源。前端 401 只对同一会员读取重放一次，当前阶段不自动重放任何写操作。

## 复验

1. 按 README 编译后端与前端，启动预览。运行 `./dev/verify-app.ps1 -Api http://127.0.0.1:18081`。
2. 运行 `node dev/verify-client.cjs`。使用编译后的小程序请求模块，Node 提供内存存储和 HTTP 适配，连接预览后端和管理代理。该检查不模拟微信界面。
3. 另开 PowerShell 7 进程运行 `pwsh -NoProfile -File dev/verify-auth.ps1`。专用库 stage3_check 已在当前独立 MySQL 上准备好，使用 Redis 逻辑库 12，端口 18083 和 18084。脚本仅供本机回归，操作测试身份和状态，完成后停止测试进程。连续运行需间隔至少 60 秒。
