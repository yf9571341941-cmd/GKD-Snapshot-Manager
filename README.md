# GKD 快照管理器

Android 原生应用：导入 GKD 快照 ZIP，选择需要触发的可点击控件，预览规则变更，并在用户明确确认后将规则提交到主订阅仓库。

## 当前功能（0.2.0）

- 导入 GKD 快照 ZIP，解析 appId、appInfo、activityId、nodes。
- 展示可点击且对用户可见的节点，允许人工选择目标控件。
- 根据节点类名、资源 ID 和 clickable 属性生成 GKD selector。
- 使用 GitHub Fine-grained Token 读取 My-GKD-Subscription/custom/gkd.json5。
- 支持新建独立规则标题，或安全添加到同一应用的已有标题组。
- 已有标题组先经过本地结构初筛：检查 group key、应用内 rule key 唯一性、rules 结构、Activity 限制和重复规则；存在硬性冲突的标题组不会显示为候选。
- 选择候选标题组后，还必须通过火山方舟语义审核，确认新规则与标题组属于同一功能类别；不同页面但同功能可以合并，不同用途或无法确认时阻止合并并建议新建独立标题。
- AI 不可用、审核失败或返回不确定时默认拒绝合并；新建独立标题不依赖 AI 语义审核。
- 预览后才允许暂存；重复 selector、Key 冲突、Activity 范围风险或结构异常均按失败关闭处理。
- 只更新 custom/gkd.json5，不直接修改 dist/gkd.json5，不触碰订阅 ID、version、checkUpdateUrl。
- ZIP 流式扫描，不解压到磁盘；限制条目数、单文件大小和总读取量。

## GitHub Token

创建 Fine-grained personal access token：
1. Repository access 仅选择 yf9571341941-cmd/My-GKD-Subscription。
2. Repository permissions 设置 Contents: Read and write。
3. 在 APP 中粘贴 Token。Token 只在当前运行内存中使用，不写入源码或持久化存储。

提交目标固定为：
https://github.com/yf9571341941-cmd/My-GKD-Subscription/blob/main/custom/gkd.json5

提交后，原主订阅仓库的 GitHub Actions 负责重新合并和构建订阅。等待该仓库工作流完成后，再在 GKD 中更新订阅。

## 构建

需要 JDK 17、Gradle 8.9 和 Android SDK：
gradle :app:assembleDebug

APK 输出：app/build/outputs/apk/debug/app-debug.apk
GitHub Actions 会构建 Debug APK 并上传 workflow artifact。
