# 附属载具物理

已经注册为 SBW `VehicleEntity` 的载具可以只靠数据接入原生物理。以实体 `example:scout` 为例，把 [轮式模板](templates/wheeled.json) 中的字段合并到附属资源目录下的 `data/example/sbw/vehicles/scout.json`。保持实体 ID 和文件路径一致。无需监听注册事件、修改 SBW 本体或维护 ID 列表。

服务端加载载具数据并同步给客户端。载具首次 tick 时系统读取该实例的有效数据，解析模型、构造装配计划，再向 Spark Core 提交刚体和关节。修改几何或质量后请重新生成测试载具，已装配的刚体不会原地重新构建。

模板只包含物理相关数据。实体类型、模型、座位、驾驶输入和武器仍由附属提供。除轮式模板外，示例引用了对应车型的骨骼，复制后要替换为自己的模型路径和骨骼名。模板中的 `$schema` 供编辑器使用，移入游戏数据时删除该行或在编辑器中单独关联 [vehicle.schema.json](vehicle.schema.json)。

## 选模型

| 模板和 Physics.Model | 可自动推导的 EngineType | 装配时要核对的内容 |
|---|---|---|
| [Wheeled](templates/wheeled.json) | Wheel、WheelChair | 至少四个轮位，左右各有前后轮。车体用 OBB 或 FallbackHullSize |
| [Tracked](templates/tracked.json) | Track | 车体 OBB、Tracked.Model、左右轮组、履带板模板及骨骼 |
| [Ship](templates/ship.json) | Ship | 船体 OBB、浮力和推力参数 |
| [StaticTurret](templates/static_turret.json) | Fixed | 主炮塔、偏航和俯仰骨骼、炮座与炮管碰撞盒 |
| [Helicopter](templates/helicopter.json) | Helicopter | 机身、滑橇或起落架、旋翼参数 |
| [FixedWing](templates/fixed_wing.json) | Aircraft、Tom6 | 机身、重心、起落架轮位、翼展和速度 |
| [Drone](templates/drone.json) | Drone、FpvDrone | 机身和操纵方式，FPV 使用 FpvDrone |
| [Airship](templates/airship.json) | AirShip | 机身、悬浮高度和升降速度 |

通常只需选好 `EngineType`，可以省略 `Physics.Model`。在 `EngineType` 缺省或为 `Empty` 时，系统依次检查 `Physics.Tracked`、`Physics.Air`、至少四个顶层轮位、非空炮塔列表，分别推导为履带、固定翼、轮式、固定炮台。直升机、飞艇、无人机请明确类型。只填摩擦系数或质量无法确定车型。

需要代码扩展时，选择顺序为实体的 `getPhysicsModelOverride()` → JSON 的 `Physics.Model` → 自定义解析器 → 显式注册 → 自动推导。注册仅供特殊情况使用。准入谓词和 `allowsPhysics()` 可以阻止接管。`None` 表示关闭原生物理。服务端创建前可取消 `VehiclePhysicsEvent.RegisterBody`，该实例交由非原生逻辑接管。

## 单位与调参

所有配置中的质量都用**公吨**。顶层 `Mass` 是包含轮组、炮塔的整车质量，单轮 `Mass: 0.4` 表示 400 千克。装配层转换为引擎需要的千克。旧开发数据里的履带车轮质量要除以 1000。质量比例为 0 到 1 之间的小数，无单位。

| 路径 | 含义与单位 |
|---|---|
| Wheels[].Position | 三维坐标或骨骼名。模型坐标按米，1 格为 1 米。左侧为正 X，前方为正 Z |
| Wheels[].Radius、Width | 半径与横向**半宽**，米。Driven 可逐轮覆盖 WheelDrive |
| Physics.FallbackHullSize、FallbackHullCenter | 轮式车体无可用 OBB 时的半尺寸和中心，米，原点为实体脚底 |
| Physics.CenterOfMassOffset | 相对参考原点的质心偏移，米 |
| Physics.Restitution、LinearDamping、AngularDamping | 车体恢复系数、线性阻尼、角阻尼，范围 0 到 1，省略时沿用对应车型默认值 |
| Physics.StepHeightM | 轮式与履带越障高度，默认 2.05 米，轮椅与装配台配置为 1.05 米 |
| Physics.RigidSuspension | 刚性悬挂开关 |
| EngineInfo.CanJump | 启用空格跳跃、Shift 制动，替代原 Physics.CanJump |
| EngineInfo.JumpHeight | 目标跳跃高度（格），按重力换算起跳速度，省略时兼容 JumpForce |
| EngineInfo.JumpHorizontalSpeed | 按玩家水平视角和 WASD 方向弹出，单位为格/秒，斜向等速，默认 0 |
| EngineInfo.JumpCoolDown、JumpEnergyCost | 落地冷却 tick 数和每次跳跃能耗，默认 3 和 400 |
| Physics.WheelMassFraction、WheelSteeringAngle | 轮组总质量占比、最大转角（弧度） |
| Physics.WheelSuspensionFrequency、WheelSuspensionDampingRatio | 悬挂频率（Hz）、临界阻尼比 |
| Physics.Transmission | 发动机功率 kW、峰值扭矩 N·m、转速 rpm、速度 m/s、换挡时间秒。挡位数组为正传动比 |
| Physics.Tracked.Left / Right | Wheels 按骨骼顺序填写，每侧一个 DriveGuide、一个 IdlerGuide 和多个 Support。单轮需填 Bone、Role、Mass、Radius、HalfWidth |
| Physics.Tracked.Track | Pitch、PinInset、AnimatedBelt 下垂量用米。LinkCount 为每侧履带板数 |
| Physics.TrackFriction、WaterFriction、LandFriction、AirframeFriction | 履带、船体水面、船体陆地、机身的无量纲摩擦系数 |
| Physics.Air | 速度 m/s、推力 N、翼展 m、翼面积 m²。WreckYawRateRadPerS 和 WreckRollRateRadPerS 为固定翼战损角速度，弧度/秒 |
| Physics.StaticTurret | 可设摩擦系数、炮塔和炮管总成质量占比、伺服力矩。两个质量占比之和须小于 1 |
| Physics.StaticTurret.Recoil | 填写后开启独立后坐滑台，需可拆分的炮管碰撞盒。Bone 是滑移骨骼，行程 m、弹簧刚度 N/m、阻尼 N·s/m |
| Physics.Mounts | 轮式、履带、船舰的车载武器站。键须与 Turrets[].Id 一致。省略的参数由系统按整车质量与几何推导 |

例如将以下字段放入 `Physics`，可调整名为 `main` 的武器站。炮塔与炮管质量从整车总质量中扣除，须给车体和车轮留足质量。

```json
{
  "Mounts": {
    "main": {
      "TurretMass": 0.5,
      "BarrelMass": 0.125,
      "YawTorqueNm": 18000,
      "PitchTorqueNm": 12000
    }
  }
}
```

公开 API 的 `deriveBarrelRecoil(vehicleMassTonnes, ...)` 传入整车吨数，返回的 `recoilMassTonnes` 也以吨计。旧开发版本传入千克的调用方需要同步换算。

## 验证

1. 用 Schema 检查字段拼写、枚举和类型。它严格检查 Physics 与 Wheels，允许座位、武器等非物理字段。骨骼存在性、质量预算和轮位几何需要装配验证。
2. 对照同类型内置数据，核对大小写、资源命名空间、骨骼和轴向。履带模型的 `Tracked.Model` 是模型资源路径，区别于选择动力学类型的 `Physics.Model`。
3. 在服务端生成载具，使用 `/superbwarfare sbwtest physics status` 和 `/superbwarfare sbwtest physics bodies` 检查。若无法创建，先查服务端日志的实体 ID、数据解析错误、缺失碰撞盒和轮位。
4. 可选 API 中，`resolveModel` 查询模型，`supportsPhysics` 查询实例准入，`hasBody` 查询服务端刚体就绪状态。装配异步完成，准入成功不等于已经就绪。
