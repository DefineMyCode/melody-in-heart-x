# Melody in Heart 源码目录结构详解

> 所属项目：Melody in Heart
> 文档位置：codebase-docs/project-src-structure.md
> 关联主文档：codebase-structure.md

## 源码结构概述

项目采用多模块 Android 分层架构：`app` 负责装配与导航，`feature` 提供用户界面，`domain` 承载可单测的业务规划，`data` 负责本地持久化与文件访问，`player` 封装 Media3 运行时，`core` 提供共享模型和 UI 基础能力。

## 完整目录结构

```text
melody-in-heart-x/
├── app/src/main/java/cn/com/dcsgo/mihx/       # 应用入口与跨模块集成
│   ├── app/                                  # 根页面、路由状态和应用级 UI 协调
│   └── navigation/                           # 页面路由、导航图与返回行为
├── app/src/test/java/                        # 应用装配、路由映射及纯状态回归测试
├── core/model/src/main/java/                 # 歌曲、版本、歌单和统计数据模型
├── core/common/src/main/java/                # 无 UI 的通用工具与时间、协程支持
├── core/ui/src/main/java/                    # 共享 Compose 组件及界面状态
├── core/skin/src/main/java/                  # 主题色、样式偏好和外观资源配置
├── domain/src/main/java/cn/com/dcsgo/mihx/domain/
│   ├── importing/                            # 导入与文件处理业务规则
│   ├── model/                                # 领域内部模型与值对象
│   ├── playback/                             # 播放命令、队列规划、恢复和版本规则
│   ├── playlist/                             # 歌单组织与批量操作规则
│   ├── quickskip/                            # 秒切记录与清理策略
│   └── repository/                           # 数据仓库接口与领域契约
├── domain/src/test/java/                     # 播放规划、队列与领域规则单元测试
├── data/src/main/java/cn/com/dcsgo/mihx/data/
│   ├── di/                                   # 仓库和本地数据源依赖注入
│   ├── local/                                # Room 数据库、DAO、实体与迁移
│   ├── repository/                           # 曲库、统计、足迹与偏好仓库实现
│   └── util/                                 # 文件路径、歌词、封面等媒体工具
├── data/src/test/java/                       # 仓库、Room 迁移与文件处理单元测试
├── player/src/main/java/cn/com/dcsgo/mihx/player/
│   ├── di/                                   # 播放运行时协程与依赖装配
│   └── window/                               # 大队列窗口化同步与状态映射
├── player/src/test/java/                     # 播放状态、窗口与运行时协调单元测试
├── feature/home/src/main/java/               # 曲库浏览、搜索选择、文件校验和去重界面
├── feature/home/src/test/java/               # 曲库列表及文件管理纯状态测试
├── feature/playlist/src/main/java/           # 歌单管理、详情与歌曲批量操作界面
├── feature/playlist/src/test/java/           # 歌单状态与操作规划测试
├── feature/user/src/main/java/               # 统计、榜单、足迹、权限与个人中心界面
├── feature/user/src/test/java/               # 统计周期、刷新和界面状态单元测试
├── feature/lyrics/src/main/java/             # 歌词解析、当前行计算与滚动规划
├── feature/lyrics/src/test/java/             # 无时间戳歌词和滚动索引单元测试
├── feature/player/src/main/java/             # 播放面板、进度与队列交互界面
├── feature/settings/src/main/java/           # 设置项、同步与版本操作界面
├── feature/settings/src/test/java/           # 设置与操作结果状态测试
└── benchmark/src/main/java/                  # 启动及关键列表滚动基准场景
```

## 关键目录说明

- `domain/playback`：将队列和播放决策从 Android 运行时抽离，适合以纯 Kotlin/JUnit 测试验证边界条件。
- `data/repository`：统一封装 Room、DataStore 与文件系统结果，是加载失败和真实操作结果的重要来源。
- `feature/*`：Compose 页面及其状态接线；优先把索引、刷新和结果判定抽成纯函数或小型状态机。
- `app`：连接各功能模块与播放能力，但不替代领域规则或播放器运行时实现。
