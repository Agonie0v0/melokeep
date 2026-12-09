# MeloKeep 仓库协作与构建规范

## 默认迭代与发布范围

- 日常需求开发、问题修复与版本发布，默认仅覆盖：
  - Go 后端（`go/`）
  - Web 前端（`frontend/`）
  - KMP 共享层（`mobile/shared/`）
  - Android 客户端（`mobile/app/`）
  - 多架构 Docker 镜像

## iOS 端冻结策略

- 除非用户在本轮明确要求「更新 iOS 端」或「构建 iOS IPA」，否则 **iOS 端（`mobile/iosApp/`）处于暂停更新与默认跳过构建状态**：
  1. **不主动修改**：不要在未接到明确要求时顺手改动 `mobile/iosApp/` 下的源码或工程配置。
  2. **兼容共用接口**：修改 `mobile/shared/` 共享层时，优先保持既有公开 API 与默认参数向后兼容；若必须变更共享签名且会影响 `mobile/iosApp/` 编译，需先告知用户并确认是否同步更新 iOS 端。
  3. **不开启 iOS 构建**：推送与发版时保持 `build_ios: false`（默认值），避免触发耗时的 macOS 构建流水线。

## GitHub Actions CI 工作流说明

- `.github/workflows/docker-publish.yml`：
  - 日常 `push` 到 `main` 时，`should_build_ios` 固定为 `false`；`build_mobile` 为 `auto`，会先排除 `mobile/iosApp/**` 变更，仅当 `mobile/shared/`、`mobile/app/` 或 `build-mobile.yml` 等有改动时构建 **Android APK**，并发布多架构 Docker 镜像与 GitHub Release。
  - 若用户明确需要发布含 iOS 的版本：手动运行该工作流（`workflow_dispatch`）时开启 `build_ios: true`。
- `.github/workflows/build-mobile.yml`：
  - 默认 `build_android: true`、`build_ios: false`，PR 路径过滤已排除 `mobile/iosApp/**`。
  - 若用户明确需要单独构建并补传 iOS IPA：手动运行该工作流时开启 `build_ios: true` 与 `publish_to_latest_release: true`（可按需关闭 `build_android`）。
