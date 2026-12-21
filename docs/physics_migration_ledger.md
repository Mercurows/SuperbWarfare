# SBW 物理迁移台账与防漏清单

> **状态：** **B1-M0 检查点已完成**（2026-12-22）：主模组已仅依赖 Spark Core `1.20.1-2.0.0` 编译通过，客户端可进入新世界并连入专用服，旧物理运行时已从当前编译/运行链路移除，全部载具明确不可用。**B1 尚未完成**：还没有任何真实固定炮台接入原生根刚体；B2 及后续块尚未开始。M0 不是物理能力验收。
>
> **迁移基线：** SBW `superbwarfare` 分支提交 `01e805f1ca`（2026-12-21，迁移前使用旧内嵌 `spark_core:1.20.1-1.4.8`）。当前工作树为 M0 迁移结果：依赖已正式切到 `1.20.1-2.0.0`，旧 `libs/maven` 1.4.8 包及源码中的旧运行时已删除；仅代表 M0 检查点，不代表 B1 或后续能力完成。
>
> **目标核心：** Spark-Core `1.20.1-2.0.0`（1.20.1 Forge，Maven Local 已覆盖发布；公共层只有 `physics.geometry`、`physics.belt`、`physics.terrain.climb`，关节不设 Spark-Core 公共封装，SBW 直接用原生 `PhysicsWorld`/`PhysicsRigidBody`/`New6Dof`）。
>
> **配套设计文档（另一仓库）：** `Spark-Core/docs/plan/进行中/sbw_physics_migration_plan.md`。该文记录路线、调研与取舍；本台账只负责**逐项销项、防漏和验收证据**。

## 0. B1-M0 检查点（2026-12-22）

### 0.1 范围与结论

- **已完成**：去掉旧 `1.20.1-1.4.8` 编译/运行链路；主模组对 `1.20.1-2.0.0` 全量编译通过；开发专用服新建 `m0-world` 就绪；真实开发客户端连接该服并进入世界、保持在线；所有载具（含炮塔残骸）走统一不可用检查点，明确拒绝并清理，不静默落回旧物理或原版移动。
- **明确未完成**：没有任何能成功生成/接管的载具；未验证根刚体、碰撞、休眠、炮塔串链、驾驶或旧存档恢复。`B1` 的完成条件仍是在同一轮内至少点亮并实测一台真实固定炮台根刚体。
- **M0 语义**：`VehiclePhysics.isAvailable() == false`、`supportsPhysics/isManaged/hasBody == false`；中性查询返回 `null`/默认渲染 DTO/`NaN` 等调用方原有 fallback。`VehicleEntity.tick` 与 `TurretWreckEntity.tick` 是统一拒绝门；`ContainerBlockItem` 直接投放容器在创建实体前拒绝，不消耗物品；移动/鼠标输入包不再走 `applyMovementInput`/`mouseInput` 旧回退。

### 0.2 删除、替换与保留

| 项目 | M0 处置 | 说明 / 去向 |
| --- | --- | --- |
| 依赖与打包 | 删除 `libs/maven/cn/solarmoon/spark_core/1.20.1-1.4.8/**`；移除 `bundledSparkCoreRepo`；`gradle.properties` 固定 `1.20.1-2.0.0`；JarJar 范围 `[1.20.1-2.0.0,1.20.2)` | 当前 classpath 与产物只命中 2.0.0；见 §0.3 G1 |
| 旧运行时（31 个 `.kt`） | 整文件删除；完整清单见附录 D | Git 基线 `01e805f1ca` 可回溯；各旧能力行仍为待迁移/迁移中，不因删文件标为已验证 |
| `VehiclePhysics.kt` | 2613 行 → 250 行显式不可用门面 | 保留调用方所需签名；`isManaged/hasBody/supportsPhysics` 为 false；`begin` 只报告拒绝；不注册旧 Spark 事件、不创建 native body；MIGRATION-TODO 指向 CORE-02/04/05/07/08 |
| `VehicleBody.kt` | 2185 行旧多体实现 → 55 行 DTO + 私有构造的未实例化新单根刚体壳 | 保留 `RigidState`/诊断 DTO；`VehiclePhysics.begin` 在 M0 永不返回 `VehicleBody`；原生刚体所有权待 B1 |
| `VehicleTreeRuntime.kt`、`VsVehicleBridge.kt` | 删除 | 旧多体抽象、旧 Spark 事件/VS 桥不再可达；VS 甲板纯数学/测试留待 CORE-12/B5 重新适配 |
| `air/*TreeRuntime`、`LandingGearAssembly`、`AirTerrainModeController`、`AirImpactAccumulator` | 删除旧运行时/耦合；保留 `AttitudeIndicators`、气动/起落架规格与纯动力数学 | AIR/GEAR 行仍待迁移；姿态指示纯数学与现有 Java 调用保留 |
| `StaticTurretTreeRuntime`、`GunMountAssembly`、`TurretArticulationController`、`TreeImpulses` | 删除旧运行时/旧关节代码；保留 `StaticTurretSpec`、`TurretMechanism`、`TurretServo`、`WeaponRecoilFormula`、渲染 DTO | B1 接根刚体、B2 接原生 New6Dof 时重新实现；GUN 行仍未完成 |
| `WheeledTreeRuntime`、`ShipTreeRuntime`、`TrackedTreeRuntime`、`AnimatedBeltRuntime` | 删除旧多体运行；抽出 `WheeledKinematics` 被引用的常量、`ContactSum`、`TrackedDriveCommand` 保留纯数学/DTO | `DeckMotionTest` 改从 `physics.wheeled.ContactSum` 导入并通过；轮式/舰船/履带运行均不可用 |
| 履带旧求解/地形/调试栈 | 删除旧编译/关节/局部地形/自动采样运行时；`TrackedVehicleCompiler` 等不再产生 spec；`TrackedVehicleDefinitions` 仅保留只读定义解析/模型准备 | 纯 `ClosedTrackLoopSolver`、`TrackedBeltChain*`、`TrackedEnvelopeBelt`、`BeltLoop`/`BeltPlane`、模型几何/校验等保留；`TrackedTerrainDebugService` 仅返回 M0 不可用状态；旧 debug 包/渲染器类型保留但无数据源 |
| `VehicleEntity` / `TurretWreckEntity` | 移除 `PhysicsVehicle`、`SkipDefaultPawn` 标记接口；增加 tick 统一拒绝门 | 实体仍注册/可实例化（保证 `/summon` 能走到明确拒绝日志），但不会运行移动、控制或旧物理；不是“成功生成了一台载具” |
| 网络/表现兼容 | 保留包编解码/注册、`RigidState`、`VehicleSnapshot`、`VehiclePhysicsRenderState`、`ArticulationRenderState`、`AirRenderState`、`WheelRenderState`、`TrackedRenderState`、`VehicleInputTiming` | `VehiclePhysicsStateMessage.accept` 丢弃；`VehicleMovementMessage`/`MouseMoveMessage` 不再执行旧输入分支；渲染/相机/HUD 走既有空态 fallback |
| 领域纯数学/测试 | 保留并验证 6 个测试类、29 个测试全部通过 | `DeckMotion` 仅保留速度场/grip 纯函数；`GroundDynamicsControl` 仅保留坡顶耗散数学、旧 row 写入删除；`TrackedSuspension` 仅保留静态审计数据，旧 Spark 行适配删除；`TrackedClosedBelt` 仅保留编译器纯几何 |

### 0.3 M0 验证证据（2026-12-22）

**环境备注：** 当前环境 `gradlew.bat` 的腾讯镜像分发 ZIP 已损坏（实际为脚本页面而非 zip），故验证命令用已缓存的 Gradle 8.14.4（`%USERPROFILE%\.gradle\wrapper\dists\gradle-8.14.4-bin\...\gradle.bat`）和 JDK 17 执行；这只影响执行入口，不改动项目源码/结果的判定。开发运行目录用新增的 `-PdevRunDir=...` 隔离，不触碰旧 `run/saves`。

| 门禁 | 命令 / 场景 | 实际结果 |
| --- | --- | --- |
| 编译 | `gradle test --console=plain`（首次在线补齐测试 gson，其后 `--offline` 可复跑） | `BUILD SUCCESSFUL`；`:compileKotlin`、`:compileJava`（含 Mixin AP）、`:kspKotlin`、`:processResources`、`:test` 全通过；无 `NoClassDefFoundError` |
| 单测回归 | 同上 JUnit 报告 `build/test-results/test/TEST-*.xml` | **29 tests, 0 failures, 0 errors, 0 skipped**：`VehicleDeckSpaceTest` 9、`VehicleDeckSyncTest` 5、`DeckMotionTest` 3、`RunningGearSpinTest` 5、`WallClimbTest` 4、`WheelDriveTest` 3 |
| G1 classpath | `gradle dependencyInsight --dependency spark_core --configuration runtimeClasspath --offline` | 唯一条目 `cn.solarmoon:spark_core:1.20.1-2.0.0`；旧仓库已移除 |
| G1 产物 | `gradle jar --offline` → `build/libs/superbwarfare-0.8.10-snapshot-mc1.20.1-01e805f1ca.jar`（最终 97,885,510 bytes，11,257 entries） | 内含 `META-INF/jarjar/spark_core-1.20.1-2.0.0.jar`；`metadata.json` 中 `artifactVersion=1.20.1-2.0.0`、范围 `[1.20.1-2.0.0,1.20.2)`；嵌套核心内旧 `physics/articulation`、`track`、`SparkPhysics`、`PhysicsJoints`、`PhysicsVehicle`、`SkipDefaultPawn` 等条目 **0 条**；SBW jar 中旧 `*TreeRuntime`/`AnimatedBeltRuntime`/`GunMountAssembly` 等 class **0 条** |
| G2 源码 | 旧 API 导入/标记接口/旧运行时类型搜索（见 §7 G2 式） | 源码旧类引用 0；仅剩说明性注释、`TrackedTerrainRevisionToken`（SBW 本地纯数据类，名字包含子串）和 `MIGRATION-TODO(...)`；旧标记 supertypes 0 |
| 专用服启动 | `gradle runServer --console=plain --offline -PdevRunDir=build/m0-server`；新建 `build/m0-world`；日志 `build/m0-server/logs/latest.log` | `Preparing level "m0-world"` → `Done (4.305s)!`；Spark `Server PhysicsThread ... rigid body in world: 0`。启动前的 `sbwloadertest:tom_7` 数据校验错误和 VS/其他模组 mixin 警告为基线外部噪声；无 SBW/Spark 致命错误、无 `NoClassDefFoundError` |
| 载具拒绝门（真实固定炮台/炮塔残骸/真实另一车型） | RCON：`forceload add 0 0` 后 `/summon superbwarfare:hpj_11 8 100 8`、`/summon superbwarfare:turret_wreck 12 100 8`；客户端在线时 `/summon superbwarfare:mk_42 8 65 8` | 命令短暂回显 summoned，首 tick 即被 `VehicleEntity.tick`/`TurretWreckEntity.tick` 拒绝并 `discard()`；日志分别出现 `[SBW physics M0] entity.superbwarfare.hpj_11 is unavailable: MIGRATION-TODO(CORE-02)...`、`...turret_wreck...`、`...mk_42...`，均说明 legacy 1.4.8 physics and vanilla driving fallback are disabled；随后 `execute if entity @e[type=...]` 对三型均 `Test failed`；玩家保持在线；Spark 刚体计数保持 0。**这是显式不可用验证，不是 B1 生成验证。** |
| 客户端进入世界 | `gradle runClient --console=plain --offline -PdevRunDir=build/m0-client "-PdevClientArgs=--quickPlayMultiplayer 127.0.0.1:25570 --username M0Tester"` | 新客户端目录 `Setting user: M0Tester` → `Connecting to 127.0.0.1, 25570`；服务端 `M0Tester ... logged in ... at (8.5, 101.0, 8.5)`、`M0Tester joined the game`；在线时 RCON `list` 返回 1 人，`data get entity M0Tester Pos` = `[8.5d, 60.0d, 8.5d]`（已落地）、`Dimension = "minecraft:overworld"`；客户端进程持续 `Responding=True`，日志 `Client PhysicsThread ... rigid body in world: 0`；客户端日志中无 SBW/Spark 致命错误或断线。客户端启动仍有基线数据校验报错（`HideForTurretControllerWhileZooming` 等 8 项），与本次物理删改无关，未阻止连接 |
| 正常退出 | RCON `stop`；关闭客户端窗口（taskkill） | 服务端 `Stopping the server` → 全维度 `All chunks are saved`；客户端 `Stopping!`；两个 Gradle 任务均 exit code 0 |

**证据文件（本机工作树，`build/` 不入库）：** `build/m0-test.log`、`build/test-results/test/TEST-*.xml`、`build/m0-jar.log`、`build/m0-spark-dependency.txt`、`build/m0-server/logs/latest.log`（重启后含客户端联机/`mk_42` 拒绝/正常关服）、`build/m0-server-console.log`（首次启动，含 `hpj_11`/`turret_wreck` 拒绝）、`build/m0-server-console2.log`、`build/m0-client/logs/latest.log`、`build/m0-client-console.log`。M0 只验收编译/启动/明确拒绝；下一动作是 B1：让至少一台真实固定炮台生成并走新根刚体闭环后，才可把本文件状态改为 B1 验证中/已验证的对应项。

## 1. 目的与使用规则

1. **每个旧能力必须有去向。** 去向只有：原生复用/适配、保留 SBW 纯数学或领域算法、原生重写、**经用户确认的降级**、**经用户确认的废止**。迁移时顺手丢掉不算“简化”。
2. **聊过的决定要落账。** 任何降级、废止、接口删除、临时禁用车系都必须在对应行写明决定与日期；编码者不能自行把未实现标成“降级”。
3. **先易后难不改变覆盖面。** 分块只是排序；块结束时，该块涉及的**所有车型/子类型/配置字段/输出字段**都要有单独的去向或子项，不能只验一个代表载具。
4. **只有证据才算完成。** “编译通过”“实机看了一下”不是完整证据。证据要能复查：测试名、具体载具 ID、场景、结果；实机项至少写明构建/日期/载具/通过条件。
5. **台账与代码同提交。** 每个迁移块的改动包含：代码、旧路径删除、本台账状态与证据更新、需要时新增的测试。评审先看旧路径删掉的行为是否都能在台账找到对应行。
6. **发现漏项就新增行。** ID 一旦分配不重用；拆项/合并要写别名和去向，不静默删除旧 ID。

### 1.1 状态

| 状态 | 含义 |
| --- | --- |
| `待迁移` | 基线能力仍由旧实现承担或尚未接入新后端；本初始台账全部为此状态 |
| `迁移中` | 当前块正在实现，尚未满足完成条件 |
| `待验证` | 新代码已落地，但还缺实机/自动测试证据或旧路径尚未移除 |
| `已验证` | 实现、旧路径处置、证据与车型/配置覆盖都已补齐 |
| `阻塞` | 有具体外部条件；必须在行内写明原因和解除条件 |
| `已停用（M0）` | 仅用于附录 B 车型矩阵：旧实现已在 M0 删除，原生实现尚未开始；生成入口明确拒绝，没有可用物理或原版移动回退 |

> **M0 后读表说明：** 自 2026-12-22 M0 起，当前树已无旧物理运行时。B1 正在处理的行标 `迁移中`（旧实现已删、新原生实现未齐）；B2～B7 的行暂保留 `待迁移`，含义是“旧路径已统一停用，目标块的新实现尚未开始”，**不再表示旧实现仍在运行**。任何行只有满足 §6.3 的实现+实机/自动证据才可标 `已验证`。

### 1.2 处置

- `复用`：旧逻辑/纯数学与新核心无关，直接保留，最多做接口适配。
- `原生重写`：用新核心原生刚体/关节/事件重写接入。
- `允许降级`：用户已确认可按简化行为实现；必须在验收场景覆盖降级后的底线（稳定、可驾驶、无明显抖动/穿模）。
- `废止`：用户确认不再需要；行内写决定，不留死代码或空兼容壳。
- `待定`：尚未决定；块结束前必须收敛并记录。

### 1.3 初排迁移块（可调整，调整时同步修改各表“初排”列）

| 块 | 范围 | 说明 |
| --- | --- | --- |
| **B1** | 主模组接入底座 + 真实固定炮台根刚体 | 先收敛主入口/生命周期/碰撞/快照，不先写通用关节框架 |
| B2 | 炮塔 → 炮管 → 后坐原生 `New6Dof` 串链 | 瞄准、限位、后坐回弹、输出状态；先不把稳像算入本块 |
| B3 | 伺服前馈稳定 | 保留游戏性效果，参考/移植 MM 工程实现并在 SBW 轴系/步长下调稳 |
| B4 | 轮式与起落架，及平滑地形消费 | 单轮/起落架可作块内步骤，但验收必须是真实载具主链路；接入 `LocalHeightField`/`TerrainSamples` 等 |
| B5 | 空中飞行与舰船/两栖完整行为 | 固定翼/直升机/无人机/飞艇/船只控制与输出补齐 |
| B6 | 履带 | 简化路线 + 公共几何/节布局复用；旧局部地形网格/加权行明确处置 |
| B7 | 清理、回归、性能与交付 | 旧 API/旧 jar/临时占位归零，全车型矩阵收口 |

> 各表“初排”只是排序索引，不是完成顺序的承诺；同一能力若被拆分，以子项状态为准。

## 2. 基线事实（用于复查遗漏）

以下为 2026-12-22 对 SBW `01e805f1ca` 工作树的实际统计；正式迁移开始后旧代码会删除，复查应使用基线提交或本台账附录。

- `src/main/kotlin/com/atsuishio/superbwarfare/physics/`：**126 个 Kotlin 文件**，非空物理代码 41,237 行。分布：根目录 23、`tracked/**` 70、`air` 15、`ground` 8、`water` 4、`wheeled` 4、`turret` 2。
- **39 个物理文件**直接导入新核心已不存在的旧 Spark 符号（`articulation.*`、`MultiBody*`、`PhysicsJoints`、`PhysicsSuspension*`、`SuspensionRow*`、`TrackRun*`、`ContactSnapshot`、`SubstepStamp`、`TerrainRevisionToken`、`TerrainRegionSnapshot*`、`ExactTerrainBox`、`query.sweepBody`、`SparkPhysics`、`VehicleControlMode`、`PhysicsLevelNotRunningException` 等；完整清单见附录 A）。
- 另有 **3 个物理文件**（`DeckMotion.kt`、`tracked/TrackedEnvelopeCollision.kt`、`tracked/TrackedTerrainCollision.kt`）只导入新核心仍保留的符号；合计 42 个物理文件直接依赖 Spark。
- `physics/` 外有 **35 个 Kotlin 文件**直接导入 SBW 物理类型或旧 Spark 物理类型；`VehicleEntity.kt`、`TurretWreckEntity.kt` 还直接导入已删除的旧标记接口 `PhysicsVehicle`、`SkipDefaultPawn`。外部调用点是主链路验收范围，不能只迁 `physics/` 内文件。
- **43 个内置载具定义**（`src/main/resources/data/superbwarfare/sbw/vehicles/*.json`，对应 43 个 `assets/.../sbw/vehicles/*.json`）；按声明推导的初始覆盖见附录 B。另有附属模组通过 `VehiclePhysicsRegistry`/`RegisterVehiclePhysicsEvent` 扩展，见 `CORE-01`。
- 现有 6 个测试文件作为基线参考：物理相关 4 个 `DeckMotionTest`、`RunningGearSpinTest`、`WallClimbTest`、`WheelDriveTest`；载具甲板/同步 2 个 `VehicleDeckSpaceTest`、`VehicleDeckSyncTest`。纯算法在迁移中应继续可用，不能因换核心静默删除。

**M0 后当前树快照（2026-12-22）：**

- `physics/` 现有 **97 个 `.kt`、22,962 行**：基线 126 个文件经 M0 删除 31 个旧运行时/旧耦合文件，新增纯 DTO/数学 `wheeled/ContactSum.kt`、`tracked/TrackedDriveCommand.kt`，其余保留文件中有 10 余个只做了去旧依赖裁剪（见 §0.2 与附录 D）。
- 源码级旧 Spark 1.x API / 旧 `PhysicsVehicle`、`SkipDefaultPawn` 标记引用 **0**；`MIGRATION-TODO(...)` 为当前 B1 及后续块合法占位（见 §0、`rg` 清单），不是已完成标记。
- 当前仅验证到“主模组编译/启动 + 所有载具显式不可用”；新原生刚体数量在服务端与客户端开发运行日志中均为 **0**。

## 3. 能力台账

> 约定：旧锚点列是**定位入口**，不是完整调用图；块开工时必须用“展开到方法/字段”规则（§6）检查其全部调用方。初始状态全部 `待迁移`、证据均为 `—`。

### 3.1 跨子系统接入与生命周期（CORE）

| 编号 | 能力 / 旧锚点 | 初始处置 | 目标归属（待实现） | 状态 | 验证证据 | 初排 |
| --- | --- | --- | --- | --- | --- | --- |
| CORE-01 | 模型识别、准入与扩展：`VehiclePhysicsRegistry`、`VehiclePhysicsAllowlist`、`GroundVehicleAllowlist`、`TrackedPhysicsAdmission`、`Physics.Model`/`EngineType` 推导、`RegisterVehiclePhysicsEvent` | 重写适配 | SBW 内新分派；保留公开模型枚举、JSON 覆盖、注册事件与附属模组扩展点 | 迁移中 | 2026-12-22 M0：模型枚举/JSON/注册仍可读；旧运行时分派已删；`supportsPhysics` 统一 false，原生分派待 B1 | B1 |
| CORE-02 | 车体创建与销毁：`VehicleBody.create/place/reset/close/closeNow/closeAsync`、`closeInProgress/closeNeedsRetry`、`retryFailedCloses`、`closeVehicles`、`onLevelLoad`、失败装配标记 | 原生重写 | 每台车独立原生刚体/关节所有权，物理线程操作；异步关闭与重试按新核心重做 | 迁移中 | 2026-12-22 M0：旧 VehicleBody/VehicleTreeRuntime 删除；VehicleBody 仅余 DTO 与未实例化壳；`begin()` 显式拒绝，原生创建/关闭/重试待 B1 | B1 |
| CORE-03 | 输入捕获与排序：`localInput/serverInput/serverMouseInput`、`DriveFrame`、`VehicleInputTiming`、`VehicleLatencyWindow`、`sampledInput`、`acknowledgeSolvedInput`、`DriveFrame.mode/awake/brake/engineActive` | 重写适配 | 保留游戏线程采样、序列号/延迟语义，驱动新后端；不能直接搬旧线程状态机 | 迁移中 | 2026-12-22 M0：VehicleInputTiming 等 DTO 保留，DriveFrame 删除；输入包在无支持时直接忽略，不再调用旧 applyMovementInput/mouseInput；新时序待 B1 | B1 |
| CORE-04 | 每步管线：`preStep/prepare/afterSolve`、`installStepHooks`、`onArticulationSolved`、`notifySnapshotReady`、`VehicleSnapshotCadence`、`PhysicsStepProgress/SubstepStamp` 旧依赖 | 原生重写 | 新核心步进前后钩子 + 固定 60 Hz 步长契约；确认服务端/客户端各自职责 | 迁移中 | 2026-12-22 M0：旧 Spark 步进/订阅删除，无新步进钩子；VehicleSnapshotCadence 纯类暂留未接入 | B1 |
| CORE-05 | 外力入口：`VehiclePhysics.impulse/angularImpulse/explosion/fireRecoil/applyExternalRecoil`、`TreeImpulseEvent`、`VehicleBody.impulse/angularImpulse/fireRecoil` | 原生重写 | 根刚体原生 apply impulse/torque；物理后坐滑台部分另见 `GUN-08` | 迁移中 | 2026-12-22 M0：TreeImpulses/旧队列删除；门面保留签名但无体可施、fireRecoil=false；原生 impulse/torque 待 B1 | B1/B2 |
| CORE-06 | 姿态/速度查询：`isManaged/hasBody/currentVelocity/currentAngularVelocity/currentRotation/isGrounded/hasGroundDrive/hasBody`、`interpolatedWorldPosition`、`displayKmh/speedBlocksPerTick`、`supportsPhysics`、`shouldSuppressVanillaTeleport` | 重写适配 | 从新后端快照/双精度位姿读取，保留实体调用方语义 | 迁移中 | 2026-12-22 M0：门面签名编译通过；未装配返回 false/null/NaN，interpolatedWorldPosition 回退实体 lerp；无原生状态可读 | B1 |
| CORE-07 | 服务端快照与客户端呈现：`VehicleSnapshotTimeline`、`VehicleSnapshot`、`present`、`acceptSnapshot`、`observeDraw`、`advancePresentation`、`renderSnapshot/renderState`、`enqueue/drainInboundSnapshots`、`managesAirRender`、`presentedTickStartRigid` | 重写适配 | 保留服务端权威、客户端纯呈现/插值；继续输出 `RigidState`/`VehiclePhysicsRenderState` 结构供渲染/HUD | 迁移中 | 2026-12-22 M0：保留 VehicleSnapshot/RigidState/渲染 DTO 与既有 fallback；旧 SnapshotPublishPolicy/timeline 删除；收/发/呈现均空操作，新缓冲待 B1 | B1 |
| CORE-08 | 存读档与重连：`save/load/join`、`VehicleSnapshotCadence`、实体 NBT 中物理相关字段、服务器重启后恢复/重建 | 重写适配 | 新核心不序列化 Bullet 对象；仅持久化原有可恢复状态并重建装配；确认旧存档兼容边界 | 迁移中 | 2026-12-22 M0：旧 join/save/load/chunk unload 缓存删除；门面 save/load 无操作；旧存档载具按不支持拒绝，不作恢复承诺；新持久化待 B1 | B1/B7 |
| CORE-09 | 碰撞事件与伤害：`onResolvedContact/ContactSnapshot`、`VehicleImpact`、`impacts`、`reportHullImpacts`、`onBodyEvent/onCollideProcessed`、`handlesAirImpacts`、碰撞冲量阈值 | 重写适配 | 新核心原生接触/事件回传；保留实体伤害/撞击音频等消费方；空中的分类见 `AIR-07` | 迁移中 | 2026-12-22 M0：旧接触监听/VehicleImpact/空中累加器删除；handlesAirImpacts=false；无原生接触数据，新事件桥待 B1 | B1 |
| CORE-10 | 旧标记接口：`VehicleEntity`、`TurretWreckEntity` 的 `PhysicsVehicle`、`SkipDefaultPawn`；旧 `BodyRuntime`/`PhysicsJoints` 调用 | 废止 | 旧标记为 1.4.8 发现机制残留，2.0.0 无对应符号；已删除两处 supertypes，不保留假接口/无需替代标记；准入改由显式门面门控 | 已验证 | 2026-12-22 M0：两实体移除旧 import/supertype，compileKotlin/compileJava 通过；源码旧标记 0；运行不再由旧标记发现或驱动 | B1 |
| CORE-11 | 诊断与调试面：`diagnostic()`、`observeStability/stabilityObservation`、`debugSupportSummary`、碰撞/地形调试输出、`SbwTestCommand` | 待定 | 保留诊断能力的最小集合，逐项决定迁移或废止；`MIGRATION-TODO` 不得留到收尾 | 迁移中 | 2026-12-22 M0：diagnostic/stabilityObservation 保留为 null；旧 debug capture/runtime 删除；TrackedTerrainDebugService 明确返回不可用，网络包/渲染器保留编译但无数据源 | B1/B7 |
| CORE-12 | 甲板/外部世界耦合：`DeckMotion.attachHull`、`VsVehicleBridge`、`VsVehicleEvents`、`VehicleShipReaction`、甲板/船体同步、`VehicleDeckSpace/Sync` 外部调用 | 待定 | 无 Valkyrien 时保持安全退化；有集成时用新核心提位姿/速度；不得因物理换核破坏甲板承载逻辑 | 迁移中 | 2026-12-22 M0：VsVehicleBridge/旧 hull 事件 hook 删除；DeckMotion 纯速度场/grip 保留；DeckMotionTest/VehicleDeckSpaceTest/VehicleDeckSyncTest 共 17 测通过；新旧核心甲板提位姿尚未接入 | B1/B5 |

### 3.2 根刚体、碰撞与表现（HULL）

| 编号 | 能力 / 旧锚点 | 初始处置 | 目标归属（待实现） | 状态 | 验证证据 | 初排 |
| --- | --- | --- | --- | --- | --- | --- |
| HULL-01 | 碰撞形状：`resolveLocalCollisionParts`、`compoundBoxShape`、`CollisionPart`、`OBB`→本地盒、`FallbackHullSize/Center`、缺省碰撞盒、炮塔/机翼等子体碰撞归属 | 原生重写 | 车体碰撞盒挂根刚体，可动子体碰撞盒挂各自刚体；常规子体自碰撞走同 owner/零组过滤，例外才管理 ignore | 迁移中 | 2026-12-22 M0：旧 VehiclePhysics/VehicleBody/Vs 碰撞盒与多体建形删除；CollisionPart/VehiclePhysicsSpec DTO 保留；未创建任何原生碰撞形状 | B1 |
| HULL-02 | 质量、惯量与重心：`VehicleMassPlan`、`centerOfMassOffset`、`mass`→kg、`half/localCenter/pivot`、`MassFraction` 分配 | 重写/复用数学 | 根刚体质量惯量按新质量计划分配；保留质量闭合校验，降级后的质量分配规则写决定 | 迁移中 | 2026-12-22 M0：VehicleMassPlan 纯计划代码保留并可编译；旧壳/运行时从未创建刚体，原生质量惯量分配待 B1 | B1 |
| HULL-03 | 刚体材质与休眠：摩擦、弹性、线性/角阻尼、重力、CCD、休眠阈值、`activate`/唤醒 | 原生重写 | 新 `PhysicsRigidBody` 原生参数；外力/伺服时显式唤醒策略由 SBW 决定 | 迁移中 | 2026-12-22 M0：旧材质/休眠/阻尼参数写入删除；门面 begin 永不装配，无原生刚体参数可验 | B1 |
| HULL-04 | 位姿与枢轴：`publishHullPose`、`applyHullPose`、`center/origin`、`initial RigidState`、`PreserveEntityAngles`、`VehiclePoseGuard`、客户端实体表现 | 原生重写 | 双精度位姿与实体表现解耦；固定炮台原朝向保留语义按真实模型检查 | 迁移中 | 2026-12-22 M0：RigidState/VehicleSnapshot DTO 保留；未发布原生位姿，interpolatedWorldPosition 走既有实体 lerp fallback；新枢轴映射待 B1 | B1 |
| HULL-05 | 碰撞组与 owner：`PhysicsHost owner`、`collisionGroup`、`collideWithOwnerGroups`、与地形/其他载具/抛射物/可推动物体碰撞；同 owner 不相撞、例外 ignore 管理 | 原生重写 | 每台车/装配共用稳定 owner 与明确碰撞掩码；不得依赖旧 `CollisionGroups` 数值或默认规则 | 迁移中 | 2026-12-22 M0：旧 CollisionGroups/owner/多体碰撞代码删除；未分配新原生 owner/掩码/碰撞组，原生语义待 B1 | B1 |
| HULL-06 | 地面支撑与稳定辅助：`GroundDynamicsControl`、`stabilizeGroundAngularVelocity`、`VehiclePoseGuard`、`GroundVehicleLayout`、根刚体扶正/阻尼/防倾 | 允许降级 | 简化到原生力/力矩/稳定约束；按固定炮台先验证再轮式/履带复用，不追求旧自定义求解保真 | 迁移中 | 2026-12-22 M0：GroundDynamicsControl 仅保留坡顶/卸载纯数学；旧 MultiBodyAttachment 阻尼行写入删除；未接新原生扶正/阻尼 | B1/B4 |
| HULL-07 | 接地/睡眠/唤醒稳定性观测：静置落地、受冲量、休眠后外力唤醒、跨卸载重启；`VehicleMotionWindow`、稳定观察 | 原生重写 | 新后端的静置/受扰/重启门槛与诊断 | 迁移中 | 2026-12-22 M0：observeStability/stabilityObservation 保留 null 返回，旧观测实现删除；只验证了拒绝门（真实载具三型均不保留实体），静置/冲量/重启观测待 B1 | B1 |
| HULL-08 | 特殊刚体交互：爆炸/撞击推动、可推动实体、甲板承载、水下/浮力对根体、抛射物反作用 | 待定 | 逐项在对应域登记；外力统一走 `CORE-05`，船体浮力见 `SHIP-01` | 迁移中 | 2026-12-22 M0：爆炸/冲量/后坐门面全为空操作；DeckMotion 仅保留速度采样纯数学；特殊交互原生实现随 B1/B5 逐项恢复 | B1/B5 |

### 3.3 炮塔、炮管、后坐与稳像（GUN）

| 编号 | 能力 / 旧锚点 | 初始处置 | 目标归属（待实现） | 状态 | 验证证据 | 初排 |
| --- | --- | --- | --- | --- | --- | --- |
| GUN-01 | 炮塔偏航旋转副：`GunMountAssembly` yaw link、`ArticulationSpec(turret)` 轴/上下限/连续/初始 yaw/pivot/安装朝向 | 原生重写 | `hull→turret` 单自由度 `New6Dof`；显式原生六轴配置并实测方向/符号/限位 | 待迁移 | — | B2 |
| GUN-02 | 炮管俯仰/摇架旋转副：cradle link、安装俯仰/横滚、`mountPitchRad/mountRollRad`、上下限、初始 pitch | 原生重写 | `turret→cradle` 单自由度 `New6Dof`；核对默认 XYZ 角方向与物理角速度符号 | 待迁移 | — | B2 |
| GUN-03 | 后坐滑台移动副：`recoil link`、`BarrelRecoilSpec.axis/maxStrokeM`、后坐位移/速度、限位与回位 | 原生重写 | `cradle→recoil` prismatic `New6Dof`；核对原生平移轴符号/软限位特性、初始位置 | 待迁移 | — | B2 |
| GUN-04 | 后坐复进弹簧/阻尼：`stiffnessNPerM/recoilDampingNsPerM/returnDampingNsPerM/preloadN/maxForceN`、回弹能量 | 原生重写 | 原生 spring/damping/motor 或受控力；实测 stiffness/damping 单位、稳定性、预压/回返；不再照搬旧非对称阻尼参数即认为等价 | 待迁移 | — | B2 |
| GUN-05 | 炮塔/炮管/后坐/配重质量惯量：`turretMassKg/cradleMassKg/recoilMassKg`、`balanceProp`、质量计划、质心 | 复用数学/适配 | `VehicleMassPlan` 分配新刚体质量惯量；保留质量闭合校验 | 待迁移 | — | B2 |
| GUN-06 | 瞄准驱动：`turretYaw/barrelPitch` 目标、`maxRateRadPerS/maxAccelRadPerS2/maxTorqueNm`、`TurretArticulationController`、`TurretServo`、`articulationEnabled/servoForce/massFraction`、部分物理速率限制 | 允许降级 | 原生 servo/motor + SBW 内所需限速/限力；`TurretServo` 等纯数学可复用；不再保留旧加权行状态机 | 待迁移 | — | B2 |
| GUN-07 | 炮塔输出：`GunMountState`、`ArticulationRenderState`（yaw/pitch/recoil/recoilVel/recoilBone/blockedDirection）、`baseMotion/gunMountState/hasRecoilSlide`、客户端炮塔/炮管/后坐插值 | 重写适配 | 从新关节读取/换算为原输出字段；`recoilBone` 驱动动画，保持渲染与瞄准消费方可读 | 待迁移 | — | B2 |
| GUN-08 | 开火物理后坐路由：`VehiclePhysics.fireRecoil`、`drivesRecoilSlide`、`hasPhysicalBarrelRecoil`、`WeaponRecoilFormula`、`applyExternalRecoil`、`useExplicitImpulse/recoilImpulseNs/recoilFactor/recoilScale/ExplosionScale`、根体反冲与滑台分配 | 重写/复用公式 | 物理后坐按新串链施加到 recoil 刚体，车体反作用由约束自然产生或显式补充；必须验证炮口动画与实际滑台一致 | 待迁移 | — | B2 |
| GUN-09 | 稳定器与伺服前馈：`StabilizerType`、`aimGuns(worldAimDir/stabilizerType)`、`TurretServo`、`syncAim`、`VehicleEntity` 世界瞄准→安装系 IK、炮管/炮塔陀螺补偿、MM 前馈参考 | 重写（保留游戏性） | SBW 内部前馈/稳像适配；不可随“全部可降级”删除，不复刻旧物理稳像器全部内部实现但必须实测稳像效果 | 待迁移 | — | B3 |
| GUN-10 | 阻挡/堵转反馈：`turretBlockedDirection`、`barrelBlockedDirection`、炮塔撞墙/卡滞、外力使炮塔被推动、无乘员时自由偏转 | 允许降级 | 原生接触/限位/外部力矩下的可接受表现；明确哪些旧精确堵转检测/方向反馈降级 | 待迁移 | — | B2 |
| GUN-11 | 炮塔归属与分支：`TurretMechanism`、主/副炮塔哪些有物理刚体、`mainTurretRuntime`、无炮塔/`articulationEnabled=false`/无炮管/无后坐配置、无人控制与 AI/远程瞄准 | 重写适配 | 明确每个配置的物理串链长度与输出；禁止只迁主炮塔后副炮塔/无炮塔车型静默缺失 | 待迁移 | — | B2 |

### 3.4 轮式、悬挂与起落架（WHEEL / GEAR）

| 编号 | 能力 / 旧锚点 | 初始处置 | 目标归属（待实现） | 状态 | 验证证据 | 初排 |
| --- | --- | --- | --- | --- | --- | --- |
| WHEEL-01 | 轮位/悬挂几何解析：`GroundVehicleLayouts`、`GroundVehicleLayout`、`WheelStationSpec`、`SideSuspensionSpec`、`WheelRole/WheelSide`、`steerable/driven/rigidSuspension`、`contactRadius` | 复用数学/适配 | 保留 SBW 布局解析；输出新后端轮轴/悬挂锚点，坐标系变更须实车核对 | 待迁移 | — | B4 |
| WHEEL-02 | 轮质量与惯量：`VehicleMassPlan.wheeled`、`wheelMassFraction`、`ground/wheeled` 质量分配 | 复用数学/适配 | 新刚体质量惯量闭合；简化路线下的轮体质量保留/调整写决定 | 待迁移 | — | B4 |
| WHEEL-03 | 悬挂：旧 `PRISMATIC` 悬架小车/`WheeledTreeRuntime`；`SuspensionEnabled/TravelUp/Down/Frequency/CompressionDamping/ReboundDamping/AntiRoll/MaxForce/MaxSupportAcceleration/CompressionVelocityLimit/SideOffset/VisualScale/VisualMaxOffset`、逐部位覆盖、`RigidSuspension` | 允许降级 | 轮体/悬挂 prismatic + 原生 spring/damping 或普通力；保留刚性悬挂禁用弹性调参语义；不再要求旧加权点行 | 待迁移 | — | B4 |
| WHEEL-04 | 转向与轮转驱动：旧转向 revolute/转向电机、`WheelDriveTorque/WheelSteeringAngle/WheelSteeringForce/MaxSteeringTorque`、`WheelDrive`、轮 spin/制动 | 允许降级 | 转向 revolute/原生 motor，轮转 motor + 制动；确认每个轮位驱动/从动/转向正确 | 待迁移 | — | B4 |
| WHEEL-05 | 轮胎接触与摩擦：旧点行/加权摩擦组、`TireLongitudinalStiffness/TireLateralStiffness`、`WheelTyreFriction/WheelLateralFriction/WheelCorneringGripShare`、滚动阻力、`WheelAcceleration/WheelBrakeDeceleration` | 允许降级 | 原生接触摩擦 + 简化外环驱动；**不得与新方案叠加两套轮胎力模型**；逐参数说明保留/降级/不用 | 待迁移 | — | B4 |
| WHEEL-06 | 地面动力链：`GroundEngine`、`GroundTransmission`、`GroundTransmissionConfig/Resolver`、`RunningGearSpin`、档位/RPM/倒车/空挡/驻车/发动机开关/能量消耗 | 复用数学/适配 | 领域数学保留；输入改为新后端轮速/车体速度，输出仍进驱动与 `VehiclePhysicsRenderState.gear/engineRpm` | 待迁移 | — | B4 |
| WHEEL-07 | 驾驶控制：`VehicleControlMode`、油门/制动/转向、键盘/鼠标/AI/遥控输入、`localInput`/`serverInput`、`DriveFrame` 字段、`control`/`velocityChanged` 与原版移动保护 | 重写适配 | 保留输入优先级/网络/客户端预测边界；新物理正式接管时不得同时让原版 move 改车体 | 待迁移 | — | B4 |
| WHEEL-08 | 轮式输出：`WheelRenderState(suspensionTravel/steeringAngle/spin/grounded/steerable)`、`grounded`、轮式 HUD/音效/动画消费；`captureRunningGear` | 重写适配 | 新后端输出同语义状态，注意符号/单位/角度插值；实车验证视觉轮位与物理接触一致 | 待迁移 | — | B4 |
| WHEEL-09 | 两栖轮式：`AmphibiousWaterSpec/Resolver`、`AmphibiousWaterPhysics`、水陆切换、`ShipControlInput/amphibiousInput` | 待定 | 与 `SHIP-03` 联动；明确保留/降级范围，不因先迁陆地车辆静默丢两栖 | 待迁移 | — | B5 |
| GEAR-01 | 起落架与滑橇：`LandingGearAssembly`、支柱 prismatic/弹簧/阻尼、机轮/滑橇、转向/轮转、收起位置伺服、`GearStationSpec/SkidSpec`、`gearMassFraction` | 允许降级 | 简化原生 prismatic + spring/motor/接触；不再追旧渐进油气弹簧/非对称阻尼/点行轮胎保真 | 待迁移 | — | B4 |
| GEAR-02 | 起落架状态与收放：`GearWheelRole`、`LandingGearLayout`、gearDeploy/gearCompressions/hover/grounded、起落架收放与甲板/地面状态联动 | 重写适配 | 输出 `AirRenderState.gear*`/`gearCompressions` 等，先验证真实飞机地面滑行/起降流程 | 待迁移 | — | B4/B5 |

### 3.5 空中与舰船（AIR / SHIP）

| 编号 | 能力 / 旧锚点 | 初始处置 | 目标归属（待实现） | 状态 | 验证证据 | 初排 |
| --- | --- | --- | --- | --- | --- | --- |
| AIR-01 | 固定翼/轻型机：`FixedWingDynamics`、`AirFlightDynamics`、`AirCraftAeroSpec/AirPhysicsSpec/AirPhysicsOverride`、升力/阻力/失速/控制面/油门 | 复用/适配 | 领域气动数学保留，按新根刚体质量/位姿/速度/输入驱动；超轻型/TOM6 等全部变体覆盖 | 待迁移 | — | B5 |
| AIR-02 | 直升机：`HelicopterDynamics`、`HelicopterEngine`、旋翼推力/反扭/总距/周期变距/自转/转速响应/过热等 | 复用/适配 | 保留领域数学，输出旋翼转速/动力/音频所需状态；验证悬停/前飞/落地 | 待迁移 | — | B5 |
| AIR-03 | 无人机/FPV：`DroneDynamics`、`AirCraftKind.DRONE/FPV`、自稳/手动姿态模式、`FlightControlScheme` | 复用/适配 | 不同控制模式均接入新根刚体；覆盖 `drone`、`fpv_drone` 与 `air_sheep` 等 | 待迁移 | — | B5 |
| AIR-04 | 飞艇：`AirshipDynamics`、`AirCraftKind.AIRSHIP`、浮力/推进/姿态控制 | 复用/适配 | 覆盖 `air_sheep`、`happiest_ghast`、`kirov` 等；与起落架/地面保护衔接 | 待迁移 | — | B5 |
| AIR-05 | 空中地形/接地模式：`AirTerrainModeController`（旧依赖 `sweepBody`）、起飞/着陆/停放与地面/甲板/水面接触 | 重写适配 | 用新核心原生查询/接触 + 平滑高度场；确认旧 ray/sweep API 替换与停机稳定 | 待迁移 | — | B4/B5 |
| AIR-06 | 空中撞击与伤害：`AirImpactClassifier/Accumulator`、`AirImpactSeverity/Outcome`、`handlesAirImpacts`、坠机/触地/碰撞伤害分支 | 复用数学/适配 | 保留分类阈值/输出，接触数据来自新核心；核对与普通 `CORE-09` 不重复计伤 | 待迁移 | — | B5 |
| AIR-07 | 空中输出：`AirRenderState` 全字段（rotorPhase/rpm/power/gearDeploy/hover/flaps/airbrake/airspeed/aoa/stalling/gearCompressions 等）、HUD/仪表/动画/音频消费 | 重写适配 | 新后端/领域数学输出同语义；确保每类飞行器非空字段与客户端插值正确 | 待迁移 | — | B5 |
| SHIP-01 | 船体浮力与稳性：`ShipTreeRuntime.prepare` 水体采样、`ShipPhysicsSpec/Resolver`、浮力中心/排水量/阻尼/波浪/扶正、`ShipPhysicsSpec.bodyLocalCenter` | 复用/适配 | 保留浮力/流体采样领域逻辑，施加新根刚体；确定船体/甲板/内部承载 | 待迁移 | — | B5 |
| SHIP-02 | 舰船推进与转向：`ShipControlInput`、螺旋桨/舵/倒车/推力曲线/水阻、`Deceleration`/`Cruise` 等输入模式 | 复用/适配 | 复用领域数学，接入新根刚体速度/角速度；验证前进/倒车/转向/静止漂浮 | 待迁移 | — | B5 |
| SHIP-03 | 两栖与进出水：`AmphibiousWaterPhysics`、`AmphibiousWaterInput/Spec/Resolver`、水陆过渡、`VehiclePhysics` 的 amphibious 分支 | 待定 | 与 `WHEEL-09` 联动；决定保留范围/降级行为并在实现前写决定 | 待迁移 | — | B5 |
| SHIP-04 | 舰船专用输出：`ShipTreeRuntime.captureRunningGear` 返回的船体状态（grounded/轮迹/炮塔/甲板方向）、HUD/音效/残骸 | 重写适配 | 根刚体仍输出完整 `VehiclePhysicsRenderState`，船用字段正确、不用字段保持中性 | 待迁移 | — | B5 |

### 3.6 履带（TRACK）

| 编号 | 能力 / 旧锚点 | 初始处置 | 目标归属（待实现） | 状态 | 验证证据 | 初排 |
| --- | --- | --- | --- | --- | --- | --- |
| TRACK-01 | 履带规格编译/准入/质量：`TrackedVehicleDefinitions`、`TrackedVehicleCompiler`、`TrackedSpec`、`TrackedCompiledSpecValidator`、`TrackedPhysicsAdmission`、`TrackedMassAllocator/Properties` | 复用编译/校验；质量适配 | 保留数据校验/几何编译的可用部分；旧 `SuspensionRowSpec/CompiledJointPlan` 等旧求解结构不原样带进新核心；质量分配按简化后刚体集合重做 | 待迁移 | — | B6 |
| TRACK-02 | 行走机构刚体拓扑：旧主动轮/诱导轮/负重轮/张紧轮 `FIXED/PRISMATIC` link、`TrackedArticulationLayout`、`TrackedJointFactory`、`TrackedClosedBelt`、`TrackedConstraintSpec` | 允许降级 | 简化独立轮体/悬挂/导向 + 原生接触；不要求复刻旧每侧全部固定导轮/张紧轮/履带板铰链，但必须保证每侧支撑与接地 | 待迁移 | — | B6 |
| TRACK-03 | 履带悬挂与张紧：`TrackedSuspension/Compiler/Springs`、`TrackedSpec.CompiledSuspension/CompiledTensioner`、`TrackSuspension*` 设置、旧 `PhysicsSuspensionRow/Solver/SideSuspensionInput/SuspensionRowState` | 允许降级 | 原生 prismatic/spring + SBW 简化控制；不重建旧加权/非对称回弹求解；参数去向逐项登记 | 待迁移 | — | B6 |
| TRACK-04 | 驱动、转向与制动：`TrackedContactDrive/Kernel/DriveController`、左右履带速差/原地转向/制动/驻车/传动档位、`TrackYaw*`、`TrackRollingResistance`、旧摩擦组/加权行 | 允许降级 | 标准刚体接触 + 普通力/冲量/电机，优先可驾驶；复现左右转向/前进/倒车/刹停，不追求共享摩擦预算/跨轮峰支撑保真 | 待迁移 | — | B6 |
| TRACK-05 | 局部地形网格/坡道：`TrackedTerrainMeshPlanner`、`TrackedTerrainMeshProxyRuntime`、`TrackedTerrainSurface/Types/Region/Tiles`、`SupportedRampMesh`、`TrackedLocalTerrainController`、`TrackedTerrainCollision`、`Physics.BulletRamps/Physics.Tracked` 旧路径 | 待定 | 最大范围风险：旧离散局部地形/ramp 物理拟态路线要与新核心原生接触 + 平滑高度场对齐；逐项决定复用数学/新接触层/经确认废止，不能静默保留旧网格或静默丢坡道 | 待迁移 | — | B6 |
| TRACK-06 | 履带几何与动画：旧 `TrackedBeltChain`/`TrackedClosedBelt*`/`TrackedRunGeometry`/`ClosedTrackLoopSolver`/`TrackedModelMarkers`/`tracked/belt/**` 与渲染路径；新公共 `physics.geometry`、`physics.belt` 复用 | 待定（复用几何优先） | 包络/节布局/相位/垂度先复用已验证公共层；旧 `TrackedBeltLayout`/`TrackedBeltState` 等逐项标为委托或保留渲染专用；输出 `TrackedRenderState` 的节/轮/履带相位 | 待迁移 | — | B6 |
| TRACK-07 | 履带输出与调试：`TrackedRenderState`、`TrackedSideRenderState`、`WheelRenderState`、`leftTravel/rightTravel/leftForce/rightForce/leftTrackPhase/rightTrackPhase`、`TrackedCollisionDebug`、`trackedDebugTarget/terrainDebugMesh*`、履带音效/扬尘客户端消费 | 重写适配/部分待定 | 新输出必须保留视觉所需字段语义；调试设施按 `CORE-11` 决定保留最小集合 | 待迁移 | — | B6 |
| TRACK-08 | 履带专属炮塔/武器机制：`TrackedVehicleSpec.turretMechanism`、`TurretMechanism`、`ArticulationResolver.barrelRecoil(trackedSpec)`、自动武器/装填或炮塔限制与普通 `GUN-*` 衔接 | 复用/适配 | 每台履带车的炮塔链仍按 GUN 原生实现；确认 `turretMechanism` 数据字段谁消费，未消费的写降级/废止决定 | 待迁移 | — | B6 |

### 3.7 地形、平滑高度场与攀爬（TERRAIN）

| 编号 | 能力 / 旧锚点 | 初始处置 | 目标归属（待实现） | 状态 | 验证证据 | 初排 |
| --- | --- | --- | --- | --- | --- | --- |
| TERRAIN-01 | 世界碰撞/地形查询换核：旧 `ExactTerrainBox`、`TerrainRegionSnapshot*`、`TerrainRevisionToken`、`sweepBody`、`SparkPhysics`、`TrackedTerrainAutoSampler` 的地形读取；新核心 `PhysicsWorld/PhysicsLevel`、`WorldSnapshot`、`PhysicsChunkManager` | 原生重写 | 全部地形读取改新核心快照/查询，保留局部坐标与线程约定；实车核对台阶/半砖/坡道/薄片 | 待迁移 | — | B1/B4 |
| TERRAIN-02 | **平滑高度场消费**：公共 `terrain.climb.LocalHeightField`（三轮平滑/双线性插值/接触公式）与 `TerrainSamples`（碰撞快照→高度函数）；SBW 轮式/履带/起落架实际接触或驱动路径 | 原生重写（必须真实消费） | 不得只把类放进公共层或只做单测。明确 SBW 中由谁构造/更新高度场、在哪个物理步消费、轮/履带/机轮如何读取；无 mesh 地形必须平滑生效 | 待迁移 | — | B4/B6 |
| TERRAIN-03 | 爬坡辅助：公共 `ClimbRange/ClimbWall` 与 SBW 现有 `ground/WallClimb`、`GroundDynamicsControl`、`TrackedContactDrive` 的爬坡/台阶辅助关系 | 待定/适配 | 四类照搬现状已锁定边界；SBW 接入时确定消费位置与降级项，不能仅类名相近就替换或另写一套；不顺手修公共层已锁定边界 | 待迁移 | — | B4/B6 |
| TERRAIN-04 | 地形物理拟态资产：`TrackedTerrainMeshPlanner` 等旧网格/坡道物理、`BulletRamps` 设置、轮式 `WheeledTerrain` 比例坡道、`TrackedTerrainCollision` 私有地形组 | 待定 | 与 `TRACK-05`、`WHEEL-05`、`TERRAIN-02` 统一收敛：明确定义哪些旧拟态删除、哪些几何/采样数学复用、新平滑接触如何落地 | 待迁移 | — | B4/B6 |

## 4. 可复用领域模块（先核对，不随旧运行时一起丢掉）

这些模块主要是 SBW 自有数学/控制/布局/状态逻辑，不是旧 Bullet 多体对象；迁移时优先复用或只换输入输出。它们仍可能引用旧核心类型或旧 `SuspensionRow` DTO，因此状态统一先记 `待核对`，不得以“旧物理文件”为由整目录删除。

| 组 | 基线模块（起点，非穷举） | 处理原则 |
| --- | --- | --- |
| 质量/布局 | `VehicleMassPlan`、`GroundVehicleLayout(s)`、`GroundSuspensionConfig/Resolver`、`HullObbFrame` | 数学可复用；旧质量分配依赖旧刚体集合时按简化拓扑重算并保留闭合校验 |
| 地面动力 | `GroundEngine`、`GroundTransmission`、`GroundTransmissionConfig/Resolver`、`RunningGearSpin`、`GroundRunningSound`、`GroundDynamicsControl`、`WallClimb` | 动力/传动/声效/接地控制算法复用，接口改新根刚体与轮速；旧加权行部分降级 |
| 炮塔火控 | `TurretMechanism`、`TurretServo`、`ArticulationResolver`、`WeaponRecoilFormula`、`VehiclePhysicsSpec` 中的 `ArticulationSpec/BarrelRecoilSpec` | 公式/参数换算复用；关节生命周期与求解交给原生 `New6Dof`；稳像前馈保留并实测 |
| 气动/飞控 | `AirFlightDynamics`、`FixedWingDynamics`、`HelicopterDynamics`、`HelicopterEngine`、`DroneDynamics`、`AirshipDynamics`、`AirTerrainModeController`、`AirImpactClassifier/Accumulator`、`AttitudeIndicators` | 领域算法尽量原样保留；输入换成新根刚体位姿/速度/接触；每类飞行器都实机覆盖 |
| 履带领域数学/几何 | `TrackedBeltChain*`、`TrackedRunGeometry*`、`TrackedClosedBelt*`、`TrackedSuspension*`、`TrackedMassAllocator/Properties`、`TrackedEnvelopeBelt`、`ClosedTrackLoopSolver`、`TrackedTangentGeometry`、`TrackedAssemblyGeometry`、`tracked/belt/**` | 逐模块核对实际生产调用者；几何/包络/节布局优先复用并考虑委托 Spark-Core 公共层；旧求解行/网格物理拟态按 `TRACK-02/05/06` 和 `TERRAIN-04` 明确处置 |
| 输入/快照/甲板 | `VehicleInputTiming`、`VehicleMotionWindow`、`VehicleSnapshotTimeline`、`VehicleSnapshotCadence`、`VehiclePoseGuard`、`DeckMotion`、`VsVehicleBridge`、`VehiclePhysicsMath`、`VehiclePhysicsUnits` | 保留网络延迟/插值/单位换算/甲板语义；Bullet 引用改原生类型，但不要把旧线程/状态机整体复制 |

## 5. 配置字段与输出契约（不能静默忽略）

### 5.1 `VehiclePhysicsSettings` 的 JSON 字段分组

以 `physics/VehiclePhysicsSettings.kt` 为准；**每个 `@SerialName` 键都必须有去向**（新后端读取、纯表现、降级后忽略但用户确认、废止）。旧代码删除后，台账是唯一能解释“这个 JSON 字段为什么没反应”的地方。

| 配置组 | 基线键（完整列表以源文件为准，2026-12-22 共 67 个键） | 关联能力 | 状态 |
| --- | --- | --- | --- |
| 刚体/核心 | `CenterOfMassOffset`、`Gravity`、`Friction`、`Restitution`、`LinearDamping`、`AngularDamping`、`Model`、`FallbackHullSize`、`FallbackHullCenter`、`PreserveEntityAngles` | HULL-01/02/03/04、CORE-01 | 待迁移 |
| 驱动/轮胎 | `DriveScale`、`WheelDrive`、`SteeringScale`、`MaxSteeringTorque`、`AngularVelocityLimit`、`AngularVelocityDamping`、`TireLongitudinalStiffness`、`TireLateralStiffness`、`WheelDriveTorque`、`WheelSteeringAngle`、`WheelSteeringForce`、`WheelMassFraction`、`WheelRollingResistance`、`WheelAcceleration`、`WheelBrakeDeceleration`、`WheelSteerTime` | WHEEL-02/04/05/06 | 待迁移 |
| 轮式悬挂 | `SuspensionEnabled`、`SuspensionTravelUp`、`SuspensionTravelDown`、`SuspensionFrequency`、`SuspensionCompressionDamping`、`SuspensionReboundDamping`、`SuspensionAntiRoll`、`SuspensionMaxForce`、`SuspensionMaxSupportAcceleration`、`SuspensionCompressionVelocityLimit`、`SuspensionSideOffset`、`SuspensionVisualScale`、`SuspensionVisualMaxOffset`、`WheelSuspensionFrequency`、`WheelSuspensionDampingRatio`、`WheelTyreFriction`、`WheelLateralFriction`、`WheelCorneringGripShare`、`SuspensionParts`、`RigidSuspension`、`CanJump`、`Transmission` | WHEEL-03/04/05/06/07、GEAR-01 | 待迁移 |
| 履带参数 | `TrackPhaseScale`、`TrackRollingResistance`、`TrackSupportMassFraction`、`TrackCompressionDampingRatio`、`TrackReboundDampingRatio`、`TrackMaxSuspensionForce`、`TrackMaxYawRate`、`TrackYawResponse`、`TrackYawSmoothing`、`TrackMaxYawAcceleration`、`Tracked`、`BulletRamps` | TRACK-01～08、TERRAIN-04 | 待迁移 |
| 炮塔/后坐 | `ArticulationEnabled`、`ArticulationMassFraction`、`ArticulationServoForce`、`RecoilScale`、`RecoilFactor`、`ExplosionScale` | GUN-04～09、CORE-05 | 待迁移 |
| 空中 | `Air`（→`AirPhysicsSpec/AirPhysicsOverride`） | AIR-01～07、GEAR-01/02 | 待迁移 |

> 注：`SuspensionTravelUp` 等合并写法只为本表简写；逐字段展开时以源文件 `@SerialName` 原名为准。`Physics.Tracked/Air` 内部嵌套定义与 `AirPhysicsSpec`、`TrackedVehicleSpec`、`ShipPhysicsSpec`、`StaticTurretSpec`、`GearStationSpec/SkidSpec` 的每个字段同样按组销项。

### 5.2 关键 Spec 与输出契约锚点

| 类型 | 基线字段/说明 | 关联能力 | 状态 |
| --- | --- | --- | --- |
| `ArticulationSpec` | `pivot/parts/axis/lowerLimit/upperLimit/continuous/maxRateRadPerS/maxAccelRadPerS2/maxTorqueNm/mountPitchRad/mountRollRad` | GUN-01/02/06 | 待迁移 |
| `BarrelRecoilSpec` | `axis/maxStrokeM/stiffnessNPerM/recoilDampingNsPerM/returnDampingNsPerM/preloadN/maxForceN/recoilImpulseNs/recoilBone/turretMassKg/cradleMassKg/recoilMassKg/recoilFactor/useExplicitImpulse` | GUN-03～08 | 待迁移 |
| `WheelStationSpec` / `SideSuspensionSpec` | `index/side/role/center/radius/halfWidth/halfLength/steerable/contactRadius/name/rigidSuspension/suspensionOverride/driven`；侧悬挂 `anchorX/bottomY/centerZ/halfWidth/halfLength/sign` | WHEEL-01～05、GEAR-01 | 待迁移 |
| `RigidState` / `DriveFrame` | 位姿/速度/角速度/接地/帧与序列号；所有控制输入与模式（tracked/air/ship/amphibious/Chair/AI/Remote） | CORE-03/06/07、WHEEL-07、AIR/SHIP/TRACK 输入 | 待迁移 |
| `VehiclePhysicsRenderState` | `physicsFrame/leftTravel/rightTravel/leftForce/rightForce/leftTrackPhase/rightTrackPhase/wheels/grounded/tracked/articulation/air/gear/engineRpm` 及 `interpolate/finite` | CORE-07、GUN-07、WHEEL-08、AIR-07、SHIP-04、TRACK-07 | 待迁移 |
| `ArticulationRenderState` | `turretYawRad/barrelPitchRad/barrelRecoilM/barrelRecoilVelMps/recoilBone/turretBlockedDirection/barrelBlockedDirection` | GUN-07/09/10 | 待迁移 |
| `AirRenderState` | `rotorPhaseRad/rotorRpm/powerDisplay/gearUpCommanded/gearDeploy/hoverEngaged/flap*/airbrakeDeg/airspeedMps/aoaDeg/stalling/gearCompressions` | AIR-07、GEAR-02 | 待迁移 |
| `TrackedRenderState` / `WheelRenderState` | 履带轮位、履带节/相位/包络等渲染状态；轮轴悬挂/转向/自转/接地/可转向 | TRACK-06/07、WHEEL-08 | 待迁移 |

## 6. 每个迁移块的标准动作（防漏执行细则）

### 6.1 开工前（先台账后代码）

1. 选块，把表中该块 `初排` 的行的 `待迁移` 改 `迁移中`；若拆分子项，新增带原 ID 前缀的子 ID。
2. **展开到方法和字段**：不能停在“迁 `VehicleTreeRuntime`”。列出该块每个旧运行时/控制器的公开与关键私有入口、每个 `@SerialName`/Spec 字段、每个输出字段、每个对应车型。
3. **搜全部调用者**：旧物理方法不只在 `physics/`；用类型名与方法名在 `src/main` 全仓搜索，外部渲染/网络/命令/事件都要归档。
4. 固定本块的正向、反向与降级验收场景（例：有炮塔/无炮塔、有后坐/无后坐、静止/受冲量、有乘员/无人、客户端/服务端、卸载重进）。

### 6.2 实现中（旧路径与临时禁用）

- 新路径直接使用原生 API；需要重复样板时先在 SBW 内部抽小助手，不预设大框架，不回填 Spark-Core 公共 `physics.joint`。
- 旧实现由迁移分支/git 基线保留；当前树不为“能编译”保留假实现或默认值。尚未迁移的车系明确不可用/装配失败并登记，不得静默回退旧路径或原版移动造成双物理。
- 临时占位统一标 `MIGRATION-TODO(<ID>)`，只能在对应 ID 的块内存在；块结束清零或改写为用户确认的废止行。
- 改的是简化路线时，以真实载具底线验收为准，不偷偷复刻旧加权行，也不因“能编译”漏掉输入/输出字段。

### 6.3 完成前（证据与删旧）

1. 测试与实机结果写回每行证据；不能只写“已验证”。
2. 删除该块旧路径/旧 import；确认未迁移车系不会误入旧代码。
3. 同步更新受影响车型矩阵（附录 B）、配置字段去向、外部调用点。
4. 评审检查：**每个删除的旧行为有迁移/降级/废止去向；每个新增降级有用户确认；无未登记的 `MIGRATION-TODO`**。

## 7. 防漏门禁（建议每块结束与 B7 收尾执行）

### G1 依赖与类路径

- SBW 编译/运行 classpath 的 `spark_core` 只有 `1.20.1-2.0.0`（或迁移后统一版本）；旧 `libs/maven` 的 `1.20.1-1.4.8` 不得在新路径可达。旧基线对照放独立 worktree/分支，用旧依赖单独跑。
- 检查示例：`./gradlew dependencies --configuration compileClasspath`（或 `runtimeClasspath`）中 `cn.solarmoon:spark_core` 唯一且版本正确；最终打包 jar 内不包含旧 `physics/articulation` 类。

### G2 源码静态门禁

收尾时 `src/main` 中旧核心 API 的直接引用应为 0（若确需保留同名 SBW 内部类，必须列入本台账“豁免/改名”表，不能默认放过）。起点搜索式（PowerShell/Git Bash 均可按项目实际 `rg` 使用）：

```text
rg -n 'cn\.solarmoon\.spark_core\.physics\.articulation|MultiBody(Definition|Attachment|InitialState|Queries|Space|Collider)|PhysicsJoints|PhysicsSuspension(Row|Solver)|SideSuspensionInput|SuspensionRow(Spec|State)|TrackRun(LinkShape|LinkSpec|Spec)|SparkPhysics|VehicleControlMode|SkipDefaultPawn|ExactTerrainBox|TerrainRegionSnapshot|TerrainRevisionToken|SubstepStamp|PhysicsStepProgress|PhysicsLevelNotRunningException|query\.sweepBody' src/main
```

- 迁移中命中只允许位于“尚未开始的块”且与本台账对应；B7 前全部归零或登记豁免。
- `MIGRATION-TODO(` 搜索结果只能在当前进行块中存在；收尾为零。
- `src/main` 中旧 `VehiclePhysicsSpec` 字段若已不再读取，必须有 `CFG-*` 台账决定，不能留成无人读的序列化字段。

### G3 自动测试与真实游戏证据

- 自动测试优先覆盖可判定逻辑：质量/惯量闭合、方向符号与轴映射、控制输出、快照插值、生命周期清理、旧纯数学回归（现有 `DeckMotionTest`、`RunningGearSpinTest`、`WallClimbTest`、`WheelDriveTest` 等）。
- 真实游戏验收必须覆盖：真实 SBW 载具生成/落地或漂浮/驾驶或瞄准开火/客户端表现/卸载或重启。不能以独立玩具模组或只测 Bullet 基础行为代替；MM 已验证的底层不重复刷存在感。
- 每块至少：主路径正向场景、失败/边界场景、降级后底线、对应旧基线对照（可并排跑旧版本，记录功能差异而非要求数值一致）。
- 强烈建议对关键入口打仅开发构建可见的调用计数/诊断（开火进后坐、瞄准进伺服、接触进伤害、客户端接快照、关闭清理）；实机后确认每条预期分支真的执行，防“编译/启动通过但某功能从未调用”。

### G4 车型与配置覆盖

- 附录 B 每个内置车型的 `状态` 必须在对应块结束前保持更新；同一块涉及的全部车型都要点名验收，不能只测一辆。
- 重跑初始化脚本/命令核对内置 `vehicles/*.json` 数量与新增车型；第三方通过 `VehiclePhysicsRegistry`/`RegisterVehiclePhysicsEvent` 接入的模型由 `CORE-01` 的扩展测试覆盖，不能因不在 43 个内置定义中就忽略。
- 对照旧基线 `git show 01e805f1ca:<file>` 检查是否有被遗漏的旧设置字段/输入模式/输出字段；新增字段补进 §5 与对应能力表。

### G5 收尾（B7）退出条件

- 所有 CORE/HULL/GUN/WHEEL/AIR/SHIP/TRACK/GEAR/TERRAIN 行非 `待迁移/迁移中/阻塞`；所有 `待定` 收敛；所有 `允许降级/废止` 有用户确认与验收结果。
- `MIGRATION-TODO` 为 0；旧依赖/旧 API/旧 jar 不在新路径；旧目录清理与最终 jar 验证完成。
- 全车型矩阵通过真实游戏验收或明确经确认停止支持；存读档、重连、销毁重建、专用服务器/客户端同步回归有记录。
- Spark-Core `geometry`/`belt`/`terrain.climb` 的消费证据（尤其平滑高度场真实影响轮/履带/机轮接地）已填，不以“公共层测试绿”代替 SBW 接入完成。

## 附录 A　基线中直接引用已移除 Spark 符号的物理文件（39 个）

> 统计自 `01e805f1ca` 工作树 `src/main/kotlin/com/atsuishio/superbwarfare/physics/**`，按文件路径排序。这里的“旧符号”= 当前新核心源码中不存在/需替换的导入；不代表文件内所有逻辑都要丢弃。文件状态默认 `待迁移`，具体能力见 §3 对应 ID。

| 文件（相对 `physics/`） | 旧 Spark 符号（导入层面） | 关联台账起点 |
| --- | --- | --- |
| `VehicleBody.kt` | `PhysicsSuspensionSolver`、`SideSuspensionInput`、`VehicleControlMode`、`PhysicsLevelNotRunningException`、`sweepBody`、`TerrainRegionSnapshotResult` | CORE-01/02/04/06/07/08、HULL、WHEEL、GUN |
| `VehiclePhysics.kt` | `SparkPhysics`、`VehicleControlMode` | CORE-01/03/06/07/08/09、WHEEL-07、TERRAIN |
| `VehicleSnapshotTimeline.kt` | `PhysicsStepProgress` | CORE-07/08 |
| `VehicleTreeRuntime.kt` | `MultiBodyQueries` | CORE-04/06、全运行时接口 |
| `VsVehicleBridge.kt` | `SparkPhysics` | CORE-12 |
| `GroundDynamicsControl.kt` | `MultiBodyAttachment` | HULL-06、WHEEL-03 |
| `air/AirImpactAccumulator.kt` | `ContactSnapshot` | CORE-09、AIR-06 |
| `air/AirTerrainModeController.kt` | `sweepBody` | AIR-05、TERRAIN-01 |
| `air/AirVehicleTreeRuntime.kt` | `MultiBodyAttachment/Definition/InitialState/Queries`、`Rotation3d`、`Vector3d`、`BodyRuntime` | CORE、AIR-01～07、GUN、GEAR |
| `air/LandingGearAssembly.kt` | `MultiBodyAttachment/Definition/Queries`、`Rotation3d`、`Vector3d`、`BodyRuntime` | GEAR-01/02、AIR-05 |
| `tracked/AnimatedBeltRuntime.kt` | `MultiBodyAttachment/Definition/InitialState/Queries`、`Rotation3d`、`Vector3d`、`BodyRuntime`、`SubstepStamp` | CORE、TRACK-01～08、GUN、TERRAIN |
| `tracked/GunMountAssembly.kt` | `MultiBodyDefinition`、`Rotation3d`、`Vector3d` | GUN-01～07/11 |
| `tracked/TrackedArticulationLayout.kt` | `MultiBodyAttachment/Definition/Queries`、`Rotation3d`、`Vector3d` | TRACK-02 |
| `tracked/TrackedClosedBelt.kt` | `PhysicsJoints` | TRACK-02/06 |
| `tracked/TrackedCollisionDebug.kt` | `MultiBodyQueries` | CORE-11、TRACK-07 |
| `tracked/TrackedCompiledSpecValidator.kt` | `TrackRunLinkShape`、`TrackRunSpec` | TRACK-01 |
| `tracked/TrackedContactDrive.kt` | `Vector3d` | TRACK-04、TERRAIN-03 |
| `tracked/TrackedContactKernel.kt` | `SubstepStamp` | TRACK-04 |
| `tracked/TrackedJointFactory.kt` | `PhysicsJoints` | TRACK-02 |
| `tracked/TrackedLocalTerrainController.kt` | `SubstepStamp`、`TerrainRegionSnapshotResult` | TRACK-05、TERRAIN-01/04 |
| `tracked/TrackedRunSpecs.kt` | `TrackRunLinkShape`、`TrackRunLinkSpec`、`TrackRunSpec` | TRACK-01/02 |
| `tracked/TrackedSpec.kt` | `SuspensionRowSpec` | TRACK-01/03 |
| `tracked/TrackedSuspension.kt` | `PhysicsSuspensionRow`、`SuspensionRowSpec` | TRACK-03 |
| `tracked/TrackedSuspensionSprings.kt` | `PhysicsSuspensionRow`、`SuspensionRowSpec`、`SuspensionRowState`、`PhysicsJoints` | TRACK-03 |
| `tracked/TrackedTerrainAutoSampler.kt` | `TerrainRegionSnapshot` | TERRAIN-01/04、TRACK-05 |
| `tracked/TrackedTerrainMeshPlanner.kt` | `TerrainRevisionToken` | TRACK-05、TERRAIN-04 |
| `tracked/TrackedTerrainMeshProxyRuntime.kt` | `TerrainRevisionToken` | TRACK-05 |
| `tracked/TrackedTerrainSampler.kt` | `TerrainRegionSnapshot` | TERRAIN-01 |
| `tracked/TrackedTerrainTypes.kt` | `TerrainRevisionToken` | TRACK-05、TERRAIN-04 |
| `tracked/TrackedTreeRuntime.kt` | `MultiBodyQueries` | CORE-04、TRACK 接口 |
| `tracked/TrackedVehicleCompiler.kt` | `SuspensionRowSpec` | TRACK-01/03 |
| `tracked/TreeImpulses.kt` | `MultiBodyAttachment/Queries`、`Vector3d` | CORE-05、GUN-08 |
| `tracked/TurretArticulationController.kt` | `MultiBodyAttachment/Queries`、`Vector3d` | GUN-06/09/10 |
| `tracked/belt/BeltPathTraction.kt` | `MultiBodyQueries`、`Vector3d` | TRACK-04/06、WHEEL-05 |
| `tracked/belt/BeltTerrainProbe.kt` | `ExactTerrainBox` | TERRAIN-01/02、TRACK-05 |
| `tracked/TrackedBoxTerrainCorners.kt` | `ExactTerrainBox` | TERRAIN-01/02、TRACK-05 |
| `turret/StaticTurretTreeRuntime.kt` | `MultiBodyDefinition/InitialState/Queries`、`Rotation3d`、`Vector3d`、`BodyRuntime` | CORE、HULL、GUN、WHEEL-09、TERRAIN |
| `water/ShipTreeRuntime.kt` | `MultiBodyDefinition/InitialState/Queries`、`Rotation3d`、`Vector3d`、`BodyRuntime` | CORE、SHIP-01～04、GUN、AIR（共用辅助）、WHEEL-09 |
| `wheeled/WheeledTreeRuntime.kt` | `MultiBodyAttachment/Definition/InitialState/Queries`、`Rotation3d`、`Vector3d`、`BodyRuntime` | CORE、WHEEL-01～08、GUN、TERRAIN |

另有 3 个只导入新核心保留符号的文件：`DeckMotion.kt`、`tracked/TrackedEnvelopeCollision.kt`、`tracked/TrackedTerrainCollision.kt`。**M0 实测更正：** 它们在 2.0.0 下都引用了保留符号中已删除/改签名的成员（如 `CollisionGroups.CHASSIS`、`collideWithOwnerGroups`、`NeedsCollisionEvent.bodyA/bodyB`），同样编译失败；基线实际为 **42** 个 `physics/` 文件报错，加外部 `VehicleEntity.kt`、`TurretWreckEntity.kt` 共 44 个。M0 已删除 `TrackedEnvelopeCollision`/`TrackedTerrainCollision`，把 `DeckMotion` 裁成纯速度场/grip 数学。

## 附录 B　内置车型覆盖矩阵（43 个，初始推导）

> **口径：** 从 `src/main/resources/data/superbwarfare/sbw/vehicles/*.json` 的 `EngineType`、`Physics.Model`、`Physics.Air/Tracked`、炮塔/轮组数量及 `VehiclePhysicsRegistry` 推导规则静态得出，供覆盖点名；**尚未逐个进游戏验证**。运行时还受 `allowsPhysics`、准入谓词、质量计划、`articulationEnabled`、TLC/地形资格等影响；实际路径若有出入，以复核后的新记录为准。所有行初始状态 `待迁移`，目标列写初排块族，具体行为见对应能力表。
>
> **2026-12-22 M0 状态：** 下列 43 行全部改为 `已停用（M0）`——旧运行时已删，所有车型均无可用物理；服务端用真实实体 `hpj_11`（固定炮台）、`turret_wreck`（炮塔残骸）、`mk_42`（另一固定炮台）验证了生成即被拒绝并移除，不代表逐车型完成验收。新增或改动车型仍须按 §6 的块验收逐个销项。

| 载具 ID | 基线 EngineType / 原始特征 | 基线预期旧路径 | 主要能力组 / 目标块 | 状态 |
| --- | --- | --- | --- | --- |
| `bmp_2` | Track；Tracked+BulletRamps+Transmission；Turret 8/Wheel 16 | `AnimatedBeltRuntime` | TRACK + GUN + TERRAIN / B6 | 已停用（M0） |
| `bradley` | Track；同上；Turret 3/Wheel 16 | `AnimatedBeltRuntime` | TRACK + GUN + TERRAIN / B6 | 已停用（M0） |
| `m_1a_2` | Track；同上；Turret 3/Wheel 18 | `AnimatedBeltRuntime` | TRACK + GUN + TERRAIN / B6 | 已停用（M0） |
| `plz_05` | Track；同上；Turret 2/Wheel 16 | `AnimatedBeltRuntime` | TRACK + GUN + TERRAIN / B6 | 已停用（M0） |
| `prism_tank` | Track；同上；Turret 1/Wheel 14 | `AnimatedBeltRuntime` | TRACK + GUN + TERRAIN / B6 | 已停用（M0） |
| `t_90a` | Track；同上；Turret 2/Wheel 16 | `AnimatedBeltRuntime` | TRACK + GUN + TERRAIN / B6 | 已停用（M0） |
| `yx_100` | Track；同上；Turret 4/Wheel 18 | `AnimatedBeltRuntime` | TRACK + GUN + TERRAIN / B6 | 已停用（M0） |
| `ztz_99a` | Track；同上；Turret 2/Wheel 16 | `AnimatedBeltRuntime` | TRACK + GUN + TERRAIN / B6 | 已停用（M0） |
| `a_10a` | Airplane；Physics.Air；Turret 1/Wheel 3 | `AirVehicleTreeRuntime` | AIR + GEAR + GUN / B5 | 已停用（M0） |
| `ac_130h` | Airplane；Physics.Air；Turret 4/Wheel 6 | `AirVehicleTreeRuntime` | AIR + GEAR + GUN / B5 | 已停用（M0） |
| `ju_87` | Airplane；Physics.Air；Turret 1/Wheel 3 | `AirVehicleTreeRuntime` | AIR + GEAR + GUN / B5 | 已停用（M0） |
| `kv_16` | Airplane；Physics.Air；Turret 0/Wheel 4 | `AirVehicleTreeRuntime` | AIR + GEAR / B5 | 已停用（M0） |
| `tom_6` | EngineType Tom6；Physics.Air；Turret 0/Wheel 4 | `AirVehicleTreeRuntime` | AIR（超轻型固定翼）+ GEAR / B5 | 已停用（M0） |
| `ah_6` | Helicopter；Physics.Air；Turret 0/Wheel 6 | `AirVehicleTreeRuntime` | AIR + GEAR / B5 | 已停用（M0） |
| `mi_28` | Helicopter；Physics.Air；Turret 1/Wheel 0 | `AirVehicleTreeRuntime` | AIR + GEAR + GUN / B5 | 已停用（M0） |
| `drone` | RC；EngineType Drone；Turret 1/Wheel 0 | `AirVehicleTreeRuntime` | AIR-03 + GUN / B5 | 已停用（M0） |
| `fpv_drone` | RC；EngineType FpvDrone；Turret 0/Wheel 0 | `AirVehicleTreeRuntime` | AIR-03 / B5 | 已停用（M0） |
| `air_sheep` | AirShip；Turret 0/Wheel 0 | `AirVehicleTreeRuntime` | AIR-04（飞艇）/ B5 | 已停用（M0） |
| `happiest_ghast` | AirShip；Turret 2/Wheel 0 | `AirVehicleTreeRuntime` | AIR-04 + GUN / B5 | 已停用（M0） |
| `kirov` | AirShip；Turret 0/Wheel 0 | `AirVehicleTreeRuntime` | AIR-04 / B5 | 已停用（M0） |
| `speedboat` | Boat；EngineType Ship；Turret 1/Wheel 0 | `ShipTreeRuntime` | SHIP-01/02/04 + GUN / B5 | 已停用（M0） |
| `tiny_speedboat` | Boat；EngineType Ship；Turret 0/Wheel 0 | `ShipTreeRuntime` | SHIP-01/02/04 / B5 | 已停用（M0） |
| `fh_77bw` | Type Tank；EngineType Wheel；Turret 2/Wheel 0；含 Transmission | 推导为 `WHEEL_JOINT`，实际由准入/布局决定是否走 `WheeledTreeRuntime` 或旧普通刚体 | WHEEL + GUN / B4（须单独实机核对牵引/驻锄/炮塔机制） | 已停用（M0） |
| `lav_150` | Wheel；Turret 1/Wheel 0；Transmission | `WheeledTreeRuntime`（满足准入时） | WHEEL + GUN / B4 | 已停用（M0） |
| `lav_25` | Wheel；Turret 1/Wheel 0；Transmission | 同上 | WHEEL + GUN / B4 | 已停用（M0） |
| `lav_ad` | AA/Wheel；Turret 1/Wheel 0；Transmission | 同上 | WHEEL + GUN / B4 | 已停用（M0） |
| `sodayo_pick_up` | Car/Wheel；Turret 0；Transmission | 同上 | WHEEL / B4 | 已停用（M0） |
| `sodayo_pick_up_hmg` | Car/Wheel；Turret 1；Transmission | 同上 | WHEEL + GUN / B4 | 已停用（M0） |
| `sodayo_pick_up_rocket` | Car/Wheel；Turret 1；Transmission | 同上 | WHEEL + GUN / B4 | 已停用（M0） |
| `sodayo_pick_up_tow` | Car/Wheel；Turret 1；Transmission | 同上 | WHEEL + GUN / B4 | 已停用（M0） |
| `truck` | Car/Wheel；Turret 0/Wheel 0；Transmission | 同上 | WHEEL / B4 | 已停用（M0） |
| `vehicle_assembling_table` | EngineType 缺省；`Physics.Model=Wheeled`、`RigidSuspension`、`CanJump`、Wheel 4 | `WheeledTreeRuntime`（满足准入时），或旧普通刚体 | WHEEL（刚性悬挂/跳车）+ HULL / B4 | 已停用（M0） |
| `wheel_chair` | WheelChair；`Physics.Model=Wheeled`、`RigidSuspension`、`Transmission`；Wheel 4 | `WheeledTreeRuntime`（满足准入时） | WHEEL-07/08 + HULL / B4 | 已停用（M0） |
| `annihilator` | Artillery/Fixed；FallbackHull*；Turret 1/Wheel 0 | `StaticTurretTreeRuntime`（基线多体空间可用时） | HULL + GUN / B1/B2 | 已停用（M0） |
| `bl_132` | Artillery/Fixed；Turret 1/Wheel 0 | `StaticTurretTreeRuntime` | HULL + GUN / B1/B2 | 已停用（M0） |
| `hpj_11` | Defense/Fixed；Turret 1/Wheel 0 | `StaticTurretTreeRuntime` | HULL + GUN / B1/B2 | 已停用（M0） |
| `laser_tower` | Defense/Fixed；Turret 1/Wheel 0 | `StaticTurretTreeRuntime` | HULL + GUN / B1/B2 | 已停用（M0） |
| `mk_42` | Artillery/Fixed；Turret 1/Wheel 0 | `StaticTurretTreeRuntime` | HULL + GUN / B1/B2 | 已停用（M0） |
| `mle_1934` | Artillery/Fixed；Turret 1/Wheel 0 | `StaticTurretTreeRuntime` | HULL + GUN / B1/B2 | 已停用（M0） |
| `mortar` | Artillery/Fixed；Turret 1/Wheel 0 | `StaticTurretTreeRuntime`（迫击炮特殊底座/驻锄接触） | HULL + GUN（可能无后坐滑台）/ B1/B2 | 已停用（M0） |
| `tow` | Defense/Fixed；Turret 1/Wheel 0 | `StaticTurretTreeRuntime`（牵引/部署语义核对） | HULL + GUN、`PreserveEntityAngles` / B1/B2 | 已停用（M0） |
| `waveforce_tower` | Defense/Fixed；Turret 1/Wheel 0 | `StaticTurretTreeRuntime` | HULL + GUN / B1/B2 | 已停用（M0） |
| `type_63` | JSON 无 EngineType；Type Artillery；Turret 1/Wheel 0 | 由缺省/推导规则决定（待运行时核对，候选静态炮台/旧刚体） | HULL + GUN；先确认基线路径 / B1/B2 | 已停用（M0） |

> 说明：`air_sheep` 的 `EngineType=AirShip` 在 `VehiclePhysicsRegistry` 中映射为飞艇类，不应因为名字带 sheep 或没有 `Physics.Air` 字段就漏出矩阵；`mortar`、`tow`、`type_63`、`fh_77bw` 等特殊/命名与物理类不一致的车型必须在对应块逐一实机核对，静态推导只作起点。

## 附录 C　变更记录

| 日期 | 变更 | 说明 |
| --- | --- | --- |
| 2026-12-22 | 建立初始基线台账 | 仅从 `01e805f1ca` 静态盘点上表；未改 SBW 运行逻辑，未将任何能力标为已完成。`.gitignore` 由整目录忽略 `/docs/` 改为 `/docs/*` 并显式放行本台账，使迁移文档可随代码受版本控制；`docs/changelog/` 等既有文件状态不变 |
| 2026-12-22 | **B1-M0 检查点**：依赖切到 `spark_core:1.20.1-2.0.0`，删旧 `1.4.8` 包/旧运行时 31 文件，换显式不可用门面与统一拒绝门；新增 §0/附录 D、CORE/HULL 状态与证据、43 车型矩阵改 `已停用（M0）` | 仅完成编译/启动/明确拒绝；B1 真实固定炮台根刚体与后续物理能力**未完成**，不得把 M0 当最终交付 |

## 附录 D　M0 删除与裁剪清单（2026-12-22）

> 基线：`01e805f1ca`。以下删除只从当前迁移树移除，旧实现可由该基线恢复/对照；去向与未完成能力见 §0.2 及各能力行。删除不等于对应能力已验证。

**整文件删除（31 个 `.kt`，相对 `src/main/kotlin/com/atsuishio/superbwarfare/`）：**

- 核心/外部桥：`physics/VehicleTreeRuntime.kt`、`physics/VsVehicleBridge.kt`
- 空中/舰船/炮台：`physics/air/AirImpactAccumulator.kt`、`physics/air/AirTerrainModeController.kt`、`physics/air/AirVehicleTreeRuntime.kt`、`physics/air/LandingGearAssembly.kt`、`physics/water/ShipTreeRuntime.kt`、`physics/turret/StaticTurretTreeRuntime.kt`
- 轮式：`physics/wheeled/WheeledTreeRuntime.kt`（`ContactSum` 已抽出）；删除 `physics/wheeled/WheeledKinematics.kt` 的运行时常量依赖后文件保留（纯几何/静力学仍被 `GroundVehicleLayout` 使用）
- 履带旧运行时/求解/地形/调试：`physics/tracked/AnimatedBeltRuntime.kt`、`physics/tracked/GunMountAssembly.kt`、`physics/tracked/TrackedArticulationLayout.kt`、`physics/tracked/TrackedBoxTerrainCorners.kt`、`physics/tracked/TrackedCompiledSpecValidator.kt`、`physics/tracked/TrackedContactDrive.kt`、`physics/tracked/TrackedContactKernel.kt`、`physics/tracked/TrackedEnvelopeCollision.kt`、`physics/tracked/TrackedJointFactory.kt`、`physics/tracked/TrackedLocalTerrainController.kt`、`physics/tracked/TrackedRunSpecs.kt`、`physics/tracked/TrackedSuspensionSprings.kt`、`physics/tracked/TrackedTerrainAutoSampler.kt`、`physics/tracked/TrackedTerrainCollision.kt`、`physics/tracked/TrackedTerrainMeshProxyRuntime.kt`、`physics/tracked/TrackedTerrainSampler.kt`、`physics/tracked/TrackedTreeRuntime.kt`、`physics/tracked/TrackedVehicleCompiler.kt`、`physics/tracked/TreeImpulses.kt`、`physics/tracked/TurretArticulationController.kt`、`physics/tracked/belt/BeltPathTraction.kt`、`physics/tracked/belt/BeltSurfaceContacts.kt`

**保留但裁剪旧 API/运行时接缝：**

- `physics/VehiclePhysics.kt`、`physics/VehicleBody.kt`：整文件重写为 M0 门面/DTO 壳（见 §0.2）。
- `physics/DeckMotion.kt`：删 Spark 接触 hook/`sample`/`prepareContact`，保留纯 `velocityAt`/`grip`；`DeckMotionTest` 通过。
- `physics/GroundDynamicsControl.kt`：删 `updateAsymmetricSuspensionRow` 旧行写入，保留坡顶卸载/耗散纯数学。
- `physics/VehicleSnapshotTimeline.kt`：删 `SnapshotPublishPolicy` 与旧缓冲实现，保留 `VehicleSnapshot` 数据/插值。
- `physics/tracked/TrackedClosedBelt.kt`：保留 `CompiledClosedBelt*`/纯编译器，删 `TrackedTensionerSpring`/`TrackedClosedBeltDrive` 的 `PhysicsJoints/New6Dof` 代码。
- `physics/tracked/TrackedCollisionDebug.kt`：删 `captureTreeSnapshot` 旧多体采集，保留 wire DTO/纯绘图 helper。
- `physics/tracked/TrackedSuspension.kt` / `TrackedSpec.kt`：删旧 `SuspensionRowSpec`/`PhysicsSuspensionRow` 行适配与 droop 检查引用，保留纯静态审计/编译数据类型；`CompiledWheelMount.springRow` 改引 SBW `CompiledSuspension`。
- `physics/tracked/TrackedTerrainTypes.kt` / `TrackedTerrainMeshPlanner.kt`：旧 `TerrainRevisionToken` 换本地 `TrackedTerrainRevisionToken(hash)`；仅保留网格规划纯几何。
- `physics/tracked/TrackedTerrainSurface.kt`：内联原 `MESH_MARGIN=0.0001f`，去掉已删 proxy 的常量依赖。
- `physics/tracked/belt/BeltTerrainProbe.kt`：删依赖 `ExactTerrainBox` 的 `probeBoxes`/`collectSlabVertices`，保留 `probeSurface`/`fromWorldPoints` 纯计算。
- `physics/tracked/TrackedVehicleDefinitions.kt`：删旧编译/结果类型与 `load`，保留定义解码、`loadDefinition`、路径/资源读取与空 `invalidate`；`VehiclePhysicsApi.invalidateCaches` 仍可调用。
- `physics/tracked/TrackedTerrainDebugService.kt`：重写为明确不可用状态面（不订阅、不发调试包）；`TrackedCollisionDebugMessage`/`TrackedTerrainDebugMeshMessage` 与渲染器保留编译以维持注册契约。
- `physics/tracked/AnimatedBeltRuntime` 等旧文件中的跨模块 KDoc 引用不作为可调用路径；保留的纯几何模块（`ClosedTrackLoopSolver`、`TrackedBeltChain*`、`TrackedEnvelopeBelt`、`belt/BeltLoop`、`TrackedDefinitions` 等）未接入运行时，尚待 B4/B6 复核/重写。

**外部接入改动：**

- `Mod.kt`：移除 `TrackedTerrainAutoSampler` 注册及旧 `TrackedTerrainCollision` 引用。
- `VehicleEntity.kt` / `TurretWreckEntity.kt`：删旧标记与 `PhysicsVehicle`/`SkipDefaultPawn` 导入；改 `tick()` 统一拒绝门；移除 `baseTick` 旧 `VehiclePhysics.begin`；不再调用旧运行时。旧逻辑分支仍在源码中仅为控制编译面，M0 实体的任何 tick 都不会到达它们。
- `GeoVehicleRenderer.kt`：删除依赖已删 `TrackedVehicleDefinitions.load/Result.Loaded` 的旧隐藏骨读取块；正常模型/渲染/轮/足迹路径保留。
- `ContainerBlockItem.kt`：直接投放容器前检查 `VehiclePhysics.isAvailable()`，不可用时不创建实体、不消耗物品并 actionbar 提示。
- `VehicleMovementMessage.kt` / `MouseMoveMessage.kt`：无支持时忽略输入，不调用旧 `applyMovementInput`/`mouseInput`。
- `SbwTestCommand.kt`：不再查询旧 `VehiclePhysics.trackedDebugTarget`；调试状态由 `TrackedTerrainDebugService` 返回不可用。
- `VectorTool.kt`：移除未使用旧 `VehiclePhysics` 导入。
- `DeckMotionTest.kt`：`ContactSum` 导入迁到新纯文件；断言未改。
- `build.gradle.kts`：去旧仓库，固定目标依赖，并新增 `-PdevRunDir`/`-PdevClientArgs` 隔离实机运行目录与参数（默认行为不变）。
- `gradle.properties`：`spark_core_version=1.20.1-2.0.0`。
- 语言文件 `en_us.json`/`zh_cn.json`：新增 `message.superbwarfare.vehicle_physics_unavailable`。
