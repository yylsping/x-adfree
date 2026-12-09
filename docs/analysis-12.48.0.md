# X 12.48.0-prod.01 静态分析报告（对照 12.17.0 旧绑定）

> 本报告及对应适配实现由 [Costben](https://github.com/Costben) 通过 [PR #1](https://github.com/yylsping/x-adfree/pull/1) 贡献，已合并至主分支；特别感谢其分析、实现与验证。本文保留贡献者的分析记录，不代表 2.1.0 已重新完成真机回归。

> 分析对象：base.apk (12.48.0-prod.01, versionCode 312480001, 17 dex / 171047657 bytes)。
> 证据来源：dex 二进制解析（string_ids/type_ids/method_ids/class_defs 全链）+ jadx 反编译交叉验证。

## 零、2.0.2 在 12.48.0 上的失效实录

模块被 LSPosed 正常加载，但 resolver 装钩后被自身 witness 卸除：

```
resolver target=urt_emit discoveryEarlyStop=true afterEntry=1 score=85
hook target=urt_emit installed=true descriptor=Lcom/x/repositories/search/c;->emit(...) runtimeWitness=pending
witness target=urt_emit state=mismatch element=com.x.models.timelines.n failures=2
witness target=urt_emit state=mismatch element=com.x.models.timelines.items.k0 failures=3
witness target=urt_emit state=failed reason=shapeMismatchLimit action=unhook
bootstrap state=DEGRADED reason=lastHookDisarmed:shapeMismatchLimit hooks=0 failOpen=true
resolver target=model.urtItemInterface path=semantic_name unavailable
    reason=java.lang.ClassNotFoundException: com.x.models.timelines.items.UrtTimelineItem
```

根因是**元素形状识别全线失效**，而非钩点错误（见下）。

## 一、emit 汇聚点：位置正确

`"Ad removal: "` 在 12.48.0 全 17 dex 中**仍然唯一**（classes7.dex），其所在方法：

```
Lcom/x/repositories/search/c;->emit(Ljava/lang/Object;Lkotlin/coroutines/Continuation;)Ljava/lang/Object;
```

与 12.17.0 的 `com.x.repositories.urt.h$c$a->emit` **完全同构**：

- 形状 `(Object, Continuation) -> Object`，声明类实现 `kotlinx.coroutines.flow.k`（FlowCollector）
- 方法体内含 `"Ad removal: "` / `" ads removed (spacing="` / `", brand_safety="` / `", logical_duplicate="` / `"minimum_spacing_ad_removal"` / `"logical_duplicate_ad_removal"`
- 内部遍历 `com.x.repositories.urt.z0.b()` 读取广告移除原因，统计
  `minimum_spacing` / `brand_safety` / `logical_duplicate` 三类
- 结尾 `r0.emit(r1, r2)` 将过滤后的 `List` 交给下游

**结论：12.48.0 把 DefaultURTTimelineRepository 的混淆包名从 `urt` 挪到了 `search`，emit 的内部类编号从 `h$c$a` 漂移为 `c`。字符串锚点没变，钩点语义正确。**

## 二、模型层整体混淆（这是 2.0.2 失效的直接原因）

12.17.0 的模型层未混淆（`UrtTimelineItem` / `TimelinePromotedMetadata` / `getEntryId` 等语义名直接可用）。
12.48.0 **模型层整体混淆**，但 `@kotlinx.serialization.g` 多态层级与 `toString()` 原始字段名保留。

### 2.1 URT 根接口

12.17.0: `com.x.models.timelines.items.UrtTimelineItem`（语义名，2.0.2 依赖它）
12.48.0: **`com.x.models.timelines.items.p0`** — 类描述符已不存在，原始名仅存于
`@DebugMetadata` 与 Kotlin 元数据字符串（`UrtTimelineItem` 字符串命中 13 处）。

```java
@kotlinx.serialization.g
public interface p0 {
    java.lang.String a();   // getEntryId
    long p();               // getSortIndex
    com.x.models.y0 s();    // getClientEventInfo
}
```

16 个实现类：`a2 b1 d2 g2 h0 h1 k0 l1 n0 o1 q0 r1 u1 v0 x1 y0`

三方法形状 `(String, long, com.x.models.y0)` + `@kotlinx.serialization.g` + 实现类数量
是稳定的结构指纹。

### 2.2 访问器改名

| 12.17.0 | 12.48.0 |
|---|---|
| `getEntryId():String` | **`a():String`** |
| `getSortIndex():long` | **`p():long`** |
| `getClientEventInfo():com.x.models.y0` | **`s():com.x.models.y0`** |
| `getPromotedMetadata()` | 字段化，无同名访问器（见 2.4） |

`getEntryId` 字符串全 dex 仅 1 处命中（classes5.dex，非 items 包），`getPromotedMetadata`
**0 处**。2.0.2 的 `InspectionPlan` 用 `type.getMethod("getEntryId")` /
`getMethod("getPromotedMetadata")` 必然返回 null。

### 2.3 条目类映射（`toString()` 保留原始类名与字段名）

| 混淆名 | 原始类名 |
|---|---|
| `k0` | `UrtTimelineCursor` |
| `l1` | `UrtTimelinePost` |
| `d2` | `UrtTimelineUser` |
| `r1` | `UrtTimelineRtbImageAd` |
| `a2` | `UrtTimelineTrend` |
| `n0` | `UrtTimelineEventSummary` |
| `b1` | `UrtTimelineModule` |
| `e1` | `UrtTimelineModuleItem` |

`l1.toString()`:
```
"UrtTimelinePost(postResult=" + a + ", sortIndex=" + b + ", entryId=" + c
  + ", socialContext=" + d + ", promotedMetadata=" + e + ", prerollMetadata=" + f
  + ", clientEventInfo=" + g + ", displayType=" + h + ", hostingModuleMetadata=" + i
  + ", feedbackKeys=" + j + ", feedbackMetadata=" + k + ", facepile=" + l + ")"
```

**`toString()` 是最稳的锚点**：X 不太可能删掉数据类的 toString，而它同时暴露了
原始类名与全部字段名↔字段序号的对应关系。

### 2.4 Promoted 元数据

12.17.0: `com.x.models.TimelinePromotedMetadata`（未混淆）
12.48.0: **`com.x.models.ff`**，类描述符已不存在，原始名仅存于 `toString()`：

```java
@kotlinx.serialization.g
public final class ff {
    public final java.lang.String a;  // impressionId
    public final java.lang.String b;  // impressionString
    public final java.lang.String c;  // disclosureType
    public final java.lang.Long d;    // promotedTrendId
    public final java.lang.String e;  // promotedTrendName
    public final java.lang.String f;  // promotedTrendDescription
    public final java.lang.String g;  // promotedTrendQueryTerm
    public final java.lang.String h;  // advertiserName
    public final java.lang.Long i;    // advertiserId
    public final com.x.models.se j;
    public final com.x.models.af k;
    public final com.x.models.e9 l;
}
// toString() 首段即 "TimelinePromotedMetadata(impressionId=" ...
```

`TimelinePromotedMetadata` 字符串全 dex 命中 387 处（Kotlin 元数据 + toString 拼接），
`promoted_metadata` 命中 335 处。

携带 promotedMetadata 的条目：直接字段 `l1`（字段 `e`，类型 `ff`）、`d2`（字段 `h`，类型 `ff`）、
`r1`（字段 `j`，类型 `ff`）；嵌套一层载荷字段 `a2`（`TimelineTrend` `tf.j`，类型 `ff`）、
`n0`（`EventSummary` `p2.i`，类型 `ff`）。

## 三、2.0.2 失效链路

1. `XTargetResolver` 用语义名加载 `com.x.models.timelines.items.UrtTimelineItem`
   → ClassNotFoundException → `AdDetector.modelInterface` 为 null
   → `looksLikeModelType()` 恒 false
2. `AdDetector.InspectionPlan` 用 `getMethod("getEntryId")` → null
   → `RuntimeWitness.isShaped()` 第二条判据失效
3. `isShaped()` 对所有元素返回 false → `WitnessLogic.onInvocation` 判 STRIKE
4. 3 次 strike 达 `FAILURE_LIMIT` → 真实 unhook + 缓存失效 → `DEGRADED` fail-open

`AdDetector.inspect()` 的广告判定同样依赖 `getPromotedMetadata` /
`getEventSummary` / `getTimelineTrend` / `getItems` / `getItem` / `getEntryId`
六个访问器名，在 12.48.0 上全部为 null，因此即便钩子存活也只会判 NOT_AD/UNKNOWN。

## 四、修复要点

1. **模型接口解析**：改语义名为结构指纹 ——
   `com.x.models.timelines.items` 包内三抽象方法形状 `(String, long, ref)` + 实现类数 ≥6。
2. **访问器与字段识别**：`ModelInterfaceResolver.accessorsOf()` 按返回类型定位接口访问器；`PromotedMetadataResolver` 与 `TimelineModuleResolver` 通过 `toString()` 前缀锚点定位 `TimelinePromotedMetadata`、`UrtTimelineModule` 与 `UrtTimelineModuleItem`，结合返回类型与字段类型扫描读取。
3. **promotedMetadata 判定**：新增类型判据 ——
   元素任一字段类型为解析到的 `TimelinePromotedMetadata` 类。
4. **discovery 加固**：禁止仅凭日志字符串提前终止；候选须同时具备广告移除原因与移除指标语义才触发 early-stop。
5. **详情页与 Compose UI 兜底**：`UiTargetResolver` 与 `UiComposeHooks` 基于字符串与方法签名指纹解析 `PostDetailComponent` 状态转换、`UrtTimeline` 列表渲染与 `AvailablePost` 渲染入口，处理嵌套模块并保护主帖不被误删。

## 五、证据等级

| 结论 | 等级 |
|---|---|
| emit 钩点位置与语义 | VERIFIED_LATEST（dex 字符串唯一性 + jadx 指令级） |
| `p0` = UrtTimelineItem | VERIFIED_LATEST（16 实现类 + 三方法形状 + toString 交叉验证） |
| `ff` = TimelinePromotedMetadata | VERIFIED_LATEST（toString 首段类名） |
| 访问器改名 a/p/s | VERIFIED_LATEST（接口声明 + 实现类 @Override 标注） |
| 字段名↔序号映射 | VERIFIED_LATEST（toString 拼接顺序 + 构造器赋值） |
