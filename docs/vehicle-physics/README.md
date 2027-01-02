# 附属载具物理

已经注册为 SBW `VehicleEntity` 的载具可以只靠数据接入原生物理。以实体 `example:scout` 为例，把 [轮式模板](templates/wheeled.json) 中的字段合并到附属资源目录下的 `data/example/sbw/vehicles/scout.json`。保持实体 ID 和文件路径一致。无需监听注册事件、修改 SBW 本体或维护 ID 列表。

服务端加载载具数据并同步给客户端。载具首次 tick 时系统读取该实例的有效数据，解析模型、构造装配计划，再向 Spark Core 提交刚体和关节。修改几何或质量后请重新生成测试载具，已装配的刚体不会原地重新构建。

模板只包含物理相关数据。实体类型、模型、座位、驾驶输入和武器仍由附属提供。除轮式模板外，示例引用了对应车型的骨骼，复制后要替换为自己的模型路径和骨骼名。模板中的 `$schema` 供编辑器使用，移入游戏数据时删除该行或在编辑器中单独关联 [vehicle.schema.json](vehicle.schema.json)。

## 选模型

| 模板和 Physics.Model | 可自动推导的 EngineType | 装配时要核对的内容 |
|---|---|---|
| [Wheeled](templates/wheeled.json) | Wheel、WheelChair | 至少四个轮位，左右各有前后轮。车体用 OBB 或 FallbackHullSize |
| [Tracked](templates/tracked.json) | Track | 车体 OBB、Tracked.Model、左右轮组、履带板模板及骨骼 |
| [Ship](templates/ship.json) | Ship | [船舶引擎、滑行升力和音效](ship.md) |
| [StaticTurret](templates/static_turret.json) | Fixed | 主炮塔、偏航和俯仰骨骼、炮座与炮管碰撞盒 |
| [Helicopter](templates/helicopter.json) | Helicopter | 机身、滑橇或起落架、旋翼参数 |
| [FixedWing](templates/fixed_wing.json) | Aircraft、Tom6 | 机身、重心、起落架轮位、翼展和速度 |
| [Drone](templates/drone.json) | Drone、FpvDrone | 机身和操纵方式，FPV 使用 FpvDrone |
| [Airship](templates/airship.json) | AirShip | 机身、悬浮高度和升降速度 |

通常只需选好 `EngineType`，可以省略 `Physics.Model`。在 `EngineType` 缺省或为 `Empty` 时，系统依次检查 `Physics.Tracked`、`Physics.Air`、至少四个顶层轮位、非空炮塔列表，分别推导为履带、固定翼、轮式、固定炮台。直升机、飞艇、无人机请明确类型。只填摩擦系数或质量无法确定车型。

需要代码扩展时，选择顺序为实体的 `getPhysicsModelOverride()` → JSON 的 `Physics.Model` → 自定义解析器 → 显式注册 → 自动推导。注册仅供特殊情况使用。准入谓词和 `allowsPhysics()` 可以阻止接管。`None` 表示关闭原生物理。服务端创建前可取消 `VehiclePhysicsEvent.RegisterBody`，该实例交由非原生逻辑接管。

## 单位与调参

每个 `OBB` 条目都要填写以**公吨**为单位的 `Mass`。整车质量等于所有条目的质量之和。一个骨骼包含多个有效 Cube 时，按体积分摊该条目的质量。仅用于受击或交互的重复区域可填 0。每个独立动态刚体都需要正质量。

```json
{
  "OBB": [
    { "Bone": "obb_body", "Part": "Body", "Mass": 2 },
    { "Bone": "obb_engine", "Part": "MainEngine", "Mass": 0.5 }
  ],
  "Physics": { "CenterOfMassOffset": [0, -0.15, 0.05] }
}
```

上例只展示车体。物理系统先在绑定姿态下计算各刚体的质量加权中心，再将车体质心下移 0.15 米、前移 0.05 米。默认偏移为零。车轮、炮塔、炮管和碰撞几何不会一起移动。独立部件的质量越大，整车组合质心的移动幅度越小。服务端可用 `VehiclePhysicsApi.centerOfMass(entity)` 查询当前整车世界质心。

可用 `MassBody` 显式指定所属刚体。车体用 `Hull`，炮塔和炮管用 `Turret:main`、`Barrel:main`，将 main 换成实际炮塔 ID。未指定时按骨骼层级、变换与部件推断。独立车轮和起落架用 `{"MassBody":"Wheel:0","Mass":0.06}` 引用已有物理轮体，无需新增受击盒。编号从 0 开始，按顶层 Wheels 顺序排列，履带则先左后右，分别按各侧 Wheels 排列。没有独立受击盒的炮座或炮管也可这样引用已有的物理盒。

轮式车没有顶层 Wheels 时直接给 WheelLeft 和 WheelRight 各轮 OBB 填质量。履带车也可仅按侧提供质量，每侧一个 OBB 时按各轮圆柱体积分摊，每侧多个时与该侧轮位一一对应。使用编号轮体时，重叠的整侧受击盒填 0。滑撬、非独立机身部件的质量归入机身。

迁移旧数据时，将顶层质量按部件拆分，删除顶层 Mass、旧轮位质量、炮塔质量及各类质量比例。原 ChassisOrigin 或 ReferenceComFoot 若需保留为目标位置，用目标位置减去新的车体加权中心，结果填入 CenterOfMassOffset。检查各部件总和以及载具停放时的支撑平衡。

开启 F3+B 后，绿色小框标记车体质心，红色小框标记整车组合质心，紫色小框标记组合质心在实体脚底水平面上的投影。黄色小框表示有质量的 OBB 中心，显式绑定炮塔或炮管的骨骼 OBB 用蓝色。车体和整车标记来自服务端物理状态，单个 OBB 标记跟随客户端动画。装配日志提供整车质量和车体局部质心。质心投影超出轮位或起落架支撑范围时，日志会给出警告。

质点标记在场景绘制完成后叠加显示，可穿透车体和沿途方块。普通碰撞盒线框仍受遮挡。

复合刚体的惯量按原始 OBB 质量、尺寸、方向及其到质心的距离累加。Bullet 接收载具局部轴上的三个对角分量，非对角项不参与刚体积分。

| 路径 | 含义与单位 |
|---|---|
| Wheels[].Position | 三维坐标或骨骼名。模型坐标按米，1 格为 1 米。左侧为正 X，前方为正 Z |
| Wheels[].Radius、Width | 半径与横向**半宽**，米。Driven 可逐轮覆盖 WheelDrive |
| Physics.FallbackHullSize、FallbackHullCenter | 轮式车体无可用 OBB 时的半尺寸和中心，米，原点为实体脚底 |
| Physics.CenterOfMassOffset | 车体局部质心偏移，米。正 X 向左、正 Y 向上、正 Z 向前 |
| Physics.Restitution、LinearDamping、AngularDamping | 车体恢复系数、线性阻尼、角阻尼，范围 0 到 1，省略时沿用对应车型默认值 |
| Physics.StepHeightM | 轮式与履带越障高度，默认 2.05 米，轮椅与装配台配置为 1.05 米 |
| Physics.RigidSuspension | 刚性悬挂开关 |
| EngineInfo.CanJump | 启用空格跳跃、Shift 制动，替代原 Physics.CanJump |
| EngineInfo.JumpHeight | 目标跳跃高度（格），按重力换算起跳速度，省略时兼容 JumpForce |
| EngineInfo.JumpHorizontalSpeed | 按玩家水平视角和 WASD 方向弹出，单位为格/秒，斜向等速，默认 0 |
| EngineInfo.JumpCoolDown、JumpEnergyCost | 落地冷却 tick 数和每次跳跃能耗，默认 3 和 400 |
| Physics.WheelSteeringAngle | 最大转角（弧度） |
| Physics.WheelSuspensionFrequency、WheelSuspensionDampingRatio | 悬挂频率（Hz）、临界阻尼比 |
| Physics.Transmission | 发动机功率 kW、峰值扭矩 N·m、转速 rpm、速度 m/s、换挡时间秒。挡位数组为正传动比 |
| Physics.Tracked.Wheels | [履带配置说明](tracked.md)。左右骨骼配对，共用轮径、半宽和悬挂，省略顶层 Wheels |
| Physics.Tracked.Left / Right | 每侧的履带板模板、可见骨骼前缀和可选托带轮。旧格式可在这里分别填写 Wheels |
| Physics.Tracked.Track | Pitch、PinInset、AnimatedBelt 下垂量用米。LinkCount 为每侧履带板数 |
| Physics.TrackFriction、WaterFriction、LandFriction、AirframeFriction | 履带、船体水面、船体陆地、机身的无量纲摩擦系数 |
| Physics.Air | 速度 m/s、推力 N、翼展 m、翼面积 m²。WreckYawRateRadPerS 和 WreckRollRateRadPerS 为固定翼战损角速度，弧度/秒 |
| Physics.StaticTurret | 可设摩擦系数和伺服力矩 |
| Physics.StaticTurret.Recoil | 填写后开启独立后坐滑台，需可拆分的炮管碰撞盒。Bone 是滑移骨骼，行程 m、弹簧刚度 N/m、阻尼 N·s/m |
| Physics.Mounts | 轮式、履带、船舰的车载武器站。键须与 Turrets[].Id 一致。省略的参数由系统按整车质量与几何推导 |

例如将以下字段放入 `Physics`，可调整名为 `main` 的武器站的伺服力矩。

```json
{
  "Mounts": {
    "main": {
      "YawTorqueNm": 18000,
      "PitchTorqueNm": 12000
    }
  }
}
```

公开 API 的 `deriveBarrelRecoil(vehicleMassTonnes, ...)` 传入整车吨数，返回的 `recoilMassTonnes` 也以吨计。旧开发版本传入千克的调用方需要同步换算。

### 炮塔转动反作用

在顶层 `Turrets` 数组中为每座物理炮塔单独设置 `RotationReaction`。省略或设为 `false` 时，系统补偿偏航和俯仰电机对挂载体的反作用。设为 `true` 时，电机加减速会带动车体或父炮塔。该选项在物理装配时读取，保留炮管碰撞、开火后坐和稳像设置。

## 验证

1. 用 Schema 检查字段拼写、枚举和类型。它严格检查 Physics 与 Wheels，允许座位、武器等非物理字段。骨骼存在性、质量预算和轮位几何需要装配验证。
2. 对照同类型内置数据，核对大小写、资源命名空间、骨骼和轴向。履带模型的 `Tracked.Model` 是模型资源路径，区别于选择动力学类型的 `Physics.Model`。
3. 在服务端生成载具，使用 `/superbwarfare sbwtest physics status` 和 `/superbwarfare sbwtest physics bodies` 检查。若无法创建，先查服务端日志的实体 ID、数据解析错误、缺失碰撞盒和轮位。
4. 可选 API 中，`resolveModel` 查询模型，`supportsPhysics` 查询实例准入，`hasBody` 查询服务端刚体就绪状态。装配异步完成，准入成功不等于已经就绪。
