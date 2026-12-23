# 自动同步与构建

本仓库是 [kuxiaole/MineKUmusic](https://github.com/kuxiaole/MineKUmusic) 的增强分支，个人改动（波点音乐音源等）保存在 `main`，上游更新自动合入。

## 工作流

- [sync-upstream.yml](sync-upstream.yml)：每 6 小时及手动触发时拉取上游 `main`，以合并提交的方式并入本仓库 `main`。上游已经包含在本地时不产生提交，也不构建。合并成功并推送后，直接调用可复用的构建流程构建刚合入的提交。
- [ci.yml](ci.yml)：在推送到 `main`、向 `main` 提交 PR、手动触发，以及被同步流程调用时运行。使用 JDK 21 构建 1.20.x / 1.21.x 客户端，JDK 25 构建 26.x 客户端和两种服务端插件，并运行 `common` 共享测试。产物和校验和上传为 Actions artifact。
- 当 `main` 的版本号 `version` 还没有对应的 `v<version>` Release 时，构建成功后自动创建 Release 并上传全部客户端 jar、服务端插件、安装说明、Release 说明、整合包和校验和。已有 Release 不会被覆盖；需要发布新构建时请提升 `version.properties` 的版本号。

## 手动操作

在仓库 Actions 页选择 **Sync upstream and build** → Run workflow 可立即同步并构建；选择 **Build and release** → Run workflow 只构建当前 `main`。

## 合并冲突

自动合并失败时会中止合并、保留原 `main` 不变，把上游提交、冲突文件与运行记录写入本次 Actions 运行摘要，并创建（或追加评论到）标题含「上游合并冲突」的 Issue。即使 Issue 通知失败，运行摘要仍然可查看。处理后在本地推送到 `main`，或再次手动触发工作流。

解决冲突时请遵守仓库 `AGENTS.md`：保留个人音乐与全服音乐规则，不恢复独立的一起听、房间码、Firebase/局域网房间页面或网络注册。波点音乐只用于个人音乐；若上游改动 `MusicSource` 的分支，请保留 `BODIAN` 及 `supportsAccount` 判断；若上游改动更新检查器，请保留指向 `leafpaper47/MineKUmusic` 的地址，否则客户端内的更新提示会重新指向上游。

## 权限

工作流只使用内置 `GITHUB_TOKEN`，不需要额外 Secrets。仓库需启用 Actions，并允许工作流读写仓库内容（创建 Release、推送同步提交）；同时启用 Issue 以接收冲突通知（未启用时仍可在运行摘要查看冲突详情）。
