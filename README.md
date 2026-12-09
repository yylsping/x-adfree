# X AdFree

[English](README_EN.md)

面向 X Android 客户端的 LSPosed 去广告模块，基于 libxposed Modern API 102 与 DexKit 运行时动态解析。

## 功能

- 去除首页时间线（For You / Following）广告。
- 去除帖子详情页和评论区广告。
- 过滤嵌套会话模块中的广告：纯广告模块整体移除，混合模块保留正常内容；详情页与 Compose 过滤会保护当前打开的主帖，即使它本身是推广帖。
- 通过目标数据模型（URT promoted metadata、entryId 前缀、应用自身广告判定）三态识别广告；不确定的内容一律放行，以此尽量避免误删正常帖子（不承诺绝对零误删）。
- 在 URT 数据层过滤，并为绕过该汇聚点的详情页与 Compose 时间线补充过滤入口。
- 运行时用 DexKit 按字符串指纹、方法签名、类型形状多特征定位目标方法，按目标应用安装身份缓存解析结果；下一次启动直接命中缓存，无需重新解析。
- URT emit 钩子内置运行时见证（witness）校验：观察到真实 URT 条目形状后才开始过滤；允许启动阶段的包装对象及非 List 信号经过有限宽限期，持续不匹配则卸载该钩子并使其缓存失效。
- 不修改 X APK，不拦截网络请求，也不包含后台服务、轮询、WakeLock 或 Frida 代码。唯一打包的 native 库是 DexKit 自带的 `libdexkit.so`，仅在解析阶段使用。

## 兼容性

| 项目 | 要求 |
| --- | --- |
| 目标应用 | 面向 X 12.x 小版本动态适配；新增 12.48.0-prod.01（versionCode 312480001）适配，真机结果由 Costben 在 PR #1 中提供；12.17.0-release.0 为历史验证基线 |
| Android | 9.0（API 28）及以上 |
| 框架 | 支持 libxposed Modern API 102 的官方 LSPosed |
| 模块版本 | 2.1.0（versionCode 22） |

12.48.0 的真机结果来自贡献者在最终代码清理前的验证；本次 2.1.0 发布准备仅做本地构建与自动化检查，未重新进行真机回归。12.17.0 未在本次版本上重新实测；12.3.1 仅作为历史兼容种子保留。

模块按"特征指纹 + 形状校验 + 运行时见证"解析目标，而非硬编码类名表。**小版本通杀的工程定义**：普通 X 小版本升级不需要维护逐版本 Hook 表；当业务语义和调用结构仍可识别时，通过运行时 DexKit + Verifier + Witness 自动重新定位目标；遇到大版本或业务架构代际变化时，允许重新分析最新版并更新 Resolver/指纹。不承诺对未来任意版本零维护。若 X 未来重构导致指纹全部失效，模块会以失效安全（fail-open）方式放弃过滤并保留 X 正常可用。

X 11.82.0 之后包含 `libpairipcore.so`。使用本模块前，需要在官方 LSPosed 的“设置 → 还原内联钩子”中勾选 X（`com.twitter.android`），否则 X 可能在冷启动时终止进程。

## 工作原理（简述）

1. X 主进程启动时，模块记录安装身份（包名、APK 及 split 尺寸、签名证书哈希、versionCode），形成稳定 token；versionCode 只用于缓存失效，不参与业务分支。
2. 首次运行：DexKit 按 7 个 discovery 入口（5 个高熵业务字符串、结构入口、历史种子）定位 URT emit 钩子点，候选按正交特征打分；只有同时具备广告移除原因与指标语义时才允许提前结束发现。分数不足或存在歧义时，最多 5 个候选先挂只读探针，观察到 ≥2 次真实调用且元素形状占比达标才晋升。
3. 模型解析优先使用语义名；模型被混淆时，按接口访问器返回类型与实现类数量识别 URT 接口，按 `toString()` 字符串指纹识别推广元数据和嵌套模块类型，再按访问器或字段类型读取。另行按字符串与方法签名解析详情页和 Compose 过滤入口。
4. 应用自身的广告判定（boolean helper）在运行时语义见证通过之前只以低于删除阈值的权重参与评分——单个被错误解析的 helper 不可能独立删除正常内容；见证发现矛盾时立即禁用该 helper。
5. 解析结果按身份写入缓存（原子替换、LRU 上限），包含新增的模型与 UI 目标；加载时逐目标检查。缓存格式已升级，覆盖安装后旧缓存会自动失效并重新解析，无需手动清理 X 数据。
6. URT emit 通过运行时见证后，只替换 ArrayList 输出，未知 List 实现直接放行；详情页与 Compose 入口另行处理状态对象和持久列表。仅移除确定性广告，不确定内容或无法安全重建的混合模块保留原样。
7. 引导状态机单线程串行化，READY/DEGRADED 终态冻结；20 秒引导 watchdog 只覆盖解析阶段，探针观察期有独立的 30 秒期限，互不干扰。

最新适配分析见 [X 12.48.0 模型混淆与详情页过滤](docs/analysis-12.48.0.md)；早期架构、状态机与 discovery 矩阵见 [X 12.17.0 历史分析](docs/analysis-12.17.0.md)。

## 安装

1. 从 GitHub Releases 下载并安装 APK。
2. 在 LSPosed 的“还原内联钩子”设置中确认已勾选 X。
3. 在 LSPosed 中启用 X AdFree；静态作用域只包含 X。
4. 强制停止 X 后重新打开。首次启动或缓存失效时会进行 DexKit 解析，耗时因设备和 X 版本而异；之后启动复用有效缓存。

模块没有设置页面，开关、作用域和“还原内联钩子”均通过 LSPosed GUI 管理。

## 构建

需要 JDK 17、Android SDK 35，并可从 Maven Central 获取 `io.github.libxposed:api:102.0.0` 与 `org.luckypray:dexkit:2.0.6`。

```powershell
.\gradlew.bat :app:testDebugUnitTest :app:assembleDebug
```

测试 APK 输出到 `app/build/outputs/apk/debug/`。面向普通用户的已签名版本请从 GitHub Releases 下载。

本地构建正式签名包时，沿用自己的 `signing-private/signing.properties` 和签名密钥，并在 JDK 17 环境运行：

```powershell
.\gradlew.bat --no-daemon clean :app:testDebugUnitTest :app:testReleaseUnitTest :app:lintRelease :app:assembleRelease
```

正式包输出到 `app/build/outputs/apk/release/`；缺少签名配置时不会生成正式签名包。不要提交签名材料、`local.properties` 或构建产物。

## 更新与鸣谢

2.1.0 的功能更新来自 **[Costben](https://github.com/Costben) 贡献并已合并的 [PR #1](https://github.com/yylsping/x-adfree/pull/1)**，包括 X 12.48.0 混淆模型适配、详情页与 Compose 过滤、嵌套模块处理及相关测试和分析文档。特别感谢 Costben 的实现、分析与验证。

本次发布说明见 [2.1.0 Release Notes](docs/release-notes/22-2.1.0.md)。

## 许可证

本项目采用 [MIT License](LICENSE)。

## 免责声明

本项目仅供学习、研究和个人设备使用，与 X Corp.、Twitter 或 LSPosed 项目无隶属或认可关系。使用前请确认符合当地法律及相关服务条款。
