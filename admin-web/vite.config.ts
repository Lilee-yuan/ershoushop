import vue from '@vitejs/plugin-vue'
import { defineConfig } from 'vite'

const target = process.env.MALL_BACKEND || 'http://127.0.0.1:8080'
export default defineConfig({
  plugins: [vue()],
  server: { proxy: { '/actuator/health': target, '/api': target } }
})
