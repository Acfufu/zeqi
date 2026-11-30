# 贡献指南（Contributing to ZeQi）

感谢你关注 **择栖（ZeQi）**。本仓库源码公开，非常欢迎提交 Bug 反馈、功能建议、招聘平台页面选择器修复以及代码改进（Pull Request）。

---

## 一、参与方式

1. **反馈问题与建议（Issue）**：
   - 如遇平台页面改版导致采集/解析异常，请附上脱敏后的日志片段（切勿包含个人简历、Cookie、手机号或 API Key）。
2. **提交代码改进（Pull Request）**：
   - Fork 本仓库并基于 `main` 创建特性/修复分支；
   - 保持改动聚焦，遵守仓库根目录 `AGENTS.md` 中的产品原则与架构不变量（包括默认纯采集、先脱敏再外发、不提交数据库/Cookie/简历等敏感文件）；
   - 提交前运行最小验证清单：
     - 后端单测：`.\gradlew.bat test -x buildFrontend --offline --no-daemon`（Linux/macOS 用 `./gradlew`）
     - 前端类型与 Lint 检查：`cd front && node node_modules/typescript/bin/tsc --noEmit && node node_modules/eslint/bin/eslint.js .`
     - 桌面壳单测（如涉及 `desktop/`）：`cd desktop/src-tauri && cargo test --offline`

---

## 二、贡献者许可协议（Contributor License Agreement）

为保证项目在现行许可（PolyForm Noncommercial License 1.0.0）及未来可能的版本演进、商业双授权或增值发行中保持清晰的知识产权归属，在你向本仓库提交 Pull Request、补丁或其他贡献（以下简称“贡献”）时，即表示你确认并同意：

1. **原创与合法权属**：你的贡献为你本人原创，或你已获得充分授权可以依法提交，不侵犯任何第三方知识产权。
2. **授权范围**：你保留对你所提交贡献的著作权；同时，你向项目版权人 **banbanzhige** 授予一项永久的、全球范围的、非排他的、免费的、不可撤销的著作权与专利许可，允许版权人使用、复制、修改、公开展示、分发、再许可你的贡献，包括在 **PolyForm Noncommercial License 1.0.0** 以及项目未来可能采用的其他开源协议或商业许可下随择栖（ZeQi）一并发布。
3. **无担保提供**：除非适用法律另有规定，你的贡献按“现状”提供，不附带任何明示或默示担保。

如果你不同意上述贡献条款，请勿提交 Pull Request（但仍欢迎通过 Issue 反馈使用问题或建议）。
