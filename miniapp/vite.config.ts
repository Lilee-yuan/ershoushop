import { defineConfig, loadEnv } from 'vite'
import uni from '@dcloudio/vite-plugin-uni'
import project from './project.config.json'
import manifest from './src/manifest.json'

export default defineConfig(({ mode }) => {
  if (mode === 'production') {
    const env = loadEnv(mode, process.cwd())
    const base = env.VITE_API_BASE_URL
    const url = URL.canParse(base) ? new URL(base) : null
    if (!url || url.protocol !== 'https:' || !url.hostname.includes('.') ||
        /(^|\.)(example\.(com|org|net)|localhost|invalid|test|example)\.?$/i.test(url.hostname) ||
        /^\d+(\.\d+){3}$/.test(url.hostname) || url.username || url.password ||
        url.search || url.hash || base !== base.trim()) {
      throw new Error('请在 .env.production.local 或 CI 中设置 VITE_API_BASE_URL 为正式 HTTPS 域名')
    }
    if (!/^wx[\da-f]{16}$/.test(project.appid) || manifest['mp-weixin'].appid !== project.appid) {
      throw new Error('请在 project.config.json 和 src/manifest.json 中配置一致的微信 AppID')
    }
  }
  const preview = process.env.UNI_PLATFORM === 'h5' && mode === 'development'
  return {
    plugins: [uni()],
    server: preview ? {
      host: '127.0.0.1',
      proxy: { '/api': process.env.MALL_BACKEND || 'http://127.0.0.1:8080' }
    } : undefined
  }
})
