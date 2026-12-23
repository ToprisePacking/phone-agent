# 替你点 · 手机版 AI 操控手机（v0.2.0 内测）

借鉴 [skyphone](https://github.com/qybaihe/skyphone) 与 [freefall](https://github.com/walidboulanouar/freefall) 的思路，做成安卓手机上直接运行的版本：

- **不截图看屏**：用安卓无障碍服务读取当前界面的 UI 文字树（纯文本）→ 发给模型 → 模型回一步动作 → 无障碍服务执行。DeepSeek 纯文本模型即可跑，成本极低；也支持 OpenAI。
- **自带 Key 单机版**：Key 只存在手机本地，不经过任何第三方服务器。
- **安全门**：遇到支付/密码/发送/删除/授权/安装等敏感操作自动暂停，交给你人工确认。

## 下载安装

1. 去本仓库的 [Releases](../../releases) 下载 `phone-agent-debug.apk`
2. 手机允许「安装未知来源应用」后安装

## 使用步骤

1. 打开 App → 点「去开启无障碍」→ 在系统设置里打开 **「替你点 · 自动操作」**
2. 选 DeepSeek 或 OpenAI，填 API Key（只存本机）
   - DeepSeek：模型 `deepseek-chat`，Base URL `https://api.deepseek.com`
   - OpenAI：模型默认 `gpt-4o-mini`（可改），Base URL `https://api.openai.com/v1`
   - 其他 OpenAI 兼容接口：改 Base URL 和模型名即可
3. 输入要它做的事（或点「语音」说话），点「执行」
4. 回到桌面/目标 App，等它操作。屏幕顶部会出现状态条（第几步、在做什么），**随时点「停止」**。

## v0.2 能做的事（相对 v0.1 的加固）

- 支持的动作：点击、输入文字、滚动、返回、回桌面、按名称打开 App、等待、done / ask
- 最多 40 步；每步动作后自动等界面稳定再截图（最多等 3 秒）
- 只看应用窗口，过滤输入法键盘窗口（之前键盘一弹出就把屏幕列表冲没了）
- 输入兜底：SET_TEXT 失败时改走「剪贴板 + 粘贴」
- 敏感操作（支付/发送/删除/允许/密码等）不再直接停，改为弹窗让你点「继续执行 / 取消」（30 秒不点算取消）
- 在本 App 里点执行后自动回桌面起步，不会对着设置页乱点
- 连续 4 步界面无变化才判定卡住
- 支持 DeepSeek / OpenAI / OpenAI 兼容接口

## 已知边界

- **只支持安卓**：iOS 不允许 App 跨 App 读屏和自动点击。
- 遇到「发送 / 支付 / 删除 / 授权 / 安装」等动作会主动暂停（不是 bug，是安全设计）。
- 部分游戏、WebView 页面、加固 App 读不到 UI 树，可能无法操作。
- 本版是**自带 Key 的单机版**；「总版发账号 + 授权码 + 网关代理 Key」是下一版（v0.2）。

## 自己构建

推送 `main` 分支后，GitHub Actions 自动构建 debug APK 并上传到 Releases（tag `v0.1.0`）；构建失败时日志会放到 `build-log` 这个 release 的 `build.log`。
