# 自动同步与构建

本仓库是 [kuxiaole/MineKUmusic](https://github.com/kuxiaole/MineKUmusic) 的增强分支，个人改动（波点音乐、B站、汽水音乐等音源）保存在 `main`，上游更新自动合入。

## 工作流

- [sync-upstream.yml](sync-upstream.yml)：每 6 小时及手动触发时拉取上游 `main`，以合并提交的方式并入本仓库 `main`。上游已经包含在本地时不产生提交，也不构建。合并成功并推送后，直接调用可复用的构建流程构建刚合入的提交。
- [ci.yml](ci.yml)：在推送到 `main`、向 `main` 提交 PR、手动触发，以及被同步流程调用时运行。仅构建和维护支持全服频道的客户端（`modern26/targets.txt` 中的 26.x Fabric / NeoForge 目标）及两种服务端插件，使用 JDK 25，并运行 `common` 共享测试。历史 `legacy` 与 `modern/versions` 源码不参与构建。
- 当 `main` 的版本号 `version` 还没有对应的 `v<version>` Release 时，构建成功后自动创建 Release。Release 资产只包含受支持客户端的 JAR、服务端 / Velocity 插件 JAR 和整合包 ZIP；更新日志用于 Release 说明，安装说明、更新记录与 SHA-256 清单保留在 ZIP 内及本地 `dist`，不单独上传。已有 Release 不会被覆盖；需要发布新构建时请提升 `version.properties` 的版本号并补充对应更新记录。

## 手动操作

在仓库 Actions 页选择 **Sync upstream and build** → Run workflow 可立即同步并构建；选择 **Build and release** → Run workflow 只构建当前 `main`。

## 合并冲突

自动合并失败时会中止合并、保留原 `main` 不变，把上游提交、冲突文件与运行记录写入本次 Actions 运行摘要，并创建（或追加评论到）标题含「上游合并冲突」的 Issue。即使 Issue 通知失败，运行摘要仍可查看。处理后在本地推送到 `main`，或再次手动触发工作流。

解决冲突时请遵守仓库 `AGENTS.md`：保留个人音乐与全服音乐规则，不恢复独立的一起听、房间码、Firebase/局域网房间页面或网络注册。波点音乐、B站、汽水音乐只用于个人音乐；若上游改动 `MusicSource` 的分支，请保留 `BODIAN`、`BILIBILI`、`QISHUI` 及 `supportsAccount` / 游客判断；若上游改动更新检查器，请保留指向 `leafpaper47/MineKUmusic` 的地址，否则客户端内的更新提示会重新指向上游。

## 权限

工作流只使用内置 `GITHUB_TOKEN`，不需要额外 Secrets。仓库需启用 Actions，并允许工作流读写仓库内容（创建 Release、推送同步提交）；同时启用 Issue 以接收冲突通知（未启用时仍可在运行摘要查看冲突详情）。
