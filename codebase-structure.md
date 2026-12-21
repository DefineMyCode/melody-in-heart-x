# Melody in Heart Codebase 文档

> 📁 本文档为项目总览；各模块展开后的主源码目录树均不超过 40 行，因此不拆分子文档。

## 1. 技术栈

- **语言**：Kotlin 2.0.21；Java 源码/目标兼容性 11（来自 `gradle/libs.versions.toml`、`app/build.gradle.kts`）
- **构建工具**：Gradle 8.13 + Android Gradle Plugin 8.13.2（来自 `gradle/wrapper/gradle-wrapper.properties`、`gradle/libs.versions.toml`）
- **核心框架**：Android（compileSdk/targetSdk 36，minSdk 33）、Jetpack Compose BOM 2025.09.01、Media3 1.9.0、Hilt 2.52（来自模块构建脚本与版本目录）
- **数据库**：Room 2.6.1 + Preferences DataStore 1.1.1（来自 `gradle/libs.versions.toml`）
- **测试**：JUnit 4.13.2、AndroidX Test、Robolectric 4.14.1（来自 `gradle/libs.versions.toml`）

## 2. 项目目录结构

> 纯本地 Android 音乐播放器。`app` 负责应用壳与导航，`domain` 提供播放/曲库业务规则，`data` 负责持久化与文件访问，`player` 负责 Media3 服务及播放运行时，`feature` 提供各业务页面，`core` 提供共享模型和 UI 基础能力。

```text
melody-in-heart-x/
├── app/                                      # Android 应用入口、依赖装配、导航与界面壳
│   └── src/
│       ├── main/
│       │   ├── java/cn/com/dcsgo/mihx/
│       │   │   ├── app/                      # 应用根界面、路由映射与跨页面状态
│       │   │   │   ├── di/                   # 应用级 Hilt 依赖装配
│       │   │   │   ├── emotion/              # 情绪扫描调度与页面状态
│       │   │   │   ├── mood/                 # 情绪时段配置状态
│       │   │   │   ├── permissions/          # 运行时权限协调
│       │   │   │   ├── player/               # 应用壳中的播放面板与起播策略
│       │   │   │   ├── playlist/             # 歌单恢复状态
│       │   │   │   ├── shell/                # 应用导航壳、皮肤与播放入口
│       │   │   │   └── theme/                # 应用设置状态
│       │   │   └── navigation/               # 全局路由定义
│       │   └── res/                          # 应用图标、字符串与 Android 资源配置
│       └── test/java/                        # 应用路由、权限和恢复逻辑单元测试
├── core/
│   ├── model/                                # 歌曲、队列、情绪、歌单等共享业务模型
│   │   └── src/
│   │       ├── main/java/cn/com/dcsgo/mihx/core/model/ # 纯数据模型及模型派生规则
│   │       ├── main/resources/               # 情绪模型规格等模型资源
│   │       └── test/java/                    # 模型规则单元测试
│   ├── common/                               # 日志、协程、时间与通用工具
│   │   └── src/
│   │       ├── main/java/cn/com/dcsgo/mihx/core/common/
│   │       │   ├── format/                   # 文件大小等展示格式化
│   │       │   └── time/                     # 时间展示格式化
│   │       └── test/java/                    # 通用工具单元测试
│   ├── ui/                                   # Compose 组件、主题与歌词视图
│   │   └── src/
│   │       ├── main/java/cn/com/dcsgo/mihx/ui/
│   │       │   ├── components/               # 歌曲列表、详情和情绪等共享组件
│   │       │   ├── icons/                    # 播放模式图标
│   │       │   ├── lyrics/                   # 歌词展示组件
│   │       │   └── theme/                    # 颜色、排版、形状与主题令牌
│   │       └── test/java/                    # 共享 UI 纯逻辑测试
│   └── skin/                                 # 皮肤模型、解析与校验
│       └── src/
│           ├── main/java/cn/com/dcsgo/mihx/core/skin/ # 皮肤解析和默认皮肤
│           └── test/java/                    # 皮肤解析及校验测试
├── domain/                                   # 不依赖 UI 的业务规则与仓库接口
│   └── src/
│       ├── main/java/cn/com/dcsgo/mihx/domain/
│       │   ├── importing/                    # 文件夹导入业务规则
│       │   ├── model/                        # 排序、校验、删除等领域模型
│       │   ├── playback/                     # 队列、起播、恢复、随机与蓝牙规则
│       │   ├── playlist/                     # 歌单操作规则
│       │   ├── quickskip/                    # 秒切业务操作
│       │   └── repository/                   # 曲库、设置、统计等仓库接口
│       └── test/java/                        # 播放与领域规则单元测试
├── data/                                     # Room、DataStore、媒体文件与仓库实现
│   └── src/
│       ├── main/java/cn/com/dcsgo/mihx/data/
│       │   ├── di/                           # 数据库、DataStore 与仓库绑定
│       │   ├── local/
│       │   │   ├── dao/                      # Room 数据访问
│       │   │   ├── entity/                   # 本地持久化实体
│       │   │   └── migration/                # 数据库与旧版数据迁移
│       │   ├── repository/                   # 领域仓库实现、导入与快照持久化
│       │   └── util/                         # 音频元数据、歌词和路径处理
│       └── test/java/                        # 仓库、迁移、导入和文件逻辑测试
├── player/                                   # Media3 播放服务与播放器运行时
│   └── src/
│       ├── main/java/cn/com/dcsgo/mihx/player/
│       │   ├── di/                           # 播放器协程作用域装配
│       │   └── window/                       # 窗口化队列规划与同步
│       └── test/java/                        # 播放状态、队列、统计和蓝牙纯逻辑测试
├── feature/
│   ├── home/                                 # 首页、播放统计、秒切与睡眠定时界面
│   │   └── src/main/java/cn/com/dcsgo/mihx/feature/home/ # 首页路由与组件
│   ├── playlist/                             # 本地曲库、歌单、歌手专辑与情绪曲库
│   │   └── src/
│   │       ├── main/java/cn/com/dcsgo/mihx/feature/playlist/ # 曲库列表与管理界面
│   │       └── test/java/                    # 选择、排序和列表模板测试
│   ├── user/                                 # 我的、统计、版本管理与情绪分析界面
│   │   └── src/
│   │       ├── main/java/cn/com/dcsgo/mihx/feature/user/ # 用户功能路由与页面
│   │       └── test/java/                    # 用户页面纯逻辑测试
│   ├── lyrics/                               # 歌词页面
│   │   └── src/main/java/cn/com/dcsgo/mihx/feature/lyrics/ # 歌词路由与界面
│   ├── player/                               # 播放 ViewModel、运行时门面与协调器
│   │   └── src/
│   │       ├── main/java/cn/com/dcsgo/mihx/feature/player/ # 播放状态、持久化和睡眠协调
│   │       └── test/java/                    # 播放运行时与门面单元测试
│   └── settings/                             # 设置页面
│       └── src/main/java/cn/com/dcsgo/mihx/feature/settings/ # 设置路由与界面
├── benchmark/                                # 启动与滚动性能基准模块
├── buildSrc/                                 # 产品架构校验规则及其测试
├── gradle/                                   # 版本目录、 wrapper 与依赖校验配置
└── docs/                                     # 项目架构、重构与 UI 设计文档
```

## 3. 开发命令（核心）

> 所有命令均来自项目 CI；本次缺陷修复按用户要求不执行这些 Gradle 命令。

### 构建命令
```bash
# 完整构建/校验（来源：.github/workflows/pr-check.yml > jobs.check > Run check；包含测试、格式、架构校验和仪器测试编译）
./gradlew check :app:assembleDebugAndroidTest :buildSrc:test --no-daemon --stacktrace
```

> 构建命令核验结论：`INCONCLUSIVE`。该命令与仓库 CI 完全一致，且 Wrapper、模块及 `buildSrc` 配置均存在；但用户明确禁止本次运行 Gradle，且环境没有 `gh` 可用于查询既有 CI 成功记录，因此未获得本次执行成功证据，不能宣称本机验证通过。

### 测试命令
```bash
# 单元测试及完整校验（来源：.github/workflows/pr-check.yml > jobs.check > Run check）
./gradlew check :app:assembleDebugAndroidTest :buildSrc:test --no-daemon --stacktrace
```

### 运行 / 启动命令
```bash
# 文档中未提供独立运行命令；Android 应用由 app 模块安装启动，构建入口参考 app/build.gradle.kts
```

## 4. 开发环境（简要）

### 前置要求

- JDK 17（来自 `.github/workflows/pr-check.yml` 的 `Set up JDK 17`）
- Gradle 8.13（由项目 wrapper 提供）
- Android SDK 36；应用最低运行版本为 Android 13 / API 33（来自 `app/build.gradle.kts`）

### 配置说明（选填）

- `local.properties`：本机 Android SDK 路径。
- `keystore.properties`：可选正式发布签名配置；其读取规则见 `app/build.gradle.kts`。
- `gradle/libs.versions.toml`：插件和依赖统一版本目录。
