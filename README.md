# 蜂群创造（Swarmcraft-Yuzi）

**作者：bilibili 章丸鱼子QQQQ**

Fabric 模组：一群彩色「指针箭头」代替你自动采集、合成、冶炼、搭桥，并提供一条
「协助生存」发育路线和一条「收集清单」囤货路线。

## 环境要求

| 项 | 版本 |
|---|---|
| Minecraft | 1.21.11 |
| Fabric Loader | 0.19.3+ |
| Fabric API | 0.141.7+1.21.11（或同 1.21.11 的其他版本） |
| Java | 21 |

## 构建

本项目使用 **Gradle 8.14.3 + Fabric Loom 1.13.6 + officialMojangMappings**。

```bash
# Windows
gradle build
# 或
./gradlew build
```

产物：`build/libs/Swarmcraft-Yuzi-1.0.0.jar`

> 首次构建需要联网下载 Loom / Minecraft / 映射，约几分钟。
> 构建时会自动下载 Mojang 官方映射，**请不要把映射文件提交到仓库**（许可禁止分发）。

## 安装

1. 安装 Fabric Loader 0.19.3（MC 1.21.11）
2. 把 Fabric API 放进 `mods/`
3. 把 `Swarmcraft-Yuzi-1.0.0.jar` 放进 `mods/`
4. 启动游戏

## 按键

| 键 | 功能 |
|---|---|
| `U` | 打开蜂群控制台 |
| `Y` | 可见扇区扫描（作者测试阶段忘记删了，没啥作用） |

## 控制台要点

- 第一行是 **「蜂群创造 MOD：开启/关闭」** 总开关；关闭后所有箭头消失且完全不工作
- 「蜂群模式」可以在 **自由** / **协助生存** 之间切换；切入协助生存会弹确认框并重置发育进度。如果觉得发育得差不多就立刻停下！它会删除你背包的某些东西！
- 协助生存下「矿石白名单 / 禁止挖掘黑名单」自动置灰（此时不生效）
- 拖尾只剩「开/关」按钮，渲染参数固定在 `TrailSettings` 常量里

## 指令（需要 OP）

模组内部会用到的功能指令：`/arrowset` `/arrowpick` `/arrowattack` `/arrowmine`
`/arrowgather` `/arrowplace` `/arrowcraft` `/arrowsmelt` `/arrowdiscard`
`/arrowtrim` `/arrowdiscardall`

## 自由模式挖矿算法

自由模式（以及协助生存下按住 `Z`）的蓝箭头，使用 **连通泛洪（BFS）**：

- 准星盯住一个方块达到 `starehold` 后，从该方块出发，沿 6 邻域只扩散**同种方块**
- 先近后远，最多取 `MAX_ACTIVE_BLOCKS = 20` 个，最大图距离 8 步
- 每块最多 4 支箭头（`MAX_PER_BLOCK = 4`），多箭头有速度加成
- 脚下 3×3 范围保护，黑名单/方块实体不挖

## UI 图片

`src/main/resources/assets/mcp-ui/` 下三张图（工作台 / 熔炉 / 背包合成台）用于合成与
冶炼动画的面板。代码会优先从模组 jar 里读取，其次退回游戏目录下的
`config/mcp-ui/<文件名>`，所以你可以自己替换成任意截图而无需重新打包。

> 注意：仓库里自带的三张图是 Minecraft 界面截图。若你打算公开发布，建议替换成
> 自己绘制/自己截取的图片，或直接删掉让用户自备，以避免版权问题。

## 许可

MIT，见 `LICENSE`。

## 作者

- **bilibili：章丸鱼子QQQQ**
