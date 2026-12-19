// 用本地 HTTP 和内存存储替代微信运行时，其余逻辑运行已编译的小程序请求模块。
const assert = require('node:assert/strict')
const fs = require('node:fs')
const path = '../miniapp/dist/dev/mp-weixin/'
let stored, logins=0, writes=0
const index = {
  getStorageSync: () => stored,
  setStorageSync: (_,v) => { stored=v },
  removeStorageSync: () => { stored=undefined },
  showToast: ({title}) => { throw Error(title) },
  async request({url,method,data,header,success,fail}) {
    assert.equal(new URL(url).origin,'http://127.0.0.1:18081')
    if (url.endsWith('/auth/login')) logins++
    if (method==='PUT') writes++
    try {
      const r=await fetch(url,{method,headers:{...header,'Content-Type':'application/json'},
        body:method==='GET'?undefined:JSON.stringify(data)})
      success({statusCode:r.status,data:await r.json()})
    } catch { fail() }
  }
}
require.cache[require.resolve(path+'common/vendor.js')]={loaded:true,exports:{index}}
const client=require(path+'request.js')
async function run() {
  const account=await client.login()
  const me=await client.request('/api/member/me')
  assert.equal(me.id,account.id)
  stored={...account,token:'expired'}
  const results=await Promise.all(Array.from({length:5},()=>client.request('/api/member/me')))
  assert.ok(results.every(row=>row.id===account.id))
  assert.equal(logins,2)
  stored={...account,token:'expired'}
  await assert.rejects(client.request('/api/member/profile','PUT',{}),/重新提交/)
  assert.equal(writes,1)
  await client.logout()
  assert.equal(stored,undefined)
  console.log('PASS 小程序登录、资料、5 个并发读取只刷新一次、写请求不重放和退出')
  const admin='http://127.0.0.1:15173/api'
  const login=await fetch(admin+'/admin/login',{method:'POST',headers:{'Content-Type':'application/json'},
    body:JSON.stringify({username:'local-admin',password:fs.readFileSync('.local/admin-password','utf8').trim()})})
  assert.equal(login.status,200)
  const headers={Authorization:'Bearer '+(await login.json()).data.token}
  const members=await fetch(admin+'/admin/members',{headers})
  assert.equal(members.status,200)
  assert.ok((await members.json()).data.length>0)
  assert.equal((await fetch(admin+'/auth/logout',{method:'POST',headers})).status,200)
  console.log('PASS 管理端代理登录、读取会员和退出')
}
run().catch(e=>{console.error(e.message);process.exitCode=1})
