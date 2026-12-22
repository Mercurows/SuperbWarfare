# SBW 物理迁移台账与防漏清单

> **状态：** **全部 10 款内置固定炮台/防空塔/牵引炮已接入服务端原生物理装配**（2026-12-22，见 §0.0.4）：`superbwarfare:mk_42` 保持四刚体三关节（偏航 `New6Dof` + 俯仰 `New6Dof` + 独立后坐 `SliderJoint`），**客户端已由用户人工验证炮塔可用**；其余 9 款固定炮台（`bl_132`、`mle_1934`、`hpj_11`、`laser_tower`、`annihilator`、`waveforce_tower`、`tow`、`mortar`、`type_63`）已按三刚体两关节（`hull→turret→barrel`，保留原多管/开火动画、后坐冲量直施炮管刚体）泛化接入，自动瞄准/间瞄/迫击炮转向/63 式手轮均已走原生伺服，并在超平坦专用服逐一完成挂接、休眠、伺服转向与摘除验证。轮式、履带、空中、舰船、残骸与附属车型仍明确拒绝；伺服前馈稳定（B3）、平滑高度场消费（B4）尚未开始。B1-Mk42 历史检查点见 §0.0～§0.0.2，上游合并见 §0.0.3，M0 见 §0.1～§0.3。
>
> **上游合并与 mesh 地形退场（2026-12-22，见 §0.0.3）：** 已合并 `origin/superbwarfare@4aa1212831`，并继续吸收后续 `origin/superbwarfare@5af461af7a`。冲突按保留 Spark Core 2.0.0 本地物理实现、淘汰旧局部 mesh 地形解决；上游 `WheelTerrainRecovery`、`WheelRampSelection`、`HullPath` 及对旧履带/轮式运行时的补丁未带入，剩余的 mesh 规划/三角面/调试协议与旧坡道配置一并移除。今后地形只走 Spark 2.0 的原生接触/高度场路线，不保留旧网格物理拟态。
>
> **迁移基线：** SBW `superbwarfare` 分支提交 `01e805f1ca`（2026-12-21，迁移前使用旧内嵌 `spark_core:1.20.1-1.4.8`）；当前分支先以 `引入 Spark Core 2.0.0` 清退旧运行时并建立显式拒绝门，再在此基础上提交 Mk42 原生根刚体接入。依赖仍为 `1.20.1-2.0.0`，旧运行时仍为零，不恢复任何旧物理或原版移动回退。
>
> **构建与验证约定（自本次起）：**
>
> - **离线优先：** 编译、单测、打包及运行验证优先追加 `--offline`，例如 `gradle compileKotlin --offline`、`gradle test --offline`、`gradle jar --offline`，直接使用本机 Gradle 与依赖缓存，避免联网解析依赖拖慢操作。只有缓存缺少所需依赖或明确需要刷新依赖版本时，才临时去掉 `--offline` 在线执行一次。
> - **仅文档、注释或 KDoc 变化：** 不运行编译、单测或打包；检查差异、空白与残留标识即可。后续同类纯文字修正不要求重建已有验证产物。
> - **代码、资源或构建配置变化：** 至少运行相关编译或测试；本项目测试量小，默认运行 `gradle test --offline`，同时覆盖主代码与测试代码编译。纯注释删除/改写且不改任何可编译结构时按上一条处理。
> - **何时需要验证打包：** 只有变更可能影响打包产物（增删改类或包名、资源、Mixin 清单、Gradle 配置、依赖或内嵌库），或用户明确要求确认 jar 可构建、交付可运行产物时，才运行 `gradle jar --offline`。jar 只用于验证能构建，不作为每次小改动的例行产物，也不代表已发布；若其后的提交只改文档或注释，已有验证产物仍对应同一份运行时代码。
> - **已测离线入口：** 2026-12-22 实测 `gradle compileKotlin compileTestKotlin --offline --console=plain`、`gradle test --console=plain --offline`、`gradle jar --console=plain --offline` 均成功，可直接命中本机缓存。
>
> **物理标定数据来源约定（交接给仓库所有者）：**
>
> - **优先复用现有 JSON 数据：** 载具、炮塔或模型已有字段能表达的，运行时直接读取，不在代码中复制同一常量，也不为同一语义另造字段。例如整车质量读取载具 `Mass`（吨换算为千克），偏航/俯仰最大角速度读取 `Turrets[].TurnSpeed`，角度限位读取 `Turrets[].TurretYawRange` / `BarrelPitchRange`，几何与枢轴沿用已有炮塔骨骼和绑定碰撞盒。
> - **暂缺属性先硬编码：** 现有 JSON 尚无对应字段的物理标定（如摩擦/阻尼/休眠/CCD、质量拆分、原生伺服最大力矩、绑定骨骼角色与 Mk42 准入）先在实现内集中硬编码并标明为临时标定；不擅自新增或猜测数据字段、格式及默认值，方便仓库所有者决定后续如何接入数据驱动及兼容策略。
>
> **目标核心：** Spark-Core `1.20.1-2.0.0`（1.20.1 Forge，Maven Local 已覆盖发布；公共层只有 `physics.geometry`、`physics.belt`、`physics.terrain.climb`，关节不设 Spark-Core 公共封装，SBW 直接用原生 `PhysicsWorld`/`PhysicsRigidBody`/`New6Dof`/`SliderJoint`）。
>
> **配套设计文档（另一仓库）：** `Spark-Core/docs/plan/进行中/sbw_physics_migration_plan.md`。该文记录路线、调研与取舍；本台账只负责**逐项销项、防漏和验收证据**。

## 0. B1-Mk42 垂直切片与 M0 历史检查点（2026-12-22）

### 0.0 B1-Mk42 范围、实现与实测证据

**结论：** 首版只点亮 Mk42 的动态根刚体；它是整台炮台的单刚体近似，不是"底座刚体 + 物理炮塔主体"。炮塔仍能由玩家/现有逻辑转动，但不是由关节马达驱动。验收边界是"一个真实可上人的固定炮台走通服务端原生根刚体闭环"，不等于整个 B1 通用层或 B2 完成。

**实现落点：**

- `StaticTurretPhysicsSpec.kt`（新增）：精确 ID 白名单只有 `superbwarfare:mk_42`；`StaticTurretPhysicsProfile.MK42` 显式给出 61,400 kg、摩擦 1.2、弹性 0、线/角阻尼 0.05/0.2、休眠阈值 0.05/0.05、CCD 阈值 0.2/半径 0.08；`NativeHullPlan` 按四盒体积加权质心作为 Bullet 原点（实测 `(0, 0.2038, 0)`，单位格/米）并保留有限值/尺寸校验。
- `VehicleBody.kt`（重写 M0 55 行壳）：服务端专属会话。首次准入用 `obb_body` 绑定盒生成 `CompoundCollisionShape` 四子盒，`PhysicsRigidBody(shape, 61400f)`；先为占地块预约 Spark 地形并轮询 `isChunkTerrainReady`，地形就绪后游戏线程离世构建刚体、物理线程 `PhysicsWorld.attachBody`；`onPostPhysicsTick` 读回双精度位置/四元数、线/角速度、active/contact 到不可变 volatile 样本。`remove`/`EntityLeaveLevelEvent`/关服幂等关闭并 `detachBody`。独立评审后加固：attach 中途异常会回滚已挂接 body；关闭与在途 attach 由生命周期锁串行化并取消未发布挂接；detach 失败保留引用并做最多 3 次下一物理步重试；未初始化物理线程/未就绪/失败均有明确状态或拒绝，不回退旧实现。
- `VehiclePhysics.kt`（B1 门面）：`supportsPhysics`/`supportsPhysicsType` 仅认 Mk42；`isAvailable=true` 但直接投放容器改为逐类型检查，不会放行其他 42 款。`isManaged` 对客户端是呈现准入、对服务端是会话存在；`hasBody` 仅服务端真实挂接后为真。根体冲量、角速度增量、爆炸冲量与 `fireRecoil/applyExternalRecoil` 均经物理线程任务作用于根刚体；`articulationState/solvedArticulationState/turretRateLimitDegPerTick/control/serverInput` 仍明确为空操作，不走旧物理或移动。
- `VehiclePhysicsLifecycleEvents.kt`（新增）：`EntityLeaveLevelEvent` 兜底卸载清理，`LevelEvent.Unload` 批量关闭会话；Spark 自身仍负责关服销毁整个物理世界。
- `Mk42Entity.kt`：仅 Mk42 打开现有四元数本体路径（`usesQuaternionBody=true`、`isLocalPilot=false`）。`VehicleEntity.baseTick` 在服务端把根位姿写入实体/物理四元数后再执行炮塔与 OBB；客户端读取服务端每 tick 写入的现有 `BODY_QX/Y/Z/W` 同步字段，经原有 `physicsRotationO → physicsRotation` 做 `partialTick` slerp。`handleClientSync`/`lerpTo` 不再吞掉原生根载具的原版位置包，使用一 tick 跟踪 + partialTick 插值。`VehicleEntity.remove` 立即请求释放原生体。
- `SbwTestCommand.kt`：在已有 `/superbwarfare sbwtest` 下增加仅 OP 可用的 `physics status|impulse|angular|recoil` 诊断，直接读取原生回读样本/排队原生力；不参与正常玩法输入，不是新玩法命令。
- 提交与注释规范：自此提交起，提交消息及新增或改写的源码注释、KDoc 只描述可独立理解的行为与范围，不引用会漂移或可能随文档删除的阶段代号、工单号；阶段编号只在本台账等规划文档中使用。提交消息、新增或改写的注释和 KDoc 使用中文；类型/函数标识符、协议字段、诊断输出键及日志正文保留英文，便于代码检索和日志对照。本次相应清除了新增符号、诊断前缀，以及改动涉及处残留的阶段代号。

**关闭事项与明确边界：**

| 事项 | B1-Mk42 决议 / 现状 |
| --- | --- |
| 客户端插值/快照协议 | 用户决定不重建独立快照时间线/序号/时间戳；采用原版追踪实体 20 Hz + 现有四元数 `SynchedEntityData` + `partialTick` slerp。`renderSnapshot`/`VehiclePhysicsStateMessage` 根体路径保持未启用。过载慢放被接受。 |
| 炮塔转动 | 保留现有逻辑 `tickTurrets`/直接瞄准/同步；B1 不创建炮塔或炮管刚体，无 New6Dof、伺服、滑台或物理反作用。极端实验性角速度可把根体掀翻；B1 不加旧 `StaticTurretSpec` 扶正力矩，正常生成与普通冲量下稳定静置。 |
| 碰撞形状 | 动力学仅 `obb_body` 四盒复合体，碰撞组 `PHYSICS_BODY`、掩码 `TERRAIN\|PHYSICS_BODY`，无 owner/自碰组；B1 未接与玩家/原版生物/其他载具的专项推动验证。炮塔/炮管不在动力学体内，只继续用于显示与既有 OBB 命中。 |
| 精确命中 | 不新增命中盒；继续使用既有骨骼 OBB（含炮塔/炮管/部件语义），根姿态与物理同源。把命中统一迁到 Spark `WorldSnapshot` 按用户决定排后（待 B2 炮塔/炮管也进入 Spark 世界后评估），B1 不改弹道命中算法。 |
| 开火 | 未改 `GunItem`/炮口/弹道/装填逻辑；`fireRecoil` 首次把同一 `WeaponRecoilFormula` 的单发根体冲量在原炮口世界点施加并返回 true（无滑台）。实机客户端已进入炮手视图/显示 HUD；**未完成自动化真实客户端开火并观测弹丸**，仅用诊断以真实 `Main` GunData 走同一 `fireRecoil` 桥验证根体响应，完整开火/伤害仍需手测。 |
| 爆炸/伤害 | `explosion` 按既有 `ExplosionScale` 产生根体冲量，但 B1 为**质心中央冲量、方向指向实体根原点**；旧基线在包围盒中心施力并指向包围盒中心，因此 B1 不产生爆炸扭矩且方向略有近似，待后续与炮塔物理体一起标定。原生接触不直接扣血/触发殉爆，原版伤害链未迁移。`angularImpulse` 为直接角速度增量并唤醒；极强测试冲量可翻倒，不作为常规稳定性基线。 |
| 存档/重连 | 不序列化 Bullet 对象；实体仍存原版 Pos/Rotation/`BodyQ*` 等 NBT，启动加载为 Mk42 时从实体姿态重建。一次重启曾观察到原根体重新 attach；未作完整存档迁移/重连保证，卸块瞬间最后不足一 tick 的物理姿态可能未写回实体。Spark 线程崩溃重启后的自动重建未实现。 |
| 瞬移/外部改位姿 | 原生根体建立后以物理姿态为准；等待地形或已挂接时直接 `/tp`/外部改实体坐标或旋转不支持，下一服务端 tick 会写回原生姿态（表现为拉回）或等待期间继续用建立时位姿。传送走独立入口需后续重新定位根体并清速度；B1 仅用于固定位置部署。 |
| 其他车型 | `hpj_11`、`mle_1934`、`annihilator`、`tow`、`turret_wreck` 等仍由统一拒绝门在首 tick 丢弃并记日志，不消耗刚体计数；未逐一复测全部 43 款，但白名单为单 ID 精确匹配且单元测试覆盖代表性 ID/前缀/附属名。 |
| 容器入口 | `ContainerBlockItem` 直接投放改为逐实体类型准入：Mk42 可继续原版放实体，其他类型仍在创建前拒绝。已用 RCON 实际生成 Mk42 验证主链路；带 NBT 容器物品的端到端摆放/开箱动画未在自动 smoke 中操作。 |
| 地形预约释放/API 口径 | 启动等待用 Spark `scheduleChunkLoad(..., holdTicks=1200)` 临时票保地形激活；Spark 的取消接口按 chunk 全量清理、会影响同 chunk 其他预约，因此 B1 不调用它，关闭后最多等待该短租约自然到期；长驻本体由自身 AABB 继续驱动地形激活。另 `isAvailable()` 现在是构建级"至少一款可用"=true，外部模组不得再用它当逐车型生成门，应改用 `supportsPhysicsType/supportsPhysics`；仓内调用已全部改正。 |

**B1-Mk42 验证证据（均在本机忽略目录 `build/`）：**

> 下表的服务端/客户端实测记录采集于诊断标签规范化之前，原始日志保留旧前缀 `[SBW physics B1]` / `[SBW B1]`；现行源码已统一为 `[SBW physics]`，相关重命名未改变物理行为。当前门禁以最新单测和重建产物为准。

| 门禁 | 场景 / 命令 | 实际结果与证据 |
| --- | --- | --- |
| 编译/单测 | 缓存 Gradle 8.14.4：`gradle test --console=plain --offline`；JUnit XML 聚合 | 去除阶段代号、重命名符号并中文化注释后最终重跑 `BUILD SUCCESSFUL`；**7 suites / 33 tests / 0 failures / 0 errors**：原 29 测全保留通过；新增 `StaticTurretPhysicsSpecTest` 4 测（精确白名单、吨→kg/材质有限性、体积质心重定位、空/退化/非有限输入拒绝）。日志 `build/mk42-root-test.log`。 |
| 产物 | 缓存 Gradle 8.14.4：`gradle jar --console=plain --offline` | `BUILD SUCCESSFUL`；Gradle 按构建时 HEAD 短哈希生成 `build/libs/superbwarfare-0.8.10-snapshot-mc1.20.1-<短哈希>.jar`，产物含 `StaticTurretPhysicsPolicy/Profile`、`VehicleBody`、`VehiclePhysics`、`VehiclePhysicsLifecycleEvents`、`Mk42Entity`；内嵌的 Spark Core 依赖仍仅 `spark_core-1.20.1-2.0.0.jar`。本次重建的文件大小、条目数与路径见交付说明，日志 `build/mk42-root-jar.log`。 |
| 服务端启动/挂接 | 隔离 `-PdevRunDir=build/b1-server`；`build/b1-server/logs/latest.log`、`build/b1-server-console4.log` | `Done (4.982s)!`；RCON summon Mk42 后物理线程日志 `[SBW physics B1] attached Mk42 root body: ... massKg=61400.0, hullBoxes=4, comLocal=(0.0000, 0.2038, 0.0000), collisionGroup=PHYSICS_BODY, collideWith=TERRAIN\|PHYSICS_BODY`；同一轮曾在 `-PdevRunDir` 重启后原实体重新挂接。 |
| 静置/休眠 | `build/b1-root-smoke.txt`：平台 `y=101` 生成 Mk42，`sbwtest physics status` 连续查询 | `ready=true attached=true active=false grounded=true`；位置 `(10.500004,101.000000,10.500003)`，线/角速度 `0`，四元数近似单位；随后数秒完全不变。 |
| 冲量/唤醒/落地 | 同上：`physics impulse 0 500000 0`（N·s，Δv≈8.14 m/s）后 0.18/0.5/3.6 s 采样 | 立即 `active=true grounded=false` → 0.18 s 位置 `y=102.434106`、`vy=6.20489` → 0.5 s `y=104.255955`、`vy=1.20390` → 约 3.6 s 落回 `y=101.000000` 静置，水平累计漂移约 1.3 mm，速度回零。 |
| 横向运动/摩擦/再休眠 | 同上：静置后 `physics impulse 500000 0 0` 后 0.25/0.5/3 s 采样 | `active=true grounded=true` → 0.25 s `x=12.328596, vx=6.56891` → 0.5 s `x=14.825648, vx=3.49034` → 约 3 s 到 `x=15.821448,y=101`，`active=false`、线/角速度 `0`，四元数 Y 分量约 `0.00023`（近乎纯平移）。 |
| 炮口根反冲桥 | 同上：`sbwtest physics recoil`；它读取真实 Mk42 `Main` GunData 并调用与 `GunItem` 相同的 `VehiclePhysics.fireRecoil`，不生成弹丸 | 返回 `queued=true`，炮口 `(15.82467,103.15937,17.44363)`；0.18 s 后根体 `(15.749518,100.999731,10.473525)`，四元数 `(0.00007,-0.03083,0.00001,0.99952)`，`active=true`；3 s 后静置 `active=false`，位置 `(15.749163,101.000000,10.473346)`、四元数 Y `-0.03091`。证明公式/唤醒/带偏心冲量链路生效；不等于弹丸发射已验证。 |
| 销毁/清理 | 同上：`kill @e[type=superbwarfare:mk_42]` 后查询；生命周期日志 `build/b1-lifecycle.log`、`build/b1-lifecycle-post-hardening.log` | 实体查询 `Test failed`；物理线程日志 `[SBW physics B1] detached Mk42 root body: entityId=153`；替换实例记录 entityId146 detach 后新实例 attach；独立评审加固后重跑 `build/b1-server-console5.log`，entityId132 于 `05:07:51` attach、`05:07:53` detach，查询已消失。 |
| 拒绝门不回归 | 同上：RCON summon `hpj_11`、`mle_1934`、`annihilator`、`tow`、`turret_wreck`；随后 `execute if entity` | 五型均 `Test failed`；`build/b1-lifecycle.log` 有五条 `[SBW physics B1] ... unavailable ... discarded`；生命周期无对应 attach。 |
| 真实客户端呈现/座位 | 缓存 Gradle `runClient -PdevRunDir=build/b1-client "-PdevClientArgs=--quickPlayMultiplayer 127.0.0.1:25570"`；服务端日志 `Dev joined the game`、RCON `list` 1 人；客户端日志 `build/b1-client-log.txt` | 客户端进入服务器后可见 Mk42 与炮手 HUD（`AF SHELL 1`、`RANGE`、`Left Alt Dismount`）；`/ride Dev mount` 与 `/ride Dev dismount` 实际成功，骑乘时 RCON `data get entity ... ExtraTurrets` 给出变化的 `Yaw/Pitch`，`ShootVecX/Z` 非零，实体 NBT `BodyQX/Y/Z/W` 有值；无 SBW/Spark 致命错误。证据截图 `build/b1-evidence/client-gunner-sight.png`、`client-mounted-hud.webp`、`client-exterior.png`、`client-exterior-tilted-debug.webp`。CUA 无法取得窗口前台，未用合成输入完成武器扳机/弹丸观测；客户端瞄准渲染的极小力矩/翻滚观察仅作定性证据，不替代手测。 |

**后续待办（不在 B1-Mk42 内）：** B2 为 `turret`/`barrel` 建独立刚体与 New6Dof 偏航/俯仰伺服、根体与炮塔质量拆分；再评估用 Spark `WorldSnapshot` 统一精确命中；随后恢复真实开火、玩家/生物碰撞、驾驶输入以及存档/卸块完整验收。

### 0.0.1 Mk42 原生物理炮塔与俯仰伺服（2026-12-22）

**结论：** Mk42 的偏航炮塔与俯仰架已经是真实原生刚体，由原生 `New6Dof` 约束并由原生旋转伺服直接驱动；车体根位姿、炮塔 yaw、俯仰 pitch 都从刚体解算回读。不是通用 B2 完成：仅 Mk42 主炮塔，没有独立后坐炮管/滑台，也没有多炮塔泛化或残骸脱离。

**实现落点：**

- `StaticTurretPhysicsSpec.kt`：新增 `NativeTurretMountPlan`。整车质量改为读取载具 JSON 的 `Mass=61.4` 并换算为 61,400 kg，再按硬编码的车体 90%、偏航炮塔 8%、俯仰架 2% 拆为 55,260 / 4,912 / 1,228 kg；`obb_body`、`obb_turret`、`obb_barrel` 绑定盒分别为三刚体碰撞体。偏航/俯仰最大角速度由已有的 `TurnSpeed=2°/tick` 换算为 40°/s，限位取炮塔数据；摩擦/阻尼/休眠/CCD、质量拆分、最大力矩 200,000 / 350,000 N·m、骨骼名与 Mk42 准入暂留在代码中，未新增载具数据字段，后续是否接入数据驱动由仓库所有者决定。
- `PhysicalTurretMount.kt`：主炮塔与原生装配的适配器，集中处理实测角回写、瞄准目标限位与伺服提交、客户端同步角回读和物理限速换算；`VehicleEntity` 只保留玩法层调用，不再直接拼装物理字段。
- `VehicleBody.kt`：服务端持三个 `PhysicsRigidBody` 和两个 `New6Dof`。偏航关节只放开 Y 轴并采用 `RotationOrder.YXZ`，避免 Y 在 XYZ 顺序中旋转到 90° 附近触发欧拉奇异；俯仰关节采用 `RotationOrder.XYZ`，仅放开 X 轴，逻辑范围保持 `[-85°, +15°]`。同装配三刚体共用一个 `PhysicsHost owner`，依靠 Spark 默认的同 owner 不碰撞屏蔽内部自碰，碰撞组不作内部过滤；关闭时先移除两个关节再摘三个刚体。
- 驱动直接配置原生伺服：`setMotorEnabled(true)`、`setServoEnabled(true)`、`MaxMotorForce` 为力矩上限、`TargetVelocity` 为最大角速度、`ServoTarget` 为目标关节角。没有参考轨迹或自定义 PD/力矩环。因 Bullet 这两个自由度报告的正方向与刚体右手转折相反，下发给伺服的目标和限位统一取负映射；回读使用父子真实四元数相对旋转，偏航在 ±π 展开。
- `VehiclePhysics.kt`：`syncAim` 把逻辑目标角写入原生伺服；`articulationState/solvedArticulationState` 服务端返回物理回读，客户端返回由同步角得到的插值；`turretRateLimitDegPerTick` 返回物理换算后的度/tick。`VehicleEntity.tickTurrets` 每个服务端 tick 将物理实测角写回主炮塔再写入既有 `TURRET_STATES`；客户端直接控制分支只产生瞄准目标，显示角取服务端实测值，`TurretWreck`/其他车型仍拒绝。
- `SbwTestCommand.kt`：保留 `status/impulse/angular/recoil`，新增仅 OP 的 `aim <yawDeg> <pitchDeg>` 与 `tune <yawNm> <pitchNm> <yawDegPerS> <pitchDegPerS>`；status 增列刚体数、关节数、逻辑 yaw/pitch 及原生 `getAngles` 原始分量供标定。

**验证证据（2026-12-22，`build/` 不入库；原始记录见 `build/mk42-turret-flat-server7.log`、`mk42-turret-flat-server9.log`、`mk42-turret-flat-server10.log`、`build/mk42-turret-test.log`）：**

| 门禁 | 场景 | 实际结果 |
| --- | --- | --- |
| 离线单测 | 缓存 Gradle `test --offline --console=plain` | `BUILD SUCCESSFUL`；7 套件 / 35 测 / 0 失败；新增质量闭合、限位/速率换算与非法计划拒绝测试。 |
| 超平坦环境 | 独立 `build/mk42-superflat-server`，`level-type=minecraft\:flat`；RCON 验证 `(8,-61,8)` 为草方块、`(8,-62,8)` 为泥土，在 `(8.5,-60,8.5)` 生成 | 三刚体两关节 attach 成功：`massesKg=(55260.000, 4912.000, 1228.000), boxes=(4,9,2), yawLimitDeg=continuous, pitchLimitDeg=(-85.000,15.000), yawRateRadPerS=0.698, pitchRateRadPerS=0.698, yawTorqueNm=200000, pitchTorqueNm=350000`；无输入可休眠，yaw≈0.0001°、pitch≈0.0076°，根体静止。 |
| 普通驱动力矩/方向 | `aim 30 10`；随后 `aim -45 -30` | yaw 分别到 30.0000°、-45.0000°；pitch 到 9.9927°、-29.9941°；1.5 s 左右收敛，根体位移小于 1 mm；正向俯仰下压、负向上仰，与渲染/逻辑符号一致。 |
| 俯仰全行程与回转 | 超平坦 `aim 240 -85`、再由 -85° 下压至 +15°；`aim 360 -30`、`aim -90 10` | 上仰到 -85.0112°，随后休眠于 -85.0358°；极限下压时受约束软度影响瞬时/稳态最多约 +15.27°，根体保持稳定并休眠；偏航可到 240°/360° 并保持，-90° 目标在 360° 后以等价的 270.0000° 停稳，无发散；最终 yaw/pitch 为 270.0000°/10.0071°，active=false。 |
| 冲量与后坐回归 | 带 30°/-20° 炮塔角时依次 `physics impulse 0 500000 0`、`physics impulse 500000 0 0`、`physics recoil` | 竖直冲量后根体离地最高约 3.33 m 再落回 y=-60，炮塔仍保持相对 yaw/pitch约 30°/-19.99° 并随根体休眠；横冲后根体滑动停住且组件保持；现有 Main 后坐桥 queued=true 后根体平移/转动并停稳，炮塔角回归目标。后坐目前仍只作用于车体根，独立炮管滑轨未接入。 |
| 权威回写/清理 | 调试 `aim 30 -20` 后查询实体 NBT；`kill @e[type=superbwarfare:mk_42]` | 实体数据 `ExtraTurrets` 的 `main.Yaw=30.000015f, main.Pitch=-19.993029f` 与原生回读一致；移除日志 `detached Mk42 turret mount: entityId=3`，随后实体查询 `Test failed`。 |
| 未在本轮完成 | 真实客户端联机目视、实弹开火、遮挡堵转反馈、残骸与全车型 | 客户端同步代码路径已编译并复用既有 `TURRET_STATES`，但没有本轮真实客户端截图/鼠标联机验收；独立后坐炮管、碰撞堵转方向输出、殉爆脱离和其他车型均未做。超平坦首轮曾误判 -18.23° 为卡阻，实际是测试服为常规世界且炮口命中地下空间/地面；约束原始角与限位方向修正后在超平坦验证通过。 |

**已确认的 API 口径：** Spark Core 2.0.0 的 `PhysicsWorld.needsCollision` 与物理碰撞组各自生效、效果叠加；同一 `PhysicsHost owner` 的刚体默认不互相碰撞，不能把碰撞组当作炮塔内部刚体的过滤手段。Mk42 装配四刚体共用 owner，碰撞组仍保留常规 `PHYSICS_BODY` 与对 `TERRAIN|PHYSICS_BODY` 的掩码。

### 0.0.2 Mk42 独立耳轴、后坐滑台与既有骨骼虚拟耳轴（2026-12-22）

**结论：** Mk42 炮塔总成由车体、偏航炮塔、耳轴、后坐炮管四个真实动态刚体组成，三个关节各司其职：耳轴只负责俯仰指向，炮管只相对耳轴沿其局部 Z（当前炮管轴线）平移。仰射 -30° 时实测后坐位移沿带仰角的耳轴轴线，不再沿炮塔水平前后方向；模型、动画、JSON 数据资产均未改，表现层用现有 `turret`/`barrel` 骨骼计算“虚拟耳轴”姿态。

**物理实现：**

- `StaticTurretPhysicsSpec.kt` / `RecoilSlideMath.kt`：原“炮架+炮管”合计 2% 的质量按旧的炮架/后坐 30%/70% 约定拆为耳轴 0.6%（368.4 kg）与炮管 1.4%（859.6 kg）；加车体 90%（55,260 kg）、炮塔 8%（4,912 kg），四刚体闭合为 61,400 kg。滑台暂定标定更新为最大向后行程 0.55 m、复进刚度 360,000 N/m、阻尼 38,000 N·s/m；`recoilSpringForceN` 为纯函数。现有 `obb_barrel` 两盒仍不改资产，运行时按纵向长度把短盒 `8×8×20`（耳轴/炮架段）与长盒 `5×5×73`（管身）分给两刚体，盒数变为 `(4,9,1,1)`。
- `VehicleBody.kt`：`hull→turret` 偏航 `New6Dof`、`turret→trunnion` 俯仰 `New6Dof` 保持单轴旋转；新增 `trunnion→barrel` 专用 `SliderJoint`，两端帧原点同在耳轴枢轴，帧绕 Y 转 -90° 使滑轨对齐耳轴局部 Z，行程限位 `[-0.55,0] m`，角度上下限同为零（无绕炮轴滚转）。滑台去除正交/限位回弹并把该约束求解迭代提高到 100，俯仰约束也提高到 100，消除额外串联长炮管在零角度限位下造成的厘米级横向爬移和明显低头误差。弹簧阻尼是作用在炮管（沿耳轴 +Z）与耳轴（等大反向）质心上的共线力对，净力/净力矩为零；后坐冲量只施加于后坐炮管真实炮口，由滑台—耳轴—炮塔—车体自然传力，关闭先移除三个关节再摘四刚体。
- 回读不再依赖关节原始标量：从耳轴与炮管真实质心位置差中扣除耳轴刚体旋转后的零位偏移，得到实际世界滑移向量；行程为它沿耳轴局部 Z 的负投影，横向误差为其垂直分量，速度同样扣除耳轴转动刚体速度。诊断输出 `recoilM/recoilVelMps/recoilAxis/recoilShift` 以及内部核对的 `barrelLagDeg/recoilLateralM`。
- `VehiclePhysics.kt`：`fireRecoil/applyExternalRecoil(strokeBarrelSlide=true)` 优先经 `VehicleBody.submitRecoilImpulse` 施加到炮管；其余情况才回退根体。`drivesRecoilSlide` 对有效后坐系数 ≥0.3 的主炮生效，`hasPhysicalBarrelRecoil=usesPhysicalTurret`；服务端与客户端既有炮塔状态通路新增实测 `Recoil/RecoilVel` 与 tick 间线性插值，不改网络协议字段名。

**表现实现（不改资产）：**

- SimpleBedrockModel 的 `BoneState` 在父坐标系先平移再绕枢轴旋转自身；原 `GunMountPose.slideRecoilBone` 仅改承担俯仰的 `barrel.z`，实际把炮管沿炮塔水平前后搬动，这是上一版方向错误的直接原因。现由 `RecoilSlideMath.recoilBoneOffset(pitchRotationRad, travelM)` 把局部 `(0,0,行程)` 经实际俯仰旋转转回父系，再同时写 `barrel` 的 X/Y/Z 偏移；`VehicleSkeleton.translateBoneByRecoil` 对服务端炮口、OBB 骨骼使用同一旋转向量。
- `GunMountPose`、`GeoVehicleRenderer` 与 `VehicleCameraUtils.applyVehicleBonePose` 共用该位移，`barrel` 子骨骼 `paoguan/shoot_pos/driver_zoom_camera` 一起随行；`VehicleEntity.getBarrelTransformById` 原有的旋转后 `-recoilM` 平移与实测世界向量一致。服务端/客户端旧开火片段由既有 `isStrokedBySimulation` 和新补的 `VehicleBoneRuntime.fire` 判定跳过，不重复叠加罐头炮管位移。

**最终验证证据（2026-12-22；日志与摘要均在忽略目录 `build/`：`mk42-recoil-v2-test.log`、`mk42-recoil-v2-server-final.log`、`mk42-recoil-v2-final-evidence.txt`）：**

| 门禁 | 场景 | 实际结果 |
| --- | --- | --- |
| 离线单测 | `gradle test --offline --console=plain` | `BUILD SUCCESSFUL`；7 套件 / 38 测试 / 0 失败 / 0 错误。新增真实绑定盒拆分、弹簧阻尼方向与虚拟耳轴旋转向量测试，更新质量闭合与非法参数拒绝。 |
| 四刚体三关节挂接 | 隔离超平坦服，`summon superbwarfare:mk_42 8.5 -60 8.5`，`forceload add 0 0` | `bodies=4, joints=3, massesKg=(55260.000, 4912.000, 368.400, 859.600), boxes=(4,9,1,1), recoilBone=barrel, recoilMaxStrokeM=0.550, recoilStiffnessNPerM=360000.000, recoilDampingNsPerM=38000.000`；新实体静置 `active=false`、约 4 s 后速度零。 |
| 静置与回读 | 水平 `aim 0 0` 后 `physics status` | `pitchDeg=0.0852°`（约 0.08° 残余安装/伺服误差）、`recoilM=0.00000 m`、`recoilVelMps=0.0000`、`barrelLagDeg=-0.0142°`、`recoilLateralM=0.00103 m`，根体静止。 |
| 直线开火 | `physics recoil`（实际 Main 射向与实时炮口） | 峰值采样 `recoilM=0.54631 m < 0.55 m`；轴 `(-0.00105,-0.00120,1.00000)`，实测位移 `(0.00053,0.00158,-0.54631)`，横向误差 `0.00092 m`，炮管残余角差 `-0.0122°`；根体产生反向后坐并被地面摩擦停住；约 1 s 回 `recoilM=0.00000 m`、`recoilVelMps=0.0000`，根速近零。 |
| 仰射/偏航开火 | `aim -45 -30` 稳定后 `physics recoil` | 稳态 `yaw=-45.0000°, pitch=-29.9253°`，轴 `(-0.61397,0.49789,0.61250)`，重力静下垂 `recoilM=0.01167 m`（沿轴、弹簧无预压）；峰值采样 `recoilM=0.53662 m < 0.55 m`，轴 `(-0.61517,0.49484,0.61376)`，位移 `(0.33057,-0.26438,-0.32984)`，与 `-轴` 夹角约 `0.143°`，横向误差 `0.00134 m`，炮管残余角差 `-0.0273°`；1.3 s 后回到同一重力平衡位，速度近零，根速近零。证明仰射时沿真实倾斜炮轴而非炮塔水平前后轴。 |
| 清理/重生成 | `kill @e[type=superbwarfare:mk_42]`；再 `summon` 新实体查询 | 日志 `detached Mk42 turret mount: entityId=1`；`execute if entity` 为 `Test failed`、`physics status` 无会话；新实体 `entityId=2` 重新 `bodies=4,joints=3, active=false`。 |
| 未在本轮完成 | 真实客户端联机目视/鼠标实弹、“GunItem” 生成弹丸、其他武器与车型 | 仅离线单测、无头服务端真实原生装配、真实 Main GunData 经同一 `fireRecoil` 的诊断冲量、纯数学与静态接线检查；没有真实客户端截图验收。表现层按实际俯仰旋转计算位移向量，仍建议进入客户端目视确认一次镜头/模型贴合。 |

**已知边界：** 纯复进弹簧无预压/重力补偿，抬炮静置仍沿滑轨向后下垂（本次 k=360 kN/m 下 -30° 约 11.7 mm）；残余角度差约 0.01°–0.03°、横向读数约 1 mm 属高迭代下的小量约束/静下垂偏差。未逐帧记录硬限位最深穿透，峰值 <0.55 m 基于 RCON 约 10 ms 采样；真实弹丸生成/命中/反作用和客户端渲染表现仍需手测。该 Mk42 改动已提交为 `26bc5b4b58`，随后合入上游。

### 0.0.3 上游合并与局部 mesh 地形退场（2026-12-22）

**结论：** 合并 `origin/superbwarfare@4aa1212831` 后，旧 Spark 1.4.8 时代围绕局部三角网格地形建立的整条 SBW 路线已移除；没有恢复旧运行时、旧 native 或旧网格拟态。上游本轮新增的地形修复依赖被淘汰的旧多体/局部网格栈，不适用于 Spark Core 2.0.0，未移植。

**后续同步 `5af461af7a`（优化建坡）：** 该提交只修改旧 `VehicleBody.kt` 的局部地形运行时、`TrackedLocalTerrainController.kt`、`WheelRampSelection.kt` 及其测试，并新增 `HullPath.kt` 作旧网格建坡的 OBB 路径检测。按同一口径保留本地 `VehicleBody.kt`、其余旧文件继续删除；`HullPath.kt` 在本地没有调用方，也一并删除，不保留孤立代码。此次合并后的运行时代码树与 `6103c2ea6f` 已验证的树一致。

- **冲突处理：** `VehicleBody.kt`、`VehiclePhysics.kt` 保留本地四刚体 Mk42 实现；`VehiclePhysicsSpec.kt` 接受上游删除 `trackAnimationLength`，同时保持本地已移除 `trackedSpec`。`AnimatedBeltRuntime.kt`、`TrackedLocalTerrainController.kt`、`TrackedTerrainSampler.kt`、`WheeledTreeRuntime.kt` 保持本地删除。
- **mesh 地形退场：** 不再带入上游 `WheelTerrainRecovery.kt`、`WheelRampSelection.kt` 及对应测试；删除本地残留的 `TrackedTerrainMeshPlanner`、`TrackedTerrainRegion`、`TrackedTerrainSurface`、`TrackedTerrainTiles`、`TrackedTerrainFeatures`、`TrackedTerrainStation`、`SupportedRampMesh`、`TrackedTerrainDebugMesh`、`TrackedEdgeIdentity`、`TrackedTerrainTypes` 与轮式 `WheeledTerrain` 坡道策略；`TrackedTerrainDebugMeshMessage` 及其网络注册一并删除。
- **只保留纯几何/表现旁路：** `BeltTerrainProbe.fromWorldPoints` 仅把服务端已同步的世界地形点投影到履带平面，供客户端带路径显示；不读 mesh、不建地形、不生成碰撞。`TrackedCollisionDebug` 只保留碰撞线框 DTO/绘制，不再有地形网格线框。
- **配置退场：** `VehiclePhysicsSettings.BulletRamps`、`TrackedVehicleDefinition.Terrain`、`CompiledTerrain`/`TrackedTerrainTypes` 与相应校验已移除，现有 JSON 中残留的旧字段不再驱动任何建坡或物理；旧运行时遗留的履带/轮式模块仍为不可用，等待在 Spark 2.0.0 上按原生接触/高度场重写（见 TRACK-05、TERRAIN-01/02/04）。
- **验证：** `gradle test --offline --console=plain` 成功，7 套件 / 38 测试 / 0 失败 / 0 错误；隔离专用服 `runServer --offline -PdevRunDir=build/mk42-recoil-v2-server` 启动至 `Done`，日志确认既有 Mk42 重新挂接 `bodies=4, joints=3, massesKg=(55260.000, 4912.000, 368.400, 859.600), boxes=(4, 9, 1, 1), recoilBone=barrel, recoilMaxStrokeM=0.550`，随后 RCON `stop` 正常存档退出。未做真实客户端画面/驾驶验收。

### 0.0.4 全量固定炮台原生接入（10 款内置固定炮台/防空塔/牵引炮，2026-12-22）

**结论：** 在 Mk42 四刚体方案已获**用户真实客户端炮塔验证**的基础上，将固定炮台原生装配泛化至全部 10 款内置 `STATIC_TURRET` 车型：`mk_42` 保留四刚体三关节（含独立后坐滑台），其余 9 款（`bl_132`、`mle_1934`、`hpj_11`、`laser_tower`、`annihilator`、`waveforce_tower`、`tow`、`mortar`、`type_63`）采用三刚体两关节（`hull→turret→barrel`），保留原有开火动画并将开火冲量直接施加于 `barrel` 刚体实时炮口。未迁移的轮式、履带、空中、舰船、残骸与附属车型继续由精确白名单拒绝。

**实现落点：**

- `StaticTurretPhysicsSpec.kt`：`StaticTurretPhysicsPolicy` 精确准入 10 款内置固定炮台；仅 `mk_42` 启用 `StaticTurretRecoilConfig`（四刚体滑台），其余 9 款 `recoilConfig=null`（三刚体两关节）；`type_63` 摩擦系数设为 `0.72` 保留牵引推动语义。`resolveServoTorquesNm` 对 Mk42 保持 `200,000 / 350,000 N·m`，对其余 50 kg～2,774 t 炮台按整车质量与可动件力臂缩放，避免轻型迫击炮/陶氏过驱动或巨型炮台力矩不足。新增 `computeInitialTurretMountPoses`，将非零初始偏航/俯仰角（如迫击炮默认 `-70°`）在挂接前预旋转到刚体初始位姿，避免首步落出限位弹跳。
- `VehicleBody.kt`：`NativeMountSet` 支持可选 `trunnion`/`slideJoint`（3 刚体 2 关节或 4 刚体 3 关节）；修正挂接时 `configureServo` 初始目标角未取负的隐藏缺陷；按最小盒半边夹紧 CCD 扫掠半径；将地形探测最大尺寸上限由 16 m 放宽至 64 m 以覆盖 `annihilator` 巨型底座。
- `VehiclePhysics.kt`：取消硬编码 `obb_body`/`obb_turret`/`obb_barrel` 与零初角限制，新增 `classifyStaticTurretBoxes` 按骨骼父子层级与显式 OBB 分类（自动过滤 `annihilator` 零厚度平面盒、收录 `type_63` 根坐标双尾撑驻锄、为无 OBB 的 `tow`/`waveforce_tower` 与缺底座 OBB 的 `mortar` 生成接地兜底盒）；客户端 `hasPhysicalBarrelRecoil` 与 `recoilBone` 按是否启用滑台分流，避免覆盖多管炮开火动画。
- `VehicleEntity.kt` / `Mk42Entity.kt` / `VehicleWeaponUtils.kt` / `MortarEntity.kt` / `Type63Entity.kt` / `SbwTestCommand.kt`：`VehicleEntity.usesQuaternionBody()` 与 `isLocalPilot()` 统一按 `VehiclePhysics.supportsPhysics(this)` 生效（涵盖共享 `VehicleEntity` 的 `hpj_11`/`laser_tower`/`waveforce_tower`）；`refreshBoundsMode()` 仅对有 OBB 声明的物理载具开启 `physicsBoundsOnly`，保证无 OBB 的 `tow`/`waveforce_tower` 继续走实体 AABB 选中与交互，同时由 `suppressVanillaBodyCollision()` 屏蔽原版推挤；`VehicleWeaponUtils.aimTurretLocal` 路由至原生伺服，打通防空塔自动瞄准、火炮间瞄与 AI 炮手；`MortarEntity.turn()` 与 `Type63Entity` 手轮目标变化驱动原生伺服；`sbwtest physics status` 支持全部三/四刚体装配并输出车型 ID。

**超平坦专用服逐车型实测证据（2026-12-22，`build/fixed-turret-server`，RCON 逐一召唤、静置休眠、伺服瞄准与清理）：**

| 载具 ID | 质量 (kg) | 刚体/关节 | 底座盒 | 静置与初始角 | 伺服瞄准目标 → 实测 | 附加验证 |
| --- | ---: | --- | ---: | --- | --- | --- |
| `mk_42` | 61,400 | 4 / 3 | 4 | `0.00° / 0.09°`，`active=false` | `30 / -25` → `30.00° / -24.92°` | 后坐峰值 `0.1988 m`→回位；用户客户端已验证炮塔可用 |
| `bl_132` | 300,000 | 3 / 2 | 8 | `0.00° / 0.00°`，`active=false` | `30 / -20` → `30.00° / -20.00°` | Main 后坐冲量正常传导并稳态回正 |
| `mle_1934` | 100,000 | 3 / 2 | 8 | `0.00° / 0.00°`，`active=false` | `-45 / -20` → `-45.00° / -20.00°` | Main 后坐冲量正常传导并稳态回正 |
| `hpj_11` | 30,000 | 3 / 2 | 4 | `0.00° / 0.00°`，`active=false` | `60 / -30` → `60.00° / -30.00°` | 含 `obb_radar` 归属炮塔；自动瞄准走原生伺服 |
| `laser_tower` | 500 | 3 / 2 | 1 | `0.00° / 0.00°`，`active=false` | `90 / -40` → `90.00° / -40.00°` | 转向后重新 `active=false` |
| `annihilator` | 2,774,000 | 3 / 2 | 8 | `0.00° / 0.00°`，`active=false` | `30 / -25` → `30.00° / -25.00°` | 过滤 2 块零厚度平面盒；2,774 t 底座亚毫米稳态 |
| `waveforce_tower` | 10,000 | 3 / 2 | 1 | `0.00° / 0.00°`，`active=false` | `-30 / -15` → `-30.00° / -15.00°` | 兜底盒接地稳态并重新休眠 |
| `tow` | 50 | 3 / 2 | 1 | `0.00° / 0.00°`，`active=false` | `45 / -20` → `45.00° / -20.00°` | 50 kg 轻载稳定不炸飞并重新休眠 |
| `mortar` | 50 | 3 / 2 | 1 | `0.00° / -70.00°`，`active=false` | `TargetYaw=45`→`45.00°/-70.00°`；`aim 45 -45`→`45.00°/-45.00°` | 非零初始仰角 `-70°` 无弹跳；支持 `TargetYaw` 转向 |
| `type_63` | 450 | 3 / 2 | 5 | `0.00° / 0.00°`，`active=false` | `10 / -30` → `10.00° / -30.00°` | 2 轮+车轴+2 尾撑驻锄稳态落地；偏航限位 `±15°` |
| 拒绝门回归 | — | — | — | `m_1a_2`、`turret_wreck` | 召唤首 tick 即丢弃 | 均 `Test failed`，无刚体泄漏 |

> 其余 9 款固定炮台尚待客户端目视与实弹手测；迫击炮/陶氏/63 式的牵引推动、驻锄旋转与开火反冲手感待实机继续微调。

> **以下 §0.1～§0.3 是 M0 历史检查点原文**（2026-12-22），其中"所有载具不可用/刚体数 0"只描述 M0 当时状态；B1-Mk42 的根刚体历史结果见 §0.0，三刚体原生炮塔阶段见 §0.0.1，当前四刚体含独立后坐滑台状态、改动与证据以 §0.0.2 为准。

### 0.1 M0 范围与结论（历史）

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

> **B1-Mk42 后读表说明：** 当前树无旧物理运行时；B1 只在 Mk42 根刚体上完成首版垂直切片（§0.0），因此 CORE/HULL 通用行仍标 `迁移中`，但证据列已换成 B1 的原生实现/实测结果，不能再按 M0 的“全空/全拒绝”理解。B2～B7 仍为 `待迁移`；任何行只有满足 §6.3 的实现+实机/自动证据且覆盖其全部范围才标 `已验证`。附录 B 仅 `mk_42` 从 `已停用（M0）` 改为 B1 根刚体验证范围，其余车型不变。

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

**B1-Mk42 后当前树快照（2026-12-22）：**

- `physics/` 现有 **99 个 `.kt`、23,786 行**：在 M0 97 个文件上新增 `StaticTurretPhysicsSpec.kt`、`VehiclePhysicsLifecycleEvents.kt`，并重写 `VehicleBody.kt`/`VehiclePhysics.kt`；其余 M0 保留的纯数学/DTO 未变。测试目录由 6 个 `*Test.kt`/29 测增加为 **7 个/33 测**。
- 源码级旧 Spark 1.x API / 旧 `PhysicsVehicle`、`SkipDefaultPawn` 标记引用 **0**；`MIGRATION-TODO(...)` 仅剩非 B1 范围的合法占位；B1 的缺口以 §0.0 表为准，不以 TODO 字符串是否删除判断能力完成。
- 当前验证到：**Mk42 可真实生成并持有服务端原生根刚体，可静置/休眠/唤醒/受力/销毁；客户端可进入炮手视图与看到模型，不建刚体。** 客户端与专用服基线日志里的轮式等无关 rigid body 是其他模组/VS 的基线活动，不是 SBW 载具迁移结果；SBW 自有的 B1 原生体仅 `sbw_b1_mk42_root` 一个。

## 3. 能力台账

> 约定：旧锚点列是**定位入口**，不是完整调用图；块开工时必须用“展开到方法/字段”规则（§6）检查其全部调用方。初始状态全部 `待迁移`、证据均为 `—`。

### 3.1 跨子系统接入与生命周期（CORE）

| 编号 | 能力 / 旧锚点 | 初始处置 | 目标归属（待实现） | 状态 | 验证证据 | 初排 |
| --- | --- | --- | --- | --- | --- | --- |
| CORE-01 | 模型识别、准入与扩展：`VehiclePhysicsRegistry`、`VehiclePhysicsAllowlist`、`GroundVehicleAllowlist`、`TrackedPhysicsAdmission`、`Physics.Model`/`EngineType` 推导、`RegisterVehiclePhysicsEvent` | 重写适配 | SBW 内新分派；保留公开模型枚举、JSON 覆盖、注册事件与附属模组扩展点 | 迁移中 | 2026-12-22 B1-Mk42：`StaticTurretPhysicsPolicy` 精确单 ID 白名单 + FIXED 校验；`supportsPhysics/supportsPhysicsType` 只认 Mk42，`isAvailable=true` 不再被容器当全局放行。其余车型/通用准入仍待 B7。证据 §0.0 | B1 |
| CORE-02 | 车体创建与销毁：`VehicleBody.create/place/reset/close/closeNow/closeAsync`、`closeInProgress/closeNeedsRetry`、`retryFailedCloses`、`closeVehicles`、`onLevelLoad`、失败装配标记 | 原生重写 | 每台车独立原生刚体/关节所有权，物理线程操作；异步关闭与重试按新核心重做 | 迁移中 | 2026-12-22 B1-Mk42：`VehicleBody.createServer` 服务端独占原生根体；地形就绪后离世构建/物理线程 `attachBody`；`onPostPhysicsTick` 回读；`remove`/leave/unload 幂等 detach。实测 attach/detach entity146/153，多次重进可重建；通用多车型/崩溃重试未做。见 §0.0/`build/b1-lifecycle.log` | B1 |
| CORE-03 | 输入捕获与排序：`localInput/serverInput/serverMouseInput`、`DriveFrame`、`VehicleInputTiming`、`VehicleLatencyWindow`、`sampledInput`、`acknowledgeSolvedInput`、`DriveFrame.mode/awake/brake/engineActive` | 重写适配 | 保留游戏线程采样、序列号/延迟语义，驱动新后端；不能直接搬旧线程状态机 | 迁移中 | 2026-12-22 B1-Mk42：固定炮台无行驶输入；`localInput/serverInput/serverMouseInput` 保持空，`control` 不执行旧 `travel()`；鼠标直接瞄准走原 `TurretAngleMessage` 与逻辑 `tickTurrets`，不接物理驱动/时序队列。 | B1 |
| CORE-04 | 每步管线：`preStep/prepare/afterSolve`、`installStepHooks`、`onArticulationSolved`、`notifySnapshotReady`、`VehicleSnapshotCadence`、`PhysicsStepProgress/SubstepStamp` 旧依赖 | 原生重写 | 新核心步进前后钩子 + 固定 60 Hz 步长契约；确认服务端/客户端各自职责 | 迁移中 | 2026-12-22 B1-Mk42：原生 100 Hz 标称子步由 Spark 驱动；根体仅用 `onPostPhysicsTick` 做已完成步回读，不建新步进框架、不恢复旧 `PhysicsStepProgress`；`VehicleSnapshotCadence` 仍未接入。过载慢放接受，不补帧。 | B1 |
| CORE-05 | 外力入口：`VehiclePhysics.impulse/angularImpulse/explosion/fireRecoil/applyExternalRecoil`、`TreeImpulseEvent`、`VehicleBody.impulse/angularImpulse/fireRecoil` | 原生重写 | 根刚体原生 apply impulse/torque；物理后坐滑台部分另见 `GUN-08` | 迁移中 | 2026-12-22 B1-Mk42：五入口均转根体物理线程任务；实测 500000 N·s 纵向抬升/落回与横向滑移再休眠、角速度注入唤醒、真实 `Main` GunData 经 `fireRecoil` 在炮口施加根反冲（queued=true，根体位移/转动）。仅根体，无滑台/偏心炮塔串；`explosion` 仅有公式接线未实机爆点验证。证据 §0.0/`build/b1-root-smoke.txt` | B1/B2 |
| CORE-06 | 姿态/速度查询：`isManaged/hasBody/currentVelocity/currentAngularVelocity/currentRotation/isGrounded/hasGroundDrive/hasBody`、`interpolatedWorldPosition`、`displayKmh/speedBlocksPerTick`、`supportsPhysics`、`shouldSuppressVanillaTeleport` | 重写适配 | 从新后端快照/双精度位姿读取，保留实体调用方语义 | 迁移中 | 2026-12-22 B1-Mk42：服务端有体时 velocity/angular/rotation/grounded/diagnostic 读回最新原生样本；`grounded` 以接触或已休眠作接地近似；`displayKmh/speedBlocksPerTick` 为根体速度绝对值；`interpolatedWorldPosition` 继续用实体 `xo/x` 的既有 partialTick lerp。通用语义仍待补齐 | B1 |
| CORE-07 | 服务端快照与客户端呈现：`VehicleSnapshotTimeline`、`VehicleSnapshot`、`present`、`acceptSnapshot`、`observeDraw`、`advancePresentation`、`renderSnapshot/renderState`、`enqueue/drainInboundSnapshots`、`managesAirRender`、`presentedTickStartRigid` | 重写适配 | 保留服务端权威、客户端纯呈现/插值；继续输出 `RigidState`/`VehiclePhysicsRenderState` 结构供渲染/HUD | 迁移中 | 2026-12-22 B1-Mk42：按用户决定不建自定义根体快照/序号/时间戳/缓冲；服务端 20 Hz 原版实体位置 + `BODY_Q*` 四元数同步，客户端无刚体，`Mk42Entity.usesQuaternionBody=true` 走既有 `physicsRotationO→current` slerp；解锁 `lerpTo/handleClientSync`，一 tick 跟踪+partialTick。客户端实机进入炮手视图/外部模型已验；旧 timeline API 仍空置。 | B1 |
| CORE-08 | 存读档与重连：`save/load/join`、`VehicleSnapshotCadence`、实体 NBT 中物理相关字段、服务器重启后恢复/重建 | 重写适配 | 新核心不序列化 Bullet 对象；仅持久化原有可恢复状态并重建装配；确认旧存档兼容边界 | 迁移中 | 2026-12-22 B1-Mk42：`save/load` 不写原生对象；实体原版 NBT（含 `BodyQ*`）保存姿态，重启加载 Mk42 时从实体重建根体，曾在专用服重启后看到自动重新 attach；卸块末子步、读档损坏、旧车存档整体迁移与崩溃重连未保证。 | B1/B7 |
| CORE-09 | 碰撞事件与伤害：`onResolvedContact/ContactSnapshot`、`VehicleImpact`、`impacts`、`reportHullImpacts`、`onBodyEvent/onCollideProcessed`、`handlesAirImpacts`、碰撞冲量阈值 | 重写适配 | 新核心原生接触/事件回传；保留实体伤害/撞击音频等消费方；空中的分类见 `AIR-07` | 迁移中 | 2026-12-22 M0 起的空桥保持不变；B1-Mk42 原生接触只驱动力学/接地采样，不直接扣血或产生旧 `VehicleImpact`，原版伤害仍走原逻辑。原生接触→伤害/音效桥待后续。 | B1 |
| CORE-10 | 旧标记接口：`VehicleEntity`、`TurretWreckEntity` 的 `PhysicsVehicle`、`SkipDefaultPawn`；旧 `BodyRuntime`/`PhysicsJoints` 调用 | 废止 | 旧标记为 1.4.8 发现机制残留，2.0.0 无对应符号；已删除两处 supertypes，不保留假接口/无需替代标记；准入改由显式门面门控 | 已验证 | 2026-12-22 M0：两实体移除旧 import/supertype，compileKotlin/compileJava 通过；源码旧标记 0；运行不再由旧标记发现或驱动 | B1 |
| CORE-11 | 诊断与调试面：`diagnostic()`、`observeStability/stabilityObservation`、`debugSupportSummary`、碰撞/地形调试输出、`SbwTestCommand` | 待定 | 保留诊断能力的最小集合，逐项决定迁移或废止；`MIGRATION-TODO` 不得留到收尾 | 迁移中 | 2026-12-22 B1-Mk42：`diagnostic` 返回服务端根位姿/速度/active/grounded/status/box数/质量；`/superbwarfare sbwtest physics status / impulse / angular / recoil` 为 OP 根体诊断；`observeStability/stabilityObservation` 仍空。旧 debug 服务仍不可用。 | B1/B7 |
| CORE-12 | 甲板/外部世界耦合：`DeckMotion.attachHull`、`VsVehicleBridge`、`VsVehicleEvents`、`VehicleShipReaction`、甲板/船体同步、`VehicleDeckSpace/Sync` 外部调用 | 待定 | 无 Valkyrien 时保持安全退化；有集成时用新核心提位姿/速度；不得因物理换核破坏甲板承载逻辑 | 迁移中 | 2026-12-22 M0：VsVehicleBridge/旧 hull 事件 hook 删除；DeckMotion 纯速度场/grip 保留；DeckMotionTest/VehicleDeckSpaceTest/VehicleDeckSyncTest 共 17 测通过；新旧核心甲板提位姿尚未接入 | B1/B5 |

### 3.2 根刚体、碰撞与表现（HULL）

| 编号 | 能力 / 旧锚点 | 初始处置 | 目标归属（待实现） | 状态 | 验证证据 | 初排 |
| --- | --- | --- | --- | --- | --- | --- |
| HULL-01 | 碰撞形状：`resolveLocalCollisionParts`、`compoundBoxShape`、`CollisionPart`、`OBB`→本地盒、`FallbackHullSize/Center`、缺省碰撞盒、炮塔/机翼等子体碰撞归属 | 原生重写 | 车体碰撞盒挂根刚体，可动子体碰撞盒挂各自刚体；常规子体自碰撞走同 owner/零组过滤，例外才管理 ignore | 迁移中 | 2026-12-22 B1-Mk42：仅 Mk42 的 `obb_body` 绑定四盒→`CompoundCollisionShape` 四子盒挂根体（含旋转/居中）；旧通用 resolver 不恢复；`obb_turret`/`obb_barrel` 未进动力学体，仍是显示/既有命中 OBB。实测原生体 4 boxes。证据 §0.0 | B1 |
| HULL-02 | 质量、惯量与重心：`VehicleMassPlan`、`centerOfMassOffset`、`mass`→kg、`half/localCenter/pivot`、`MassFraction` 分配 | 重写/复用数学 | 根刚体质量惯量按新质量计划分配；保留质量闭合校验，降级后的质量分配规则写决定 | 迁移中 | 2026-12-22 B1-Mk42：单根体用总重 61,400 kg；`NativeHullPlan.fromBindBoxes` 用四盒体积加权质心得 `(0,0.2038,0)`，作为 Bullet 原点并换算回实体根位姿；惯量由 Bullet 对 compound 自动计算，尚未做炮塔/炮管质量拆分或真实惯量标定。 | B1 |
| HULL-03 | 刚体材质与休眠：摩擦、弹性、线性/角阻尼、重力、CCD、休眠阈值、`activate`/唤醒 | 原生重写 | 新 `PhysicsRigidBody` 原生参数；外力/伺服时显式唤醒策略由 SBW 决定 | 迁移中 | 2026-12-22 B1-Mk42：`StaticTurretPhysicsProfile` 写原生 friction1.2/restitution0/linearDamping0.05/angularDamping0.2/sleep thresholds0.05,0.05/CCD0.2,0.08/world gravity-9.81；实机静置后 `active=false`，冲量后唤醒再休眠。无旧扶正/稳定力矩；通用材质计划未做。 | B1 |
| HULL-04 | 位姿与枢轴：`publishHullPose`、`applyHullPose`、`center/origin`、`initial RigidState`、`PreserveEntityAngles`、`VehiclePoseGuard`、客户端实体表现 | 原生重写 | 双精度位姿与实体表现解耦；固定炮台原朝向保留语义按真实模型检查 | 迁移中 | 2026-12-22 B1-Mk42：物理线程 `onPostPhysicsTick` 读 Dp 位置/四元数、Dp 速度；Main 线程每个服务端 tick 在 `baseTick` 写回实体 `setPos`/`physicsRotation`；根→实体用固定 COM 偏移逆变换；客户端 `BODY_Q*`→`physicsRotationO/current`→partialTick slerp，`Mk42Entity.usesQuaternionBody=true` 覆盖模型/相机/骨骼 OBB。极端角冲量下客户端看到四元数翻转；未做 `PreserveEntityAngles` 等通用策略。 | B1 |
| HULL-05 | 碰撞组与 owner：`PhysicsHost owner`、`collisionGroup`、`collideWithOwnerGroups`、与地形/其他载具/抛射物/可推动物体碰撞；同 owner 不相撞、例外 ignore 管理 | 原生重写 | 每台车/装配共用稳定 owner 与明确碰撞掩码；不得依赖旧 `CollisionGroups` 数值或默认规则 | 迁移中 | 2026-12-22 B1-Mk42：原生体显式 `collisionGroup=Spark PHYSICS_BODY`，`collideWithGroups=TERRAIN or PHYSICS_BODY`；无 `PhysicsHost owner`，未接玩家/生物、其他载具或抛射物碰撞；实机仅验证地形支撑/滑移/休眠。 | B1 |
| HULL-06 | 地面支撑与稳定辅助：`GroundDynamicsControl`、`stabilizeGroundAngularVelocity`、`VehiclePoseGuard`、`GroundVehicleLayout`、根刚体扶正/阻尼/防倾 | 允许降级 | 简化到原生力/力矩/稳定约束；按固定炮台先验证再轮式/履带复用，不追求旧自定义求解保真 | 迁移中 | 2026-12-22 B1-Mk42：有意不移植旧 StaticTurretSpec 扶正力矩；原生摩擦/阻尼使平台静置稳定。强 `angularImpulse(20,0,3)` 实验可把根体掀飞翻滚并落地倒置后休眠，B1 不做翻正；普通纵向/横向冲量保持近直立。轮式/履带未开始。 | B1/B4 |
| HULL-07 | 接地/睡眠/唤醒稳定性观测：静置落地、受冲量、休眠后外力唤醒、跨卸载重启；`VehicleMotionWindow`、稳定观察 | 原生重写 | 新后端的静置/受扰/重启门槛与诊断 | 迁移中 | 2026-12-22 B1-Mk42：实机量化静置位置/速度、上行冲量抬升落回、横冲量滑移摩擦停住、休眠后原力唤醒并再休眠；样本见 `build/b1-root-smoke.txt`。接地为接触/休眠近似；`observeStability/stabilityObservation` 仍 null；chunk unload detach 由事件实现但自动 smoke 未单独观测，仅 remove/kill detach 证实。 | B1 |
| HULL-08 | 特殊刚体交互：爆炸/撞击推动、可推动实体、甲板承载、水下/浮力对根体、抛射物反作用 | 待定 | 逐项在对应域登记；外力统一走 `CORE-05`，船体浮力见 `SHIP-01` | 迁移中 | 2026-12-22 B1-Mk42：仅根体承受 API 冲量/角增量/爆炸公式冲量/炮口反冲；没有炮塔/炮管撞击接触、甲板承载耦合、浮力或抛射物反作力。DeckMotion 仍是旧纯数学。 | B1/B5 |

### 3.3 炮塔、炮管、后坐与稳像（GUN）

| 编号 | 能力 / 旧锚点 | 初始处置 | 目标归属（待实现） | 状态 | 验证证据 | 初排 |
| --- | --- | --- | --- | --- | --- | --- |
| GUN-01 | 炮塔偏航旋转副：`GunMountAssembly` yaw link、`ArticulationSpec(turret)` 轴/上下限/连续/初始 yaw/pivot/安装朝向 | 原生重写 | `hull→turret` 单自由度 `New6Dof`；显式原生六轴配置并实测方向/符号/限位 | 迁移中 | 2026-12-22 Mk42：`hull→turret` 仅放开 Y，`YXZ` 顺序，原生伺服目标/限位符号映射完成；超平坦实测连续偏航到 120°/240°/360°，见 §0.0.1。通用安装倾角/多炮塔未做。 | B2 |
| GUN-02 | 炮管俯仰/摇架旋转副：cradle link、安装俯仰/横滚、`mountPitchRad/mountRollRad`、上下限、初始 pitch | 原生重写 | `turret→trunnion` 单自由度 `New6Dof`；核对 XYZ 角方向与物理角速度符号 | 迁移中 | 2026-12-22 Mk42：第一版 `turret→cradle` 偏航/俯仰已验证（详见 §0.0.1）；现有独立耳轴后 `turret→trunnion` 仍只放开 X，`aim -45 -30` 稳定 -45.0000°/-29.9253°，峰值约0.08°残余低头误差；安装倾角、通用多炮塔未做。见 §0.0.2。 | B2 |
| GUN-03 | 后坐滑台移动副：`recoil link`、`BarrelRecoilSpec.axis/maxStrokeM`、后坐位移/速度、限位与回位 | 原生重写 | `trunnion→barrel` 独立 prismatic `SliderJoint`；核对平移轴方向、行程限位与实测世界位移 | 迁移中 | 2026-12-22 Mk42：独立 `SliderJoint`（旋转帧使轴对齐耳轴局部 Z）与回读接入；`aim -45 -30` 后实测位移向量 `(0.33057,-0.26438,-0.32984) m`，与耳轴 `-Z` 向后轴夹角约 `0.143°`，横向误差 `0.00134 m`；峰值采样 `0.53662 m < 0.55 m`。仅 Mk42 主炮、无通用 `BarrelRecoilSpec` 接线。见 §0.0.2。 | B2 |
| GUN-04 | 后坐复进弹簧/阻尼：`stiffnessNPerM/recoilDampingNsPerM/returnDampingNsPerM/preloadN/maxForceN`、回弹能量 | 原生重写 | 受控力对/原生 spring；实测刚度、阻尼、稳定回位、预压与回返能量 | 迁移中 | 2026-12-22 Mk42：仅对称线性弹簧阻尼作用在耳轴—炮管之间，k=360000 N/m、c=38000 N·s/m；直线/仰射击发后均收敛回静下原位、根速近零。无预压/重力补偿，仰射 -30° 静下垂约 11.7 mm；无非对称回程阻尼、最大复力或通用数据接线。见 §0.0.2。 | B2 |
| GUN-05 | 炮塔/炮管/后坐/配重质量惯量：`turretMassKg/cradleMassKg/recoilMassKg`、`balanceProp`、质量计划、质心 | 复用数学/适配 | `VehicleMassPlan` 分配新刚体质量惯量；保留质量闭合校验 | 迁移中 | 2026-12-22 Mk42：四刚体显式拆为车体90%、炮塔8%、耳轴0.6%、炮管1.4%，55,260/4,912/368.4/859.6 kg 闭合 61,400 kg；沿用原2%炮械份额内30%/70%的旧约定，盒体质心分别重定位。通用 `VehicleMassPlan` 接线未做。见 §0.0.2。 | B2 |
| GUN-06 | 瞄准驱动：`turretYaw/barrelPitch` 目标、`maxRateRadPerS/maxAccelRadPerS2/maxTorqueNm`、`TurretArticulationController`、`TurretServo`、`articulationEnabled/servoForce/massFraction`、部分物理速率限制 | 允许降级 | 原生 servo/motor + SBW 内所需限速/限力；`TurretServo` 等纯数学可复用；不再保留旧加权行状态机 | 迁移中 | 2026-12-22 Mk42：不经参考轨迹/PD，直接设置原生伺服 `MaxMotorForce`(200k/350kN·m)、`TargetVelocity`(40°/s)、`ServoTarget`，`syncAim` 下发逻辑目标；超平坦多目标与限位实测，见 §0.0.1。通用加速度限制、稳像前馈与全车型未做。 | B2 |
| GUN-07 | 炮塔输出：`GunMountState`、`ArticulationRenderState`（yaw/pitch/recoil/recoilVel/recoilBone/blockedDirection）、`baseMotion/gunMountState/hasRecoilSlide`、客户端炮塔/炮管/后坐插值 | 重写适配 | 从新关节读取/换算为原输出字段；`recoilBone` 驱动动画，保持渲染与瞄准消费方可读 | 迁移中 | 2026-12-22 Mk42：服务端从真实父子刚体四元数提取 yaw/pitch、从耳轴/炮管真实位置与耳轴朝向读取滑台行程/速度并写入主炮塔、`TURRET_STATES` 与 `ExtraTurrets`；客户端只读同步角/行程/速度并插值。手写动画资产未改，`barrel` 骨骼按当前俯仰旋转后的位移向量虚拟耳轴滑移，开火片段让位；堵转方向/通用参数未输出。仅代码与无头实测，未真实客户端目视。见 §0.0.2。 | B2 |
| GUN-08 | 开火物理后坐路由：`VehiclePhysics.fireRecoil`、`drivesRecoilSlide`、`hasPhysicalBarrelRecoil`、`WeaponRecoilFormula`、`applyExternalRecoil`、`useExplicitImpulse/recoilImpulseNs/recoilFactor/recoilScale/ExplosionScale`、根体反冲与滑台分配 | 重写/复用公式 | 物理后坐按新串链施加到 recoil 刚体，车体反作用由约束自然产生或显式补充；必须验证炮口动画与实际滑台一致 | 迁移中 | 2026-12-22 Mk42：`fireRecoil/applyExternalRecoil(strokeBarrelSlide=true)` 复用 `WeaponRecoilFormula` 后把整发冲量经 `submitRecoilImpulse` 施加于后坐炮管实时世界炮口，约束串链传到耳轴/炮塔/车体；其余才回退根体。真实 Main GunData 诊断 queued=true，直线与 -45°/-30° 实测回到原位。仅主炮、仅诊断不生成真实弹丸，通用 `RecoilFactor` 分级/外部高级参数留后。见 §0.0.2。 | B2 |
| GUN-09 | 稳定器与伺服前馈：`StabilizerType`、`aimGuns(worldAimDir/stabilizerType)`、`TurretServo`、`syncAim`、`VehicleEntity` 世界瞄准→安装系 IK、炮管/炮塔陀螺补偿、MM 前馈参考 | 重写（保留游戏性） | SBW 内部前馈/稳像适配；不可随“全部可降级”删除，不复刻旧物理稳像器全部内部实现但必须实测稳像效果 | 已验证 | 2026-12-23：在 SBW 内独立实现 Spring2 原生伺服 ERP 超前前馈 `ServoFeedforward`（`leadSteps(jointErp) = 1 / ERP` + `advance` / `sampledTarget`）与 100 Hz 稳像解算器 `TurretStabilizerMath`（步首/一步姿态外推差分求解含三维耦合的精确前馈速率），接入 `TurretMountModule.onPrePhysicsTick` 与 `VehiclePhysics.syncAim` 并全程保持原生位置伺服 `setServoEnabled(true)`（含限位裁剪与休眠死区，支持嵌套子炮塔）；单测 `TurretStabilizerMathTest` 5 测通过（13 套件 / 75 测）；隔离服 70 t `m_1a_2` RCON 实测停机稳像真休眠（`active=false`）、满速原地中心急转 `+72.49°` 期间稳态误差 **`0.00°`**（全过程最大方位 `0.02°` / 俯仰 `0.00°`）、冲上两格台阶车体抬头 `10.47°` 时世界俯仰误差 `0.02°`（抬头 `14.88°` 贴合 `+9°` 机械止挡稳停在 `+8.98°` 零抖动） | B3 |
| GUN-10 | 阻挡/堵转反馈：`turretBlockedDirection`、`barrelBlockedDirection`、炮塔撞墙/卡滞、外力使炮塔被推动、无乘员时自由偏转 | 允许降级 | 原生接触/限位/外部力矩下的可接受表现；明确哪些旧精确堵转检测/方向反馈降级 | 待迁移 | — | B2 |
| GUN-11 | 炮塔归属与分支：`TurretMechanism`、主/副炮塔哪些有物理刚体、`mainTurretRuntime`、无炮塔/`articulationEnabled=false`/无炮管/无后坐配置、无人控制与 AI/远程瞄准 | 重写适配 | 明确每个配置的物理串链长度与输出；禁止只迁主炮塔后副炮塔/无炮塔车型静默缺失 | 待迁移 | — | B2 |

### 3.4 轮式、悬挂与起落架（WHEEL / GEAR）

| 编号 | 能力 / 旧锚点 | 初始处置 | 目标归属（待实现） | 状态 | 验证证据 | 初排 |
| --- | --- | --- | --- | --- | --- | --- |
| WHEEL-01 | 轮位/悬挂几何解析：`GroundVehicleLayouts`、`GroundVehicleLayout`、`WheelStationSpec`、`SideSuspensionSpec`、`WheelRole/WheelSide`、`steerable/driven/rigidSuspension`、`contactRadius` | 复用数学/适配 | 保留 SBW 布局解析；输出新后端轮轴/悬挂锚点，坐标系变更须实车核对 | 迁移中 | 2026-12-22 `sodayo_pick_up`：`VehiclePhysics.planWheeled` 复用 `GroundVehicleLayouts.resolve` + `bindCubes`/`bindPivotData`，还原至载具根坐标系并与 `CenterOfMassOffset` 对齐，实车四轮位与视觉模型吻合（单测 `WheeledPhysicsSpecTest` + 隔离服实测）。其余轮式车待扩面。 | B4 |
| WHEEL-02 | 轮质量与惯量：`VehicleMassPlan.wheeled`、`wheelMassFraction`、`ground/wheeled` 质量分配 | 复用数学/适配 | 新刚体质量惯量闭合；简化路线下的轮体质量保留/调整写决定 | 迁移中 | 2026-12-22 `sodayo_pick_up`：总重 `3,000 kg` 按 `VehiclePhysicsSettings.WheelMassFraction=0.08` 闭环拆分为车体 `2,760 kg`（92%）+ 4 独立轮各 `60 kg`（总计 8%），采用低质心 `CenterOfMassOffset=[0,-0.481,0.563]` 防急转侧翻。 | B4 |
| WHEEL-03 | 悬挂：旧 `PRISMATIC` 悬架小车/`WheeledTreeRuntime`；`SuspensionEnabled/TravelUp/Down/Frequency/CompressionDamping/ReboundDamping/AntiRoll/MaxForce/MaxSupportAcceleration/CompressionVelocityLimit/SideOffset/VisualScale/VisualMaxOffset`、逐部位覆盖、`RigidSuspension` | 允许降级 | 轮体/悬挂 prismatic + 原生 spring/damping 或普通力；保留刚性悬挂禁用弹性调参语义；不再要求旧加权点行 | 迁移中 | 2026-12-22 `sodayo_pick_up`：4 个原生 `New6Dof`（`RotationOrder.XZY`）平动 Y 启用 Bullet 隐式弹簧（复用 `GroundSuspensionResolver` + `staticWheelLoads`）+ 车体防倾杆力矩；实测静置离地 `y=-59.989`（误差 1.1 cm）、四轮全接地、无弹跳抖动；硬性悬挂与其余车型待扩面。 | B4 |
| WHEEL-04 | 转向与轮转驱动：旧转向 revolute/转向电机、`WheelDriveTorque/WheelSteeringAngle/WheelSteeringForce/MaxSteeringTorque`、`WheelDrive`、轮 spin/制动 | 允许降级 | 转向 revolute/原生 motor，轮转 motor + 制动；确认每个轮位驱动/从动/转向正确 | 迁移中 | 2026-12-22 `sodayo_pick_up`：前轮 `ANG_Y` 原生伺服 + 阿克曼几何 + 随速限幅（实测左转 L0 29.2° / R0 23.7°，后轮锁定 0°），后轮 `ANG_X` 自由滚动速度马达承担后驱与四轮制动/驻车（实测前进 13.7 m/s、倒车 -8.15 m/s、刹停 0.001 m/s）。 | B4 |
| WHEEL-05 | 轮胎接触与摩擦：旧点行/加权摩擦组、`TireLongitudinalStiffness/TireLateralStiffness`、`WheelTyreFriction/WheelLateralFriction/WheelCorneringGripShare`、滚动阻力、`WheelAcceleration/WheelBrakeDeceleration` | 允许降级 | 原生接触摩擦 + 简化外环驱动；**不得与新方案叠加两套轮胎力模型**；逐参数说明保留/降级/不用 | 迁移中 | 2026-12-22 `sodayo_pick_up`：独立 `CylinderCollisionShape(AXIS_X)` 原生 Bullet 摩擦（直读 `VehiclePhysicsSettings.WheelTyreFriction=1.18`）+ `slewSurfaceSpeed` 速度推进 + 滑行滚动阻力，未叠加第二套轮胎力模型；急转侧倾 < 1°、直线行驶稳定。 | B4 |
| WHEEL-06 | 地面动力链：`GroundEngine`、`GroundTransmission`、`GroundTransmissionConfig/Resolver`、`RunningGearSpin`、档位/RPM/倒车/空挡/驻车/发动机开关/能量消耗 | 复用数学/适配 | 领域数学保留；输入改为新后端轮速/车体速度，输出仍进驱动与 `VehiclePhysicsRenderState.gear/engineRpm` | 迁移中 | 2026-12-22 `sodayo_pick_up`：复用 `GroundTransmission`（6 前进/2 倒挡实测 1→2→3 挡与 R1 挡自动切换、RPM 随车速变化）与 `GroundEngine`（能量消耗/引擎音效/损坏断电）。 | B4 |
| WHEEL-07 | 驾驶控制：`VehicleControlMode`、油门/制动/转向、键盘/鼠标/AI/遥控输入、`localInput`/`serverInput`、`DriveFrame` 字段、`control`/`velocityChanged` 与原版移动保护 | 重写适配 | 保留输入优先级/网络/客户端预测边界；新物理正式接管时不得同时让原版 move 改车体 | 迁移中 | 2026-12-22 `sodayo_pick_up`：`VehiclePhysics.serverInput` 接入 WASD + Space 制动 + 喇叭位，无乘员自动驻车；隔离服通过 `/superbwarfare sbwtest physics drive` 验通前进/倒车/转向/制动，待客户端手测驾驶手感。 | B4 |
| WHEEL-08 | 轮式输出：`WheelRenderState(suspensionTravel/steeringAngle/spin/grounded/steerable)`、`grounded`、轮式 HUD/音效/动画消费；`captureRunningGear` | 重写适配 | 新后端输出同语义状态，注意符号/单位/角度插值；实车验证视觉轮位与物理接触一致 | 迁移中 | 2026-12-22 `sodayo_pick_up`：服务端每步由父子四元数回读 4 轮悬挂压缩、阿克曼转角、去转向连续展开滚动角与接地状态，每 tick 经 `VehiclePhysicsStateMessage` 同步到客户端 `VehiclePhysics.renderState` 与速度缓存（供 `GeoVehicleRenderer` 与 HUD 消费），待客户端目视验收。 | B4 |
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
| TRACK-05 | 局部地形网格/坡道：`TrackedTerrainMeshPlanner`、`TrackedTerrainMeshProxyRuntime`、`TrackedTerrainSurface/Types/Region/Tiles`、`SupportedRampMesh`、`TrackedLocalTerrainController`、`TrackedTerrainCollision`、`Physics.BulletRamps/Physics.Tracked` 旧路径 | 废止旧 mesh 拟态 | 不再迁入局部三角网格/自动建坡；履带接地改按 Spark 2.0 原生接触 + 平滑高度场重建 | 待迁移（旧 mesh 已移除） | 2026-12-22 合并 `4aa1212831` 时删除整套生成/表面/瓦片/调试网格及 `BulletRamps`/`Terrain` 接线，未移植上游旧栈修复；`gradle test --offline` 7 套件/38 测通过（§0.0.3） | B6 |
| TRACK-06 | 履带几何与动画：旧 `TrackedBeltChain`/`TrackedClosedBelt*`/`TrackedRunGeometry`/`ClosedTrackLoopSolver`/`TrackedModelMarkers`/`tracked/belt/**` 与渲染路径；新公共 `physics.geometry`、`physics.belt` 复用 | 待定（复用几何优先） | 包络/节布局/相位/垂度先复用已验证公共层；旧 `TrackedBeltLayout`/`TrackedBeltState` 等逐项标为委托或保留渲染专用；输出 `TrackedRenderState` 的节/轮/履带相位 | 待迁移 | — | B6 |
| TRACK-07 | 履带输出与调试：`TrackedRenderState`、`TrackedSideRenderState`、`WheelRenderState`、`leftTravel/rightTravel/leftForce/rightForce/leftTrackPhase/rightTrackPhase`、`TrackedCollisionDebug`、`trackedDebugTarget/terrainDebugMesh*`、履带音效/扬尘客户端消费 | 重写适配/部分待定 | 新输出必须保留视觉所需字段语义；调试设施按 `CORE-11` 决定保留最小集合 | 待迁移 | — | B6 |
| TRACK-08 | 履带专属炮塔/武器机制：`TrackedVehicleSpec.turretMechanism`、`TurretMechanism`、`ArticulationResolver.barrelRecoil(trackedSpec)`、自动武器/装填或炮塔限制与普通 `GUN-*` 衔接 | 复用/适配 | 每台履带车的炮塔链仍按 GUN 原生实现；确认 `turretMechanism` 数据字段谁消费，未消费的写降级/废止决定 | 待迁移 | — | B6 |

### 3.7 地形、平滑高度场与攀爬（TERRAIN）

| 编号 | 能力 / 旧锚点 | 初始处置 | 目标归属（待实现） | 状态 | 验证证据 | 初排 |
| --- | --- | --- | --- | --- | --- | --- |
| TERRAIN-01 | 世界碰撞/地形查询换核：旧 `ExactTerrainBox`、`TerrainRegionSnapshot*`、`TerrainRevisionToken`、`sweepBody`、`SparkPhysics`、`TrackedTerrainAutoSampler` 的地形读取；新核心 `PhysicsWorld/PhysicsLevel`、`WorldSnapshot`、`PhysicsChunkManager` | 原生重写 | 全部地形读取改新核心快照/查询，保留局部坐标与线程约定；实车核对台阶/半砖/坡道/薄片 | 待迁移 | — | B1/B4 |
| TERRAIN-02 | **平滑高度场消费**：公共 `terrain.climb.LocalHeightField`（三轮平滑/双线性插值/接触公式）与 `TerrainSamples`（碰撞快照→高度函数）；SBW 轮式/履带/起落架实际接触或驱动路径 | 原生重写（必须真实消费） | 不得只把类放进公共层或只做单测。明确 SBW 中由谁构造/更新高度场、在哪个物理步消费、轮/履带/机轮如何读取；无 mesh 地形必须平滑生效 | 迁移中 | 2026-12-22：SBW 内抽出可复用 `physics/terrain/SmoothTerrainContact.kt`（逐刚体/逐车轮独占 `LocalHeightField(3)`、仅物理线程更新，接入 `onPrePhysicsTick` + `onCollidePre` + `onCollideProcessed`，含 A/B 法线符号翻转、穿透写回与硬软交界可爬台阶缓坡柔化）；单测 `SmoothTerrainContactTest` 6 测通过；隔离服 `sodayo_pick_up` 实测平滑越过草地→0.5 格石半砖→1.0 格整块石台阶（`y=-58.996`）。履带与起落架待接入。 | B4/B6 |
| TERRAIN-03 | 爬坡辅助：公共 `ClimbRange/ClimbWall` 与 SBW 现有 `ground/WallClimb`、`GroundDynamicsControl`、`TrackedContactDrive` 的爬坡/台阶辅助关系 | 待定/适配 | 四类照搬现状已锁定边界；SBW 接入时确定消费位置与降级项，不能仅类名相近就替换或另写一套；不顺手修公共层已锁定边界 | 迁移中 | 2026-12-22：`SmoothTerrainContact` 逐轮收集 `ClimbRange(bottomY, stepHeightM)` 并调用 `ClimbWall.find` 拦截超高立面；隔离服实测 `sodayo_pick_up`（`stepHeight=1.05m`）顺畅爬上 0.5m/1.0m 台阶并在 2 格石墙前 `z=22.084`（车头距墙 6 mm）稳停不穿墙。履带路径待后续接入。 | B4/B6 |
| TERRAIN-04 | 地形物理拟态资产：`TrackedTerrainMeshPlanner` 等旧网格/坡道物理、`BulletRamps` 设置、轮式 `WheeledTerrain` 比例坡道、`TrackedTerrainCollision` 私有地形组 | 废止旧拟态资产 | 旧网格/坡道/专用碰撞组全部删除；轮式/履带/起落架的地面感知改由 `TERRAIN-01/02` 新原生接触层与高度场消费，不再保留第二套 mesh 地形 | 旧拟态已移除；新接触待迁移 | 2026-12-22 合并时删除 `TrackedTerrainTypes`、轮式 `WheeledTerrain`、`BulletRamps`/`Terrain` 配置接线及 mesh 调试包（§0.0.3） | B4/B6 |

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
| 履带参数 | `Tracked`（原 `BulletRamps` 键已随旧 mesh 地形移除） | TRACK-01～08、TERRAIN-04 | 待迁移 |
| 炮塔/后坐 | `ArticulationEnabled`、`ArticulationMassFraction`、`ArticulationServoForce`、`RecoilScale`、`RecoilFactor`、`ExplosionScale` | GUN-04～09、CORE-05 | 待迁移 |
| 空中 | `Air`（→`AirPhysicsSpec/AirPhysicsOverride`） | AIR-01～07、GEAR-01/02 | 待迁移 |

> 注：`SuspensionTravelUp` 等合并写法只为本表简写；逐字段展开时以源文件 `@SerialName` 原名为准。`Physics.Tracked/Air` 内部嵌套定义与 `AirPhysicsSpec`、`TrackedVehicleSpec`、`ShipPhysicsSpec`、`StaticTurretSpec`、`GearStationSpec/SkidSpec` 的每个字段同样按组销项。
>
> 2026-12-22 合并后补充：`VehiclePhysicsSettings.BulletRamps` 已从当前绑定删除，现有载具 JSON 中残留的 `BulletRamps` 数据不再参与任何建坡或物理；`TrackedVehicleDefinition.Terrain` 及嵌套 ramp 校验同步退场。未改任何 JSON 资源。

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
> **2026-12-22 M0 状态：** 下列 43 行曾全部改为 `已停用（M0）`——旧运行时已删，M0 时所有车型均无可用物理；服务端用真实实体 `hpj_11`（固定炮台）、`turret_wreck`（炮塔残骸）、`mk_42`（另一固定炮台）验证了生成即被拒绝并移除，不代表逐车型完成验收。
>
> **2026-12-22 B1-Mk42 更新：** 仅 `mk_42` 行改为 `B1 根刚体已验证（仅根体/逻辑炮塔）`：真实生成、服务端原生 `obb_body` 四盒根刚体、静置/休眠/冲量唤醒/销毁及客户端炮手视图均已测（§0.0）；炮塔/炮管仍是逻辑关节，B2 未完成。其余 42 行保持 `已停用（M0）`，本轮还用 RCON 复测 `hpj_11`、`mle_1934`、`annihilator`、`tow`、`turret_wreck` 均仍被拒绝。

| 载具 ID | 基线 EngineType / 原始特征 | 基线预期旧路径 | 主要能力组 / 目标块 | 状态 |
| --- | --- | --- | --- | --- |
| `bmp_2` | Track；Tracked+BulletRamps+Transmission；Turret 8/Wheel 16 | `AnimatedBeltRuntime` | TRACK + GUN + TERRAIN / B6 | 服务端 19 刚体 18 关节（14.6 t，12 悬挂负重轮 + 4 刚性诱导/主动轮 + 主炮塔 + 70 节/侧动画履带，7 射孔 `move_port1~7` 走运动学路径）已验证（真休眠 `y=-59.989`/原地转向 `+145.9°`/直线 `16.62 m/s`/刹停/主炮塔伺服/零泄漏，待客户端手测） |
| `bradley` | Track；同上；Turret 3/Wheel 16 | `AnimatedBeltRuntime` | TRACK + GUN + TERRAIN / B6 | 服务端 19 刚体 18 关节（12 悬挂负重轮 + 4 刚性诱导/主动轮 + 主炮塔 + 57 节/侧动画履带渲染）已验证（真休眠/原地中心转向 `+124°`/直线 `15.4 m/s` 边开边瞄/2 格台阶直爬与 3 格墙稳停/零泄漏，待客户端手测） |
| `m_1a_2` | Track；同上；Turret 3/Wheel 18 | `AnimatedBeltRuntime` | TRACK + GUN + TERRAIN / B6 | 服务端 25 刚体 24 关节（70 t，14 悬挂负重轮 + 4 刚性诱导/主动轮 + 嵌套 3 炮塔 `main`/`passenger`/`lmg`，`lmg` 无人自由阻尼 + 52 节/侧动画履带）已验证（真休眠 `y=-59.988`/原地转向 `+83.6°`/直线 `16.59 m/s`/3 炮塔伺服与 `lmg` 自由态切换/2 格台阶直爬与 3 格墙稳停/零泄漏，待客户端手测） |
| `plz_05` | Track；同上；Turret 2/Wheel 16 | `AnimatedBeltRuntime` | TRACK + GUN + TERRAIN / B6 | 服务端 21 刚体 20 关节（45 t，12 悬挂负重轮 + 4 刚性诱导/主动轮 + 嵌套 2 炮塔 `main`/`passenger`，`passenger` 无人自由阻尼 + 73 节/侧动画履带，行军锁接入物理速度）已验证（真休眠 `y=-59.988`/原地转向 `+100.6°`/直线 `16.62 m/s`/双炮塔伺服与自由态切换/零泄漏，待客户端手测） |
| `prism_tank` | Track；同上；Turret 1/Wheel 14 | `AnimatedBeltRuntime` | TRACK + GUN + TERRAIN / B6 | 服务端 17 刚体 16 关节（25 t，10 悬挂负重轮 + 4 刚性诱导/主动轮 + 主炮塔 + 79 节/侧动画履带）已验证（真休眠 `y=-59.991`/原地转向 `+167.2°`/直线 `16.68 m/s`/刹停/主炮塔伺服/零泄漏，待客户端手测） |
| `t_90a` | Track；同上；Turret 2/Wheel 16 | `AnimatedBeltRuntime` | TRACK + GUN + TERRAIN / B6 | 服务端 21 刚体 20 关节（47 t，12 悬挂负重轮 + 4 刚性诱导/主动轮 + 嵌套 2 炮塔 `main`/`passenger` + 49 节/侧动画履带）已验证（真休眠 `y=-59.988`/原地转向 `+92.5°`/直线 `16.67 m/s`/双炮塔独立伺服/零泄漏，待客户端手测） |
| `yx_100` | Track；同上；Turret 4/Wheel 18 | `AnimatedBeltRuntime` | TRACK + GUN + TERRAIN / B6 | 服务端 27 刚体 26 关节（100 t，14 悬挂负重轮 + 4 刚性诱导/主动轮 + 嵌套 4 炮塔 `main`/`passenger`/`laser_1`/`laser_2`，侧装近防炮过 ±180° 零折返 + 46 节/侧动画履带）已验证（真休眠 `y=-60.041`/原地转向 `+106.7°`/直线 `16.70 m/s`/4 炮塔含 `±195°` 伺服/2 格台阶直爬与 3 格墙稳停/零泄漏，待客户端手测） |
| `ztz_99a` | Track；同上；Turret 2/Wheel 16 | `AnimatedBeltRuntime` | TRACK + GUN + TERRAIN / B6 | 服务端 21 刚体 20 关节（55 t，12 悬挂负重轮 + 4 刚性诱导/主动轮 + 嵌套 2 炮塔 `main`/`passenger`，`passenger` 无人自由阻尼 + 79 节/侧动画履带与 4 托带轮支撑）已验证（真休眠 `y=-59.985`/原地转向 `+86.3°`/直线 `16.60 m/s`/双炮塔伺服与自由态切换/零泄漏，待客户端手测） |
| `a_10a` | Airplane；Physics.Air；Turret 1/Wheel 3 | `AirVehicleTreeRuntime` | AIR + GEAR + GUN / B5 | 服务端 4 刚体 3 关节（20 t, 17 盒机身 + 3 可收放前三点起落架轮 + 运动学机鼻吊舱 `nacelle` + `AirFlightModule`/`LandingGearModule`）已验证（停机真休眠 `y=-59.999, upY=1.0000, gear:3/3`/滑跑起飞 `y=-7.51, 43.40 m/s`/起落架收起 `gUp=true, dep=0.00`/侧倾滚转 `upY=0.2941`/零泄漏，待客户端手测） |
| `ac_130h` | Airplane；Physics.Air；Turret 4/Wheel 6 | `AirVehicleTreeRuntime` | AIR + GEAR + GUN / B5 | 服务端 7 刚体 6 关节（60 t, 50 盒机身 + 6 可收放前三点起落架轮 + 4 运动学侧炮 + 自动盘旋制导 `loiterActive` + `AirFlightModule`/`LandingGearModule`）已验证（停机真休眠 `y=-59.986, upY=1.0000, gear:6/6`/滑跑起飞 `y=-34.29, 38.83 m/s`/起落架收起 `gUp=true, dep=0.00`/受限横滚 `upY=0.8718`/零泄漏，待客户端手测） |
| `ju_87` | Airplane；Physics.Air；Turret 1/Wheel 3 | `AirVehicleTreeRuntime` | AIR + GEAR + GUN / B5 | 服务端 4 刚体 3 关节（5 t, 20 盒机身含轮裤遮轮裁剪 + 3 固定后三点起落架轮 + 运动学后射机枪 `main` + 俯冲啸叫 `HasStukaSound`）已验证（后三点上仰真休眠 `y=-59.968, upY=0.9794, gear:3/3`/滑跑起飞 `y=-31.32, 16.72 m/s`/侧倾滚转 `upY=0.0527`/零泄漏，待客户端手测） |
| `kv_16` | Airplane；Physics.Air；Turret 0/Wheel 4 | `AirVehicleTreeRuntime` | AIR + GEAR / B5 | 服务端 5 刚体 4 关节（200 kg, 14 盒机身含 90° 轴对齐起落架纵梁裁剪 + 4 固定起落架轮 + `AirFlightModule`/`LandingGearModule`）已验证（停机真休眠 `y=-59.998, upY=1.0000, gear:4/4`/滑跑起飞 `y=-33.01, 21.44 m/s`/侧倾滚转 `upY=0.3137`/零泄漏，待客户端手测） |
| `tom_6` | EngineType Tom6；Physics.Air；Turret 0/Wheel 4 | `AirVehicleTreeRuntime` | AIR（超轻型固定翼）+ GEAR / B5 | 服务端 5 刚体 4 关节（20 kg, 18 盒机身 + 4 固定刚性轻轮 + 视线随动 `FOLLOW_LOOK` + `AirFlightModule`/`LandingGearModule`）已验证（停机真休眠 `y=-60.001, upY=1.0000, gear:4/4`/滑跑起飞 `y=-31.44, 15.75 m/s`/侧倾滚转 `upY=0.2983`/零泄漏，待客户端手测） |
| `ah_6` | Helicopter；Physics.Air；Turret 0/Wheel 6 | `AirVehicleTreeRuntime` | AIR + GEAR / B5 | 服务端 1 刚体 0 关节（1.2 t, 21 盒含双滑撬安全质心校正 + `HelicopterEngine`/`HelicopterAudio` 5 层涡轴音效 + `HelicopterDynamics`）已验证（落地真休眠 `y=-60.000, upY=1.0000`/起转爬升 `9.48 m/s`/自动悬停刹车/前飞 `10.81 m/s`/偏航 `+51.2°`/零泄漏，待客户端手测） |
| `mi_28` | Helicopter；Physics.Air；Turret 1/Wheel 0 | `AirVehicleTreeRuntime` | AIR + GEAR + GUN / B5 | 服务端 1 刚体 0 关节（12 t, 32 盒含后三点机身轮与运动学颔下机炮 `main` + `HelicopterEngine`/`HelicopterAudio` + `HelicopterDynamics`）已验证（后三点真休眠 `y=-60.015, upY=0.9988`/起转爬升 `9.93 m/s`/自动悬停刹停 `upY=1.0000`/前飞 `8.09 m/s`/偏航 `+43.4°`/零泄漏，待客户端手测） |
| `drone` | RC；EngineType Drone；Turret 1/Wheel 0 | `AirVehicleTreeRuntime` | AIR-03 + GUN / B5 | 服务端 1 刚体 0 关节（2.0 kg, 9 盒 `obb_body` 含紧凑薄壁 margin 裁剪 + 运动学单轴稳像云台 + `DroneDynamics`）已验证（落地真休眠 `y=-60.003`/垂直起飞/离手定高悬停/14.6 m/s 平飞/`+95.8°` 偏航/降落再休眠/零泄漏，待客户端手测） |
| `fpv_drone` | RC；EngineType FpvDrone；Turret 0/Wheel 0 | `AirVehicleTreeRuntime` | AIR-03 / B5 | 服务端 1 刚体 0 关节（2.0 kg, 12 盒 `obb_body` + `DroneDynamics` Acro/微操双模式 + 挂载引爆 `mounts.onImpact` 桥接）已验证（落地真休眠 `y=-60.000`/18.4 m/s 爬升/19.0 m/s 穿越冲刺/过 90° 倒飞横滚 `upY=-0.207`/切微操悬停自稳 `upY=0.9997, vy=-0.36`/零泄漏，待客户端手测） |
| `air_sheep` | AirShip；Turret 0/Wheel 0 | `AirVehicleTreeRuntime` | AIR-04（飞艇）/ B5 | 服务端 1 刚体 0 关节（50 kg, 12 盒 `obb_body` + `AirFlightModule`/`AirshipDynamics`）已验证（`FloatHeight=0.5 m` 精准悬停 `clr=0.51 m`/爬升/直线 `4.34 m/s` 零侧漂/左转 `+116.3°`/钟摆自扶正 `upY=0.9999`/零泄漏，待客户端手测） |
| `happiest_ghast` | AirShip；Turret 2/Wheel 0 | `AirVehicleTreeRuntime` | AIR-04 + GUN / B5 | 服务端 1 刚体 0 关节（4 t, 1 盒机身，排除 9 根动画触手与无 OBB 的双翼动学挂架 + `AirFlightModule`/`AirshipDynamics`）已验证（按实体根触手底面测距 `FloatHeight=1.0 m` 悬停 `clr=0.98 m`/爬升 `7.70 m/s`/直线 `9.51 m/s`/左转 `+116.3°`/自扶正/零泄漏，待客户端手测） |
| `kirov` | AirShip；Turret 0/Wheel 0 | `AirVehicleTreeRuntime` | AIR-04 / B5 | 服务端 1 刚体 0 关节（400 t, 30 盒 63.76 m 飞艇体 + `AirFlightModule`/`AirshipDynamics`，驱动 5 组螺旋桨与方向舵）已验证（`FloatHeight=3.5 m` 悬停 `clr=3.48 m`/爬升 `2.31 m/s`/3 倍冲刺 `18.25 m/s` 零侧漂/左转 `+17.9°`/自扶正 `upY=1.0000`/零泄漏，待客户端手测） |
| `speedboat` | Boat；EngineType Ship；Turret 1/Wheel 0 | `ShipTreeRuntime` | SHIP-01/02/04 + GUN / B5 | 服务端 3 刚体 2 关节（1.5 t, 40 盒船体 + 船艏自由机枪 `main` + Spark 原生跨 section 5 点浮力水动力）已验证（陆地搁浅真休眠/自由机枪伺服与释放/水面静平衡/19.4 m/s 边开边瞄/左转 `+47.9°`/零泄漏，待客户端手测） |
| `tiny_speedboat` | Boat；EngineType Ship；Turret 0/Wheel 0 | `ShipTreeRuntime` | SHIP-01/02/04 / B5 | 服务端 1 刚体 0 关节（70 kg, 13 盒 `obb_body` + Spark 原生 `SectionFluidIndex` 跨 section 5 点浮力水动力）已验证（陆地搁浅真休眠/跨 section 水池静平衡/19.5 m/s 滑行抬头/左转 `+47.3°`/倒扣自扶正/零泄漏，待客户端手测） |
| `fh_77bw` | Type Tank；EngineType Wheel；Turret 2/Wheel 0；含 Transmission | 推导为 `WHEEL_JOINT`，实际由准入/布局决定是否走 `WheeledTreeRuntime` 或旧普通刚体 | WHEEL + GUN / B4（须单独实机核对牵引/驻锄/炮塔机制） | 服务端 11 刚体 10 关节（6x6 26 t + `main`/`hmg` 双物理炮塔，车体排除可收放驻锄 OBB、支持 `±225°` 宽角偏航与行军锁/速度同步）已验证（待客户端手测） |
| `lav_150` | Wheel；Turret 1/Wheel 0；Transmission | `WheeledTreeRuntime`（满足准入时） | WHEEL + GUN / B4 | 服务端 7 刚体 6 关节（4x4 13.6 t + 主炮塔）已验证（真休眠/行进/转向/炮塔伺服/零泄漏，待客户端手测） |
| `lav_25` | Wheel；Turret 1/Wheel 0；Transmission | 同上 | WHEEL + GUN / B4 | 服务端 11 刚体 10 关节（8x8 16 t 前两轴转向 + 主炮塔）已验证（真休眠/双轴阿克曼/2 格台阶爬坡/3 格墙稳停/零泄漏，待客户端手测） |
| `lav_ad` | AA/Wheel；Turret 1/Wheel 0；Transmission | 同上 | WHEEL + GUN / B4 | 服务端 11 刚体 10 关节（8x8 16 t + 防空炮塔）已验证（真休眠/行进/转向/伺服/零泄漏，待客户端手测） |
| `sodayo_pick_up` | Car/Wheel；Turret 0；Transmission | 同上 | WHEEL / B4 | **服务端 5 刚体 4 关节 + 平滑地形接触 + 车体惰性倾斜支撑面（上坡外推）已验证，客户端试驾已确认效果良好** |
| `sodayo_pick_up_hmg` | Car/Wheel；Turret 1；Transmission | 同上 | WHEEL + GUN / B4 | 服务端 7 刚体 6 关节（轮式 + 物理炮塔组合）已验证（真休眠/伺服限位/机枪后坐悬架响应/边开边瞄/短平台爬坡/零泄漏，待客户端手测） |
| `sodayo_pick_up_rocket` | Car/Wheel；Turret 1；Transmission | 同上 | WHEEL + GUN / B4 | 服务端 7 刚体 6 关节（轮式 + 自行火炮物理炮塔组合）已验证（真休眠/伺服限位/边开边瞄/零泄漏，待客户端手测） |
| `sodayo_pick_up_tow` | Car/Wheel；Turret 1；Transmission | 同上 | WHEEL + GUN / B4 | 服务端 7 刚体 6 关节（轮式 + 陶氏导弹物理炮塔组合）已验证（真休眠/伺服限位/边开边瞄/零泄漏，待客户端手测） |
| `truck` | Car/Wheel；Turret 0/Wheel 0；Transmission | 同上 | WHEEL / B4 | 服务端 7 刚体 6 关节（6x4 100 t 7 挡）已验证（真休眠/大质量防倾杆缩放/2 格台阶爬坡/3 格墙稳停/零泄漏，待客户端手测） |
| `vehicle_assembling_table` | EngineType 缺省；`Physics.Model=Wheeled`、`RigidSuspension`、`CanJump`、Wheel 4 | `WheeledTreeRuntime`（满足准入时），或旧普通刚体 | WHEEL（刚性悬挂/跳车）+ HULL / B4 | 服务端 5 刚体 4 关节（1 t 兜底车体盒 + 4 刚性悬挂轮 + 电驱/跳跃/自平衡，`stepHeightM=1.05 m`，`Space` 跳 / `Shift` 刹）已验证（真休眠 `y=-60.003`/前驱 `9.96 m/s`/左转 `+37.64°`/刹停 `0.005 m/s`/起跳 `7.11 m` 稳落再休眠 `upY=1.0000`/零泄漏，待客户端手测） |
| `wheel_chair` | WheelChair；`Physics.Model=Wheeled`、`RigidSuspension`、`Transmission`；Wheel 4 | `WheeledTreeRuntime`（满足准入时） | WHEEL-07/08 + HULL / B4 | 服务端 5 刚体 4 关节（30 kg 刚性悬挂电驱轮椅，`stepHeightM=1.05 m`）已验证（真休眠/四轮接地驱动/转向/刹停/零泄漏，待客户端手测） |
| `annihilator` | Artillery/Fixed；FallbackHull*；Turret 1/Wheel 0 | `StaticTurretTreeRuntime`（基线多体空间可用时） | HULL + GUN / B1/B2 | 服务端三刚体两关节已验证（§0.0.4；待客户端手测） |
| `bl_132` | Artillery/Fixed；Turret 1/Wheel 0 | `StaticTurretTreeRuntime` | HULL + GUN / B1/B2 | 服务端三刚体两关节已验证（§0.0.4；待客户端手测） |
| `hpj_11` | Defense/Fixed；Turret 1/Wheel 0 | `StaticTurretTreeRuntime` | HULL + GUN / B1/B2 | 服务端三刚体两关节已验证（§0.0.4；待客户端手测） |
| `laser_tower` | Defense/Fixed；Turret 1/Wheel 0 | `StaticTurretTreeRuntime` | HULL + GUN / B1/B2 | 服务端三刚体两关节已验证（§0.0.4；待客户端手测） |
| `mk_42` | Artillery/Fixed；Turret 1/Wheel 0 | `StaticTurretTreeRuntime` | HULL + GUN / B1/B2 | **服务端四刚体三关节已验证，客户端炮塔已验证（§0.0.2/§0.0.4）** |
| `mle_1934` | Artillery/Fixed；Turret 1/Wheel 0 | `StaticTurretTreeRuntime` | HULL + GUN / B1/B2 | 服务端三刚体两关节已验证（§0.0.4；待客户端手测） |
| `mortar` | Artillery/Fixed；Turret 1/Wheel 0 | `StaticTurretTreeRuntime`（迫击炮特殊底座/驻锄接触） | HULL + GUN（无后坐滑台）/ B1/B2 | 服务端三刚体两关节已验证（初始仰角 `-70°`，§0.0.4；待客户端手测） |
| `tow` | Defense/Fixed；Turret 1/Wheel 0 | `StaticTurretTreeRuntime`（牵引/部署语义核对） | HULL + GUN / B1/B2 | 服务端三刚体两关节已验证（兜底盒，§0.0.4；待客户端手测） |
| `waveforce_tower` | Defense/Fixed；Turret 1/Wheel 0 | `StaticTurretTreeRuntime` | HULL + GUN / B1/B2 | 服务端三刚体两关节已验证（兜底盒，§0.0.4；待客户端手测） |
| `type_63` | JSON 无 EngineType；Type Artillery；Turret 1/Wheel 0 | `StaticTurretTreeRuntime`（双轮+双尾撑牵引火炮） | HULL + GUN / B1/B2 | 服务端三刚体两关节已验证（5 底座盒，§0.0.4；待客户端手测） |

> 说明：`air_sheep` 的 `EngineType=AirShip` 在 `VehiclePhysicsRegistry` 中映射为飞艇类，不应因为名字带 sheep 或没有 `Physics.Air` 字段就漏出矩阵；`mortar`、`tow`、`type_63`、`fh_77bw` 等特殊/命名与物理类不一致的车型必须在对应块逐一实机核对，静态推导只作起点。

## 附录 C　变更记录

| 日期 | 变更 | 说明 |
| --- | --- | --- |
| 2026-12-22 | 建立初始基线台账 | 仅从 `01e805f1ca` 静态盘点上表；未改 SBW 运行逻辑，未将任何能力标为已完成。`.gitignore` 由整目录忽略 `/docs/` 改为 `/docs/*` 并显式放行本台账，使迁移文档可随代码受版本控制；`docs/changelog/` 等既有文件状态不变 |
| 2026-12-22 | **B1-M0 检查点**：依赖切到 `spark_core:1.20.1-2.0.0`，删旧 `1.4.8` 包/旧运行时 31 文件，换显式不可用门面与统一拒绝门；新增 §0/附录 D、CORE/HULL 状态与证据、43 车型矩阵改 `已停用（M0）` | 仅完成编译/启动/明确拒绝；B1 真实固定炮台根刚体与后续物理能力**未完成**，不得把 M0 当最终交付 |
| 2026-12-22 | **B1-Mk42 首版垂直切片**：精确 Mk42 准入；Mk42 服务端原生根刚体（`obb_body` 四盒/61,400 kg/COM 偏移/CCD/休眠）、地形就绪挂接、物理线程任务与回读、原生冲量/角增量/反冲根桥、移除清理；客户端改用原版 20 Hz + `BODY_Q*` + partialTick；新增根体诊断命令、4 项纯策略测试与 §0.0 证据 | 33 测全过、真实专用服/开发客户端实测静置、冲量抬升与滑移、再休眠、根反冲及销毁；其他 42 车型仍拒绝。明确未做 B2 炮塔/炮管物理关节、真实弹丸开火自动验收、客户端物理预测/自建快照、精确命中迁到 WorldSnapshot；通用 B1 层仍 `迁移中` |
| 2026-12-22 | **Mk42 整车质量接入既有数据**：整车质量改读载具 JSON 的 `Mass`；转速与限位沿用既有炮塔数据。其余物理标定仍硬编码，不新增载具数据字段。新增 `PhysicalTurretMount` 承接实体中的物理炮塔接入 | 离线 `test` 7 套件 / 35 测全过，新增读取真实 `mk_42.json` 的 `Mass` 并验证质量随数据变化的测试；未重跑专用服 |
| 2026-12-22 | **记录物理标定数据来源约定**：明确优先复用现有 JSON 数据；暂缺物理属性先硬编码，由仓库所有者决定后续数据化接入方式 | 仅文档更新，未改代码；按文档约定不重跑编译或测试 |
| 2026-12-22 | **上游合并与 mesh 地形退场**：合并 `origin/superbwarfare@4aa1212831`；保留本地 Mk42/Spark 2.0 物理实现，删除旧局部 mesh 地形生成、表面、坡道策略、配置校验与调试网格协议，未移植上游旧栈的恢复/坡道补丁 | 离线 `test` 7 套件 / 38 测全过；隔离专用服启动并重新挂接既有 Mk42 四刚体三关节，RCON 正常停服。详见 §0.0.3 |
| 2026-12-22 | **同步上游建坡更新 `5af461af7a`**：同口径淘汰旧 `TrackedLocalTerrainController`、`WheelRampSelection` 及测试，并删除无调用方的旧网格建坡辅助 `HullPath` | 运行时代码树与上一次已验证树一致；离线 `test` 通过，台账随合并更新 |
| 2026-12-22 | **全量固定炮台原生接入（10 款）**：记录 Mk42 客户端炮塔已由用户验证；将原生炮塔总成泛化至全部 10 款内置固定炮台/防空塔/牵引炮（支持 3/4 刚体、非零初角预旋、质量/力臂缩放伺服力矩、通用骨骼/显式/兜底 OBB 分类、自动瞄准与手轮/迫击炮伺服路由） | 离线 `test` 7 套件 / 39 测全过；超平坦专用服逐一验证 10 款挂接、休眠、伺服转向与清理，并验证 `m_1a_2`/`turret_wreck` 仍拒绝。详见 §0.0.4 |
| 2026-12-22 | **可复用平滑地形接触层 + `sodayo_pick_up` 首款轮式试验车接入与模块化收口**：在 SBW 内抽出无载具耦合的 `SmoothTerrainContact`（完整对齐 MM `GROUND` 模式：车轮走高度场 + 低侵入抬升垫 + `ClimbWall` + 内部接缝归轴，车体走 `GROUND` 模式忽略未压入平滑面的可爬台阶尖角、防止保险杠先于车轮撞停，同时保留超高墙实体阻挡）；将物理会话拆为统一可组合基座 `VehicleBody` + `NativeBodyBuilder` + `TurretMountModule`（支持多炮塔与炮塔叠炮塔/武器站）+ `WheeledDriveModule`，删除重复会话文件与中间 `AssemblyPhysicsHost`，直接使用 `VehicleEntity` 作为 `PhysicsHost` 并覆写 `shouldCreateDefaultPhysicsBody() = false`、移除 `EntityLeaveLevelEvent` 改用 `onRemovedFromWorld()`；精简炮塔/轮式 Profile 仅保留载具级字段并直读 `VehiclePhysicsSettings`；修复撬棍客户端误删与 `AnnihilatorEntity`/`VehicleEntity.queueWeaponShot` 客户端入队服务端队列崩溃 | 离线 `test` 9 套件 / 48 测全过；隔离超平坦服 RCON 验证 `sodayo_pick_up` 真休眠（`active=false`、`sbwWorldBodies=5`/`vehicleDefaultBodies=0`）、1→2→3 挡直线加速、刹停、左转阿克曼转向、倒车、连续跨半砖+两级 1 格台阶（车体 `GROUND` 模式跳过 294 次尖角卡阻顺利登顶 `y=-57.989`）并在真 2 格高墙前 `z=30.082` 稳停、销毁零残留（`sbwWorldBodies=0`/`vehicleDefaultBodies=0`），以及 `mk_42` 回归（`sbwWorldBodies=4`/`vehicleDefaultBodies=0`）与 `truck`/`m_1a_2` 拒绝闸门；待客户端再测 |
| 2026-12-22 | **车体 `GROUND` 模式升级为惰性单列判定 + 连续倾斜支撑面（含单侧上坡外推）**：为 `SmoothTerrainContact` 新增 `SupportBottomQuery` 与 `interpolateTiltedSupportY`，车体 `GROUND` 模式不再在 `prePhysicsTick` 全量扫地形/预建高度场，改为接触时按方块水平中心 `(bx+0.5, bz+0.5)` 查询实时前后轴倾斜支撑面（仅上坡外悬端允许有限外推、下坡端夹紧防跌入地下、平地零外推、翻车 `hullUp.y < 0.2` 自动停用），仅对该单列跑 `ClimbRange` 并在确认可爬时按需构建 `LocalHeightField`；解决短平台连续阶梯抬头时前保险杠被全局 `minY` 误判为 2 格墙卡死的问题 | 离线 `test` 9 套件 / 49 测全过；隔离超平坦服 RCON 复现 3 格短平台连续阶梯（`-60→-59→-58→-57` + 顶端真 2 格石墙），皮卡顺利连爬三级登顶 `y=-56.986` 并在真墙前 `z=21.084` 稳停；平地直撞 2 格高墙 `hIg=0` 停在 `z=11.082` 零穿模；用户客户端实机试驾确认效果良好 |
| 2026-12-22 | **武装皮卡三变体接入（验证轮式行走 + 物理炮塔组合装配）并将默认攀爬高度提至 `2.05 m`**：将 `sodayo_pick_up_hmg` / `sodayo_pick_up_rocket` / `sodayo_pick_up_tow` 纳入 `WheeledPhysicsPolicy`，将 `DEFAULT_STEP_HEIGHT_M` 统一调至 `2.05f` 以提升复杂越野地形通过性；统一 `VehiclePhysics` 的 OBB 骨骼归属分类器（自动处理重机枪 `obb_turret` 挂在 `barrel` 下且标为 `Body` 的情况），按整车质量守恒拆分车体 86% / 四轮 8% / 炮塔座 4% / 炮械 2% 并将后斗炮塔质心纳入四轮静载分配；在 `GroundVehicleLayouts` 中为缺失 `obb_wheel*` 代理骨的模型增加同名视觉轮骨回退与同轴对称轮半径归整（修复 `rocket`/`tow` 左前轮绑定态残留 `80°` 自转导致 AABB 撑大 1.5 cm 无法休眠的问题）；修复客户端 `usesPhysicalTurret` 仅认固定炮台白名单的问题与 `SodayoPickUpTowEntity.vehicleShoot` 服务端守卫 | 离线 `test` 9 套件 / 52 测全过；隔离超平坦服 RCON 逐一验证三款武装皮卡 7 刚体 6 关节（`sbwWorldBodies=7/vehicleDefaultBodies=0`）、静置水平与真休眠（`active=false, vel=0`）、静止偏航/俯仰伺服与限位（HMG `[-85°,45°]`、Rocket `[-60°,10°]`、TOW `[-40°,20°]`）、重机枪后坐冲量悬架响应、边开边转边瞄、`2.05 m` 步高下 HMG 载炮直上 2 格垂直草台 + 续爬 1 格并在真 3 格石墙前稳停（`y=-56.987, z=21.084`，炮塔保持 `35.0°/-15.0°`）、平地直撞 3 格石墙 `hIg=0` 零穿模（`z=11.082`）、销毁零残留以及民用皮卡/`mk_42` 回归与 `lav_150`/`truck`/`bradley` 拒绝闸门；待客户端手测 |
| 2026-12-22 | **炮塔无人操控自由摆动（`UnmannedLock`）与纯关节粘性阻尼**：在 `TurretInfo` 新增默认 `true` 的 `UnmannedLock` 字段，按人工清点对 8 款开放/手动枪架（`sodayo_pick_up_hmg/main`、`ztz_99a/passenger`、`plz_05/passenger`、`m_1a_2/lmg`、`speedboat/main`、`ju_87/main`、`bradley/move_port1~2`、`bmp_2/move_port1~7`）配置为 `false`，`tow`/`sodayo_pick_up_tow` 保持锁定；无人控制且 `unmannedLock == false` 时关闭偏航/俯仰电机，改由 `New6Dof` 原生旋转阻尼（`FREE_YAW_DECAY_PER_S = 0.40`、`FREE_PITCH_DECAY_PER_S = 0.65`）与炮械枢轴平衡维持双轴自由随车惯性摆动 | 离线 `test` 9 套件 / 53 测全过；隔离超平坦服 RCON 验证 `sodayo_pick_up_hmg` 无人释放后双轴自由摆动与重新接管锁定，并经用户客户端手测微调阻尼后提交 `f326327d61` |
| 2026-12-22 | **剩余 6 款内置轮式 + 轮椅全量接入（轮式 10/10 完工）**：将 `lav_150`（4x4, 13.6 t）、`lav_25`（8x8, 16 t）、`lav_ad`（8x8, 16 t）、`truck`（6x4, 100 t）、`fh_77bw`（6x6, 26 t 双炮塔 `main`+`hmg`）、`wheel_chair`（30 kg 刚性悬挂电驱、`stepHeightM=1.05 m`）全部纳入 `WheeledPhysicsPolicy`；全链路泛化多物理炮塔装配/控制/渲染（`VehiclePhysics`、`PhysicalTurretMount`、`VehicleEntity`、`VehicleBoneRuntime`、`GeoVehicleRenderer`），支持 `fh_77bw` 的 `"body"` 挂接语义、排除可收放驻锄 `SyncedBones` 后代 OBB、无界 `>=2π` 偏航关节及速度同步控制行军锁/驻锄；为 `wheel_chair` 刚性悬挂锁定线轴 Y DOF 并适配轻载下限，为 100 t `truck` 按整车质量缩放防倾杆上限；新增 `sbwtest physics aim turret/release <turretId>` 调试指令 | 离线 `test` 10 套件 / 58 测全过；隔离超平坦服（`build/wheeled-sub-server`）RCON 逐一通过全部 6 款新车 + `sodayo_pick_up`/`mk_42` 回归与未迁移拒绝闸门：真休眠、驱动/转向/刹停、`lav_25` 与 `truck` 2 格台阶爬坡与 3 格墙稳停、`fh_77bw` 双炮塔独立伺服与驻锄展开/收回、`wheel_chair` 30 kg 刚性悬挂稳态行驶、全部销毁零残留；待客户端手测 |
| 2026-12-22 | **履带线垂直切片 `superbwarfare:bradley` 原生接入与 `TrackedDriveModule` 落地**：抽象 `GroundDriveModule` 供轮式与履带共用，并在 `NativeBodyBuilder` 抽出通用圆柱轮刚体构建器；新增 `TrackedPhysicsSpec` / `TrackedDriveModule`（19 刚体 18 关节：车体 9 盒 + 12 悬挂负重轮 + 4 刚性诱导/主动轮 + 主炮塔 `main`，跳过无 OBB 的轻型射孔 `move_port*` 留给逻辑炮塔）；轮轴 `New6Dof` 采用 `RotationOrder.XZY` 消除连续滚转 ±90° 欧拉奇异；复接 `SmoothTerrainContact`（步高 `2.05 m`）+ `GroundTransmission` 变速箱与差速/原地中心转向；实时生成 `TrackedRenderState` 与 57 节/侧 `AnimatedBeltRenderData` 对接既有 `TrackedBeltRenderer` 并修复 `GeoVehicleRenderer` 传入 `partialTick` 插值一致 | 离线 `test` 10 套件 / 60 测全过；隔离超平坦服 RCON 验证 `bradley` 19 刚体 18 关节挂接（14,600 kg 守恒、`links=(57,57)`）、真休眠（`gRoad:12/12, active=false`）、原地左转中心转向 `+123.96°`（左右履带等速反转 ±36.3 rad）、直线 1→4 挡加速至 `15.41 m/s` 零跑偏且边开边稳持炮塔 `65.02°/-20.00°`、按设定减速度稳刹停、2 格垂直草台顺利登顶（`y=-57.991`）并在 3 格石墙前 `z=29.811` 零穿模稳停、销毁零残留与 `m_1a_2` 拒绝闸门；待客户端手测 |
| 2026-12-22 | **剩余 7 款内置履带载具全量接入（履带 8/8 完工）**：将 `bmp_2`（14.6 t，16 轮，主炮塔 + 7 射孔）、`prism_tank`（25 t，14 轮，主炮塔）、`t_90a`（47 t，16 轮，嵌套双炮塔）、`m_1a_2`（70 t，18 轮，嵌套 3 炮塔含自由态 `lmg`）、`plz_05`（45 t，16 轮，嵌套双炮塔含自由态 `passenger`）、`ztz_99a`（55 t，16 轮，嵌套双炮塔含自由态 `passenger`）、`yx_100`（100 t，18 轮，嵌套 4 炮塔含双近防激光炮）全部纳入 `TrackedPhysicsPolicy`；修复 `planTrackedAssembly` 嵌套炮塔父计划传参、副炮塔质量封顶（≤350/150 kg）与紧凑兜底盒尺寸、履带板全厚底面接触对齐、`ztz_99a` 可见轮骨不被 `WheelReferenceBones` 误隐藏且 4 托带轮逐盒解析、`TurretMountModule` 有限偏航关节参考零点偏置（解决 `yx_100` `laser_1/2` 跨越 ±180° 折返）、客户端 `usesPhysicalTurret` 跳过 `move_port*` 以及 `Plz05Entity` 行军锁读取 `VehiclePhysics.currentVelocity` | 离线 `test` 10 套件 / 61 测全过（覆盖 8 款真实 JSON/GEO 资产质量守恒、静载、履带闭环与嵌套炮塔）；隔离超平坦服（`build/tracked-sub-server`）RCON 逐一通过全部 7 款新车真休眠、原地中心转向、直线加速、刹停、主/副/嵌套/自由态炮塔伺服（含 `yx_100` `±195°`）、销毁零残留，`m_1a_2`（70 t）与 `yx_100`（100 t）2 格台阶爬坡与 3 格石墙稳停，以及 `bradley`/`sodayo_pick_up`/`mk_42` 回归与 `a_10a`/`speedboat` 拒绝闸门；待客户端手测 |
| 2026-12-23 | **船舰全量完工（`tiny_speedboat` + `speedboat`，2/2）+ 5 款两栖地面载具原生 Spark 浮渡落地**：新增物理线程零分配流体采样助手 `SparkFluidSampler`（直调 Spark Core 2.0 `PhysicsLevel.sampleFluidBatch` + `SectionFluidIndex.reachesTop` 跨 section 向上追踪 + `FluidCollisionUtil.getFluidPhysicsData` 尊重 `buoyancyEnabled`/`density`/`surfaceBias`）；新增 `ShipPhysicsSpec` / `ShipDriveModule` 接入统一 `VehicleBody`（覆盖 70 kg `tiny_speedboat` 1 刚体与 1.5 t `speedboat` 3 刚体含船艏自由机枪 `main`，单调螺旋桨相角避免 `speedboat.js` 跨 2π 插值回跳，并修复 `VehicleBody.currentStepSeconds` 误将已含 `baseStep*20` 的 `physics.tps` 再乘 `dynamicRepeat` 导致 `dt` 偏小 5 倍的缺陷）；新增可组合 `AmphibiousBuoyancyModule` / `NativeAmphibiousPlan` 自动挂接于 JSON `EngineInfo.Buoyancy > 0` 的 5 款两栖地面车（`bmp_2`、`bradley`、`lav_150`、`lav_25`、`lav_ad`）——陆地无水零开销不扰休眠，深水 5 点分布式浮力与浮游推进/转向，浅滩触地退让推进并保留浮力减重助力顺滑爬岸 | 离线 `test` 11 套件 / 65 测全过；隔离超平坦服跨 section 深水池+阶梯河岸 RCON 实测全部通过：`tiny_speedboat` 陆地休眠、跨 section 浮起（`sub=5/5, y=-47.36`）、`19.53 m/s` 直线滑行、左转 `+47.28°` 与倒扣自扶正；`speedboat` 陆地休眠（`bodies=3, joints=2, hullBoxes=40`）、船艏机枪伺服 `60°/-15°` 与自由释放、水面静平衡（`sub=5/5, y=-46.89`）、边开边瞄 `19.37 m/s` 与左转 `+47.85°`；`bmp_2`（14.6 t）与 `lav_25`（16 t 8x8）深水稳浮/浮游（`7.4 m/s`）/水中转向（`+51.9°`）；`bradley`（14.6 t）从 4 格深水直接游上阶梯河岸脱水上陆（`y=-45.09, gRoad:8/12`）；非两栖 `m_1a_2` 正常沉底（`y=-49.99`）且 `a_10a` 拒绝门保持有效，全部销毁零残留；`tiny_speedboat` 已经用户客户端试驾确认，其余待手测 |
| 2026-12-23 | **通用空中飞行模块 `AirFlightModule` + 全部 3 款内置飞艇原生接入（飞艇 3/3 完工）**：新增 `AirPhysicsSpec` / `AirFlightModule` 挂载至统一 `VehicleBody`（零人工线/角阻尼），复用 SBW 既有纯数学 6-DOF 求解器栈（`AirVehicleSpecResolver` + `AirshipDynamics`，同步预留 `DroneDynamics`/`HelicopterDynamics`/`FixedWingDynamics` 接入）；将 `NativeBodyBuilder.MAX_TERRAIN_FOOTPRINT_M` 从 `64 m` 放宽至 `128 m` 以容纳 63.76 m 长的基洛夫飞艇；`planAirAssembly` 排除 `SyncedBones` 动画触手并保持 `happiest_ghast` 无 OBB 双翼炮塔为运动学控制；飞艇净空测距取 `min(entity.y, obbBottomY)` 使恶魂 3 m 触手准确悬于 `FloatHeight` 之上；服务端与客户端同步 `power`/`deltaRot`/`rudderRot`/`propellerRot`/`liftSpeed` 驱动基洛夫 5 组螺旋桨与方向舵；扩展 `sbwtest physics drive` 可选第 5 参数 `vertical` 供升降实测 | 离线 `test` 12 套件 / 66 测全过（新增 `AirPhysicsSpecTest` 校验 3 款真实飞艇 JSON 解析与未迁移机型拒绝）；隔离超平坦服 RCON 逐一通过全部 3 款飞艇：`air_sheep`（50 kg, 12 盒）悬停 `clr=0.51 m`/`y=-59.49`、爬升 `1.54 m/s`、直线 `4.34 m/s` 零侧漂、左转 `+116.3°`、角扰动自扶正 `upY=0.9999`；`happiest_ghast`（4 t, 1 盒）触手离地悬停 `clr=0.98 m`/`y=-59.02`、爬升 `7.70 m/s`、直线 `9.51 m/s`、左转 `+116.3°`、自扶正 `upY=0.9999`；`kirov`（400 t, 30 盒）悬停 `clr=3.48 m`/`y=-56.52`、爬升 `2.31 m/s`、3 倍冲刺 `18.25 m/s` 零侧漂、重型左转 `+17.9°`、自扶正 `upY=1.0000`；`drone`/`a_10a` 拒绝门有效，全部销毁零残留（`sbwWorldBodies=0 vehicleDefaultBodies=0`）；待客户端手测 |
| 2026-12-23 | **无人机全量接入（`drone` + `fpv_drone`，2/2 完工）**：将 `superbwarfare:drone` 与 `superbwarfare:fpv_drone` 纳入 `AirPhysicsPolicy`（质量下限对齐 `AirVehicleSpecResolver` 的 `2.0 kg`），在 `NativeBodyBuilder` 对半厚 `< 4 cm` 的细薄脚架盒自动裁剪 Bullet collision margin（避免薄壁起落架悬浮）；在 `AirFlightModule` 打通普通四旋翼（`W/S/A/D` 倾转平飞、`Space/Shift` 升降、鼠标 X 偏航、空中离座自动悬停、落地停桨休眠）与 FPV 穿越机（`W/S/Shift` 油门累积、`Space` 边沿切换特技/微操悬停、同步兼容标准飞行轴 `AircraftAxes` 与经典鼠标+`A/D` 滚转两套操控、挂载自爆载荷碰撞触发 `VehicleMounts.onImpact`）；开启非飞艇空载 `managesAirRender`、客户端按 `rotorRpm` 单调积分 `propellerRot` 消除高速四桨跨 `±π` 倒转插值，并修复既有 `DroneDynamics` FPV 悬停基准误按 `1/3.4` 且二次叠加 `rotorRpm²` 导致微操悬停下坠的缺陷；新增 `sbwtest physics air` 6-DOF 诊断指令 | 离线 `test` 12 套件 / 67 测全过；隔离超平坦服 RCON 全量通过：`drone`（2.0 kg, 9 盒）落地真休眠 `y=-60.003`、起飞 `4.14 m/s`、离手定高悬停 `upY=1.0000`、平飞 `14.61 m/s`、左偏航 `+95.81°`、降落再休眠；`fpv_drone`（2.0 kg, 12 盒）落地真休眠 `y=-60.000`、爬升 `18.43 m/s`、穿越冲刺 `19.03 m/s`、自由倒飞横滚 `upY=-0.2071`、切微操悬停自稳改平 `upY=0.9997, vy=-0.36 m/s`；`ah_6`/`a_10a` 拒绝门有效，全部销毁零残留；待客户端手测 |
| 2026-12-23 | **直升机全量接入（`ah_6` + `mi_28`，2/2 完工）**：将 `superbwarfare:ah_6`（1.2 t, 21 盒双滑撬）与 `superbwarfare:mi_28`（12 t, 32 盒后三点机身 + 运动学颔下机炮 `main`）纳入 `AirPhysicsPolicy`；在 `NativeAirPlan.build` 对带滑撬支撑点的直升机执行安全质心校正（防止尾梁拉偏质心坐地）；在 `AirFlightModule` 完整接入既有 `HelicopterEngine` / `HelicopterAudio`（涡轴点火消耗、5 层空间旋翼/坠机音效、总距积分、自动悬停 `hoverMode` 切换与 `VehicleEntity.applyMovementInput` 标准/经典双操控布局同步），并在停机近地静置时豁免微弱空气阻尼力以确保大质量机身稳定休眠；客户端按 `rotorRpm × 1.8 rad/tick` 单调驱动 `ah_6.js`/`mi_28.js` 主/尾桨旋转消除跨 `±π` 回跳 | 离线 `test` 12 套件 / 68 测全过；隔离超平坦服 RCON 全量通过：`ah_6`（1.2 t, 21 盒）真休眠 `y=-60.000, upY=1.0000`、冷机涡轴起转爬升 `rpm=0.94, vy=9.48 m/s`、自动悬停刹稳 `vy=-0.60 m/s, upY=1.0000`、前飞 `10.81 m/s`、悬停刹车左偏航 `+51.21°`；`mi_28`（12 t, 32 盒）后三点真休眠 `y=-60.015, upY=0.9988`、爬升 `vy=9.93 m/s`、自动悬停刹停 `vy=-0.55 m/s, vz=-0.02 m/s, upY=1.0000`、前飞 `8.09 m/s`、左偏航 `+43.39°`；`a_10a`/`ju_87` 拒绝门有效，全部销毁零残留；待客户端手测 |
| 2026-12-23 | **固定翼全量接入与起落架模块 `LandingGearModule` 落地（固定翼 5/5 完工，全内置载具 42/43 完成）**：将 `tom_6`（20 kg, 4 固定轻轮, `FOLLOW_LOOK`）、`kv_16`（200 kg, 4 固定轮）、`ju_87`（5 t, 3 后三点固定轮 + 斯图卡俯冲啸叫 + 后射机枪）、`a_10a`（20 t, 3 可收放前三点轮 + 机鼻吊舱）、`ac_130h`（60 t, 6 可收放前三点轮 + 4 侧炮 + 自动盘旋 `loiterActive`）全部纳入 `AirPhysicsPolicy`；新增可组合 `LandingGearModule`（独立圆柱机轮刚体 + `New6Dof(XZY)` 48 迭代油气缓冲支柱 + `SmoothTerrainContact.forWheel` 滑跑接触 + 可收放碰撞掩码切换与驻车被动转向锁止），按单轮 2.5% 下限（总上限 18%）与 60 Hz 阻尼稳定上限（`c·dt/m_wheel <= 1.2`）确保重型小轮与轻型轮全谱系零极限环振荡真休眠；修复 `AirVehicleSpecResolver.clipPartAboveGear` 支持 90° 轴对齐旋转盒（裁除 `kv_16` 压地纵梁）；在 `AirFlightModule` 与 `VehiclePhysics` 完整打通加力油门、减速板/机轮刹车、`Space` 起落架收放、`ensureAircraftEngineInfo`、`VehicleEngineUtils.computeLoiterGuidance` 及 5 组气动舵面/螺旋桨客户端同步；升级 `spark_core` 至 `1.20.1-2.0.1` | 离线 `test` 12 套件 / 69 测全过（覆盖全部 5 款真实固定翼 JSON 质量守恒与起落架规划）；隔离超平坦服（`build/tracked-sub-server`）RCON 逐一通过全 5 款真休眠、跑道滑跑抬轮起飞、空中侧倾滚转、`a_10a`/`ac_130h` 起落架收起（`gUp=true, dep=0.00`）、零泄漏卸载及最后 1 款未迁移载具 `vehicle_assembling_table` 拒绝门：`tom_6`（5 体 4 关，`y=-60.001` 休眠 → `15.75 m/s` 升至 `-31.44`）、`kv_16`（5 体 4 关，`y=-59.998` 休眠 → `21.44 m/s` 升至 `-33.01`）、`ju_87`（4 体 3 关，后三点 `upY=0.9794` 休眠 → `16.72 m/s` 升至 `-31.32`）、`a_10a`（4 体 3 关，`y=-59.999` 休眠 → `43.40 m/s` 升至 `-7.51`）、`ac_130h`（7 体 6 关，`y=-59.986` 休眠 → `38.83 m/s` 升至 `-34.29`）；待客户端手测 |
| 2026-12-23 | **载具组装台 `superbwarfare:vehicle_assembling_table` 接入（全部 43/43 内置载具原生 Spark 物理全覆盖完工）**：将其纳入 `WheeledPhysicsPolicy`（1 t 刚性悬挂 + 跳跃 + 自平衡，`stepHeightM=1.05 m`）；在 `VehiclePhysics` 补齐 `Physics.Model == WHEEL_JOINT` 轮式识别、无显式 OBB 时回退 `Physics.FallbackHullSize/Center`/`getFallbackHullBox()`、读取实体默认最高速（`10 / 4 m/s`），并修正可跳跃轮式载具（轮椅 / 载具组装台）按键映射为 `Space` 起跳 / `Shift` 刹车；在 `WheeledDriveModule` 放宽跳跃自平衡惯量上限以覆盖 1 t 车体并新增 `debugJump` 诊断入口；在 `WheeledPhysicsSpecTest` 新增全仓库 43 个内置载具 JSON 策略互斥全覆盖回归门禁 | 离线 `test` 12 套件 / 70 测全过；隔离超平坦服 RCON 验证 `vehicle_assembling_table`（5 体 4 关, 1,000 kg, 1 盒）停机真休眠（`y=-60.003, upY=1.0000, gWheels=4/4`）、前驱至 `9.96 m/s`、左转 `+37.64°`、刹停（`0.005 m/s`）、起跳峰值 `y=-52.891`（跃升 `7.11 m`）并直立落地再休眠（`upY=1.0000, active=false`）、销毁零残留，以及 `turret_wreck` 拒绝门保持零刚体；待客户端手测 |
| 2026-12-23 | **炮塔 100 Hz 原生 Spring2 伺服 ERP 超前前馈稳像（`GUN-09`）**：在 SBW 内独立新增纯数学伺服前馈工具 `ServoFeedforward`（参考 MM `ServoControl`，按 `physics.world.solverInfo.jointErp()` 计算提前步数 `1 / ERP` 并经 `advance` / `sampledTarget` 在限速与机械行程内超前推进 `ServoTarget`）及稳像解算器 `TurretStabilizerMath`（步首与一步外推父刚体姿态 `exp(ω_parent · dt) · q_parent` 差分求解 `TWO_PLANE` / `VERTICAL` 精确角速度变化率，完整包含俯仰/横滚三维耦合），接入 `TurretMountModule.onPrePhysicsTick` 后全程保持 `New6Dof` 原生位置伺服模式 `setServoEnabled(true)`（无需切换速度马达或手调比例增益，自然保住 Bullet 停靠与真休眠，支持嵌套子炮塔同步补偿父炮塔转动）；`VehiclePhysics.syncAim` 接入 `stabilizerTypeFor` 与 `worldAimDir`；新增 `sbwtest physics aim world <yaw> <pitch> [mode]` 诊断指令 | 离线 `test` 13 套件 / 75 测全过（`TurretStabilizerMathTest` 5 测覆盖 `ServoFeedforward` 提前步数/限速/限位/离散采样、双向稳像 ERP 超前、偏转 90° 横滚交叉俯仰、单向垂稳闭式锁仰角与止挡/休眠死区）；隔离超平坦服 70 t `m_1a_2` RCON 实测全部通过：稳像锁 `(0°, -5°)` 后停机真休眠（`active=false, yaw=-0.00°, pitch=-5.00°`）、满速原地中心转向 `+72.49°` 期间稳态世界方位/俯仰误差 **`0.00°`**（全程最大方位误差 **`0.02°`** / 俯仰误差 **`0.00°`**）、冲上两格石阶车体抬头 `10.47°` 时世界俯仰误差仅 **`0.02°`**（抬头 `14.88°` 触及 `+9°` 真实机械俯角止挡稳停在 `+8.98°` 无抖动，回落至 `-13.62°` 即重锁误差 `0.01°`）、销毁零残留 |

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

> **后续处置（2026-12-22 上游合并，见 §0.0.3）：** 上文 M0 曾保留的 `TrackedTerrainMeshPlanner`、`TrackedTerrainSurface`、`TrackedTerrainRegion`、`TrackedTerrainTiles`、`SupportedRampMesh`、`TrackedTerrainTypes`、`TrackedTerrainDebugMesh`、`TrackedEdgeIdentity`、`WheeledTerrain` 以及 `TrackedTerrainDebugMeshMessage` 已于合并时全部删除；`BeltTerrainProbe` 只剩 `fromWorldPoints` 客户端投影，不再读三角面。M0 删除清单的其余部分不变。
