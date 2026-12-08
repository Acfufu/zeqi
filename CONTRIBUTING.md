# 贡献指南（Contributing to ZeQi）

感谢你关注 **择栖（ZeQi）**。本仓库源码公开，非常欢迎提交 Bug 反馈、功能建议、招聘平台页面选择器修复以及代码改进（Pull Request）。

---

## 一、参与方式

1. **反馈问题与建议（Issue）**：
   - 如遇平台页面改版导致采集/解析异常，请附上脱敏后的日志片段（切勿包含个人简历、Cookie、手机号或 API Key）。
2. **提交代码改进（Pull Request）**：
   - Fork 本仓库并基于 `main` 创建特性/修复分支，Pull Request 请提交到官方仓库 `banbanzhige/zeqi` 的 `main` 分支（个人 Fork 默认关闭 Issues，因此也无法向其提交 Pull Request，提到 Fork 上不会有人接收）；
   - 保持改动聚焦，并遵守择栖的三条产品原则与架构不变量：
     1. **默认纯采集不乱投**：不新增未经用户确认的自动投递、自动沟通或任何平台账号写操作；对招聘平台一律单向只读同步，不改动用户原账号数据；
     2. **先脱敏再外发**：简历、薪资底线与面试记录仅存本机，调用外部大模型或推送 Webhook 前必须先经过本地脱敏；
     3. **敏感文件不入库**：数据库（`db/`、`*.db`）、浏览器登录态（`browser-data/`、`browser-ui-data/`）、Cookie、API Key、简历原文与本机绝对路径一律不得提交。
   - 提交前运行最小验证清单：
     - 后端单测：`.\gradlew.bat test -x buildFrontend --offline --no-daemon`（Linux/macOS 用 `./gradlew`；CI 不带 `--offline`，以拉取依赖）
     - 前端类型检查与静态构建（CI 门禁）：`cd front && node node_modules/typescript/bin/tsc --noEmit && node node_modules/next/dist/bin/next build`
     - 前端 Lint（建议自查，CI 当前未启用）：`cd front && node node_modules/eslint/bin/eslint.js .`
     - 桌面壳单测（如涉及 `desktop/`）：`cd desktop/src-tauri && cargo test --offline`（CI 在 Windows runner 上执行 `cargo test`）

---

## 二、贡献者许可协议（Contributor License Agreement）

为保证项目在现行许可（PolyForm Noncommercial License 1.0.0）及未来可能的版本演进、商业双授权或增值发行中保持清晰的知识产权归属，在你向本仓库提交 Pull Request、补丁或其他贡献（以下简称“贡献”）时，即表示你确认并同意：

1. **原创与合法权属**：你的贡献为你本人原创，或你已获得充分授权可以依法提交，不侵犯任何第三方知识产权。
2. **授权范围**：你保留对你所提交贡献的著作权；同时，你向项目版权人 **banbanzhige** 授予一项永久的、全球范围的、非排他的、免费的、不可撤销的著作权与专利许可，允许版权人使用、复制、修改、公开展示、分发、再许可你的贡献，包括在 **PolyForm Noncommercial License 1.0.0** 以及项目未来可能采用的其他开源协议或商业许可下随择栖（ZeQi）一并发布。
3. **无担保提供**：除非适用法律另有规定，你的贡献按“现状”提供，不附带任何明示或默示担保。

如果你不同意上述贡献条款，请勿提交 Pull Request（但仍欢迎通过 Issue 反馈使用问题或建议）。
