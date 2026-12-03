import { execFileSync, type ExecFileSyncOptionsWithStringEncoding } from "node:child_process";
import type { NextConfig } from "next";
import serverConfig from "./server.config.js";

const nextConfig: NextConfig = {
  // 将API配置暴露给客户端
  env: {
    API_BASE_URL: serverConfig.api.baseUrl,
    DEV_FRONTEND_PORT: String(serverConfig.port),
    APP_NAME: serverConfig.app.name,
    APP_ENGLISH_NAME: serverConfig.app.englishName,
    APP_SLOGAN: serverConfig.app.slogan,
    APP_VERSION: serverConfig.app.version,
  },

  // 静态导出配置
  output: 'export',
  // 干净提交的静态产物可与后端签名清单核对。开发构建仍使用 Next.js 的默认标识。
  generateBuildId: async () => {
    const options: ExecFileSyncOptionsWithStringEncoding = { encoding: 'utf8', stdio: ['ignore', 'pipe', 'ignore'] };
    try {
      if (execFileSync('git', ['--no-optional-locks', 'status', '--porcelain'], options).trim()) return null;
      return execFileSync('git', ['rev-parse', '--verify', 'HEAD'], options).trim();
    } catch {
      return null;
    }
  },
  // 禁用图片优化（静态导出不支持）
  images: {
    unoptimized: true,
  },
};

export default nextConfig;
