// 只在独立的双账号测试实例执行。会修改测试会员状态和地址。
import assert from 'node:assert/strict'
import { readFileSync } from 'node:fs'

const a = 'http://127.0.0.1:18083/api'
const b = 'http://127.0.0.1:18084/api'
async function call(path, token, method='GET', body, expected=200) {
  const res = await fetch(path, { method, headers: {
    'Content-Type':'application/json', ...(token ? { Authorization:'Bearer '+token } : {})
  }, body:JSON.stringify(body) })
  const json = await res.json()
  assert.equal(res.status,expected,method+' '+path+' '+res.status+' '+json.message)
  assert.equal(json.code===0,expected===200)
  return json.data
}
const login = (base, expected=200) => call(base+'/auth/login',null,'POST',{code:crypto.randomUUID()},expected)
const url = a+'/member/address'
await call(a+'/member/me',null,'GET',undefined,401)
const first = await login(a)
const second = await login(b)
const token = first.token
assert.notEqual(first.id,second.id)
assert.equal((await login(a)).id,first.id)
await call(a+'/member/me',token+'x','GET',undefined,401)
await call(a+'/admin/members',token,'GET',undefined,403)
const me = await call(a+'/member/profile',token,'PUT',{nickname:'书友',avatar:''})
assert.equal(me.nickname,'书友')
assert.equal((await call(a+'/member/me',token)).id,first.id)
console.log('PASS 注册、重复登录、匿名、无效令牌、资料和后台隔离')
const address = {recipient:'测试会员',phone:'13800000000',region:'上海市 上海市 浦东新区',detail:'示例路 10 号'}
await call(url,token,'POST',{...address,phone:'bad'},400)
const x = await call(url,token,'POST',address)
const y = await call(url,token,'POST',{...address,isDefault:true})
assert.ok(y.isDefault)
const other = b+'/member/address/'+x.id
for (const verb of ['GET','PUT','DELETE']) {
  await call(other,second.token,verb,verb==='PUT'?address:undefined,404)
}
await call(other+'/default',second.token,'PUT',undefined,404)
assert.equal((await call(url+'/'+x.id,token,'PUT',{...address,recipient:'新姓名'})).recipient,'新姓名')
await Promise.all([x,y].map(v=>call(url+'/'+v.id+'/default',token,'PUT')))
assert.equal((await call(url,token)).filter(row=>row.isDefault).length,1)
await call(url+'/'+x.id+'/default',token,'PUT')
await call(url+'/'+x.id,token,'DELETE')
assert.ok((await call(url+'/'+y.id,token)).isDefault)
await call(url+'/'+y.id,token,'DELETE')
console.log('PASS 地址校验、读写、越权拒绝、并发切换和删除回补')
const admin = await call(a+'/admin/login',null,'POST',{username:'local-admin',
  password:readFileSync('.local/admin-password','utf8').trim()})
const operator = await call(a+'/admin/login',null,'POST',{username:'local-operator',
  password:readFileSync('.local/admin-password','utf8').trim()})
await call(a+'/admin/members',operator.token)
await call(a+'/admin/members/'+first.id+'/status',operator.token,'PUT',{status:'DISABLED'},403)
console.log('PASS 运营人员可读不可停用')
const list = await call(a+'/admin/members',admin.token)
assert.ok(list.some(row=>row.id===first.id))
const status = value => call(a+'/admin/members/'+first.id+'/status',admin.token,'PUT',{status:value})
await status('DISABLED')
try { await call(a+'/member/me',token,'GET',undefined,401); await login(a,403) }
finally { await status('ACTIVE') }
await call(a+'/member/me',token,'GET',undefined,401)
await call(b+'/auth/logout',second.token,'POST')
await call(b+'/member/me',second.token,'GET',undefined,401)
console.log('PASS 管理登录、停用、恢复、旧令牌失效与退出')
for (let i=5;i<=10;i++) await login(a)
await login(a,429)
console.log('PASS 第 11 次登录被限流')
