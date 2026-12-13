# 载具激光特效 `LaserEffect`

在载具数据 `Weapons.<武器名>` 下为 `Projectile: "@ray"` 添加 `LaserEffect`，与 `ShootPos` 同级。只控制视觉效果，不修改游戏判定，也不替代 `HasMuzzleFlash`。省略或设为 `null` 时不启用，写 `{}` 则使用默认的红色圆形脉冲。

```json
{
  "Projectile": "@ray",
  "LaserEffect": {
    "Color": "0x00FFF6",
    "Shape": "Rectangle",
    "Width": 0.8,
    "Height": 0.15,
    "Duration": 8,
    "FadeOut": 4,
    "MuzzleGlow": { "Size": 1.5 }
  }
}
```

## 主光束

长度单位为方块，时间单位为 tick（正常速度下 20 tick = 1 秒）。颜色与 HUD 一样可写成 `"0xRRGGBB"`、`"#RRGGBB"`、`"RRGGBB"` 或整数；只取 RGB，透明度另设。数值范围在读取 `GunProp.LASER_EFFECT` 时限制。

| 字段 | 默认值 | 说明 |
| --- | --- | --- |
| `Enabled` / `ShowInFirstPerson` | `true` / `true` | 总开关 / 第一人称显示 |
| `Mode` | `Pulse` | `Pulse` 每发单独保留；`WavePulse` 带平行流光和电弧环的单次脉冲；`Continuous` 刷新同一发射点的光束 |
| `FollowBone` | `false` | 开启后每帧用发射点骨骼的当前位置和局部 −Z 方向绘制，沿用服务端光束长度。脉冲余光也会跟随旋转。仅适合方向与骨骼一致的光束，不改变命中判定。 |
| `Shape` | `Circle` | `Circle` 圆形，`Rectangle` 矩形 |
| `Width` / `Height` | `0.2` / 跟随宽度 | 完整直径或矩形全宽、全高，范围 0.001–16。圆形忽略高度 |
| `Rotation` | `0` | 截面旋转角度（度），按 360 取余 |
| `Duration` | `6` | 总时长 0.1–200，含淡入淡出；连续模式从最后一次刷新计时 |
| `FadeIn` / `FadeOut` | `0` / `3` | 非负，先分配淡入，淡出不超过剩余时长 |
| `Color` / `CoreColor` | `0xFF3333` / `0xFFFFFF` | 主体、核心颜色 |
| `GlowColor` | 跟随 `Color` | 外围辉光颜色 |
| `EndColor` / `FadeColor` | 不渐变 | 长度方向的末端颜色 / 生命周期末尾颜色 |
| `CoreRatio` | `0.3` | 核心宽度比例 0–1 |
| `CoreAlpha` / `BeamAlpha` / `GlowAlpha` | `1` / `0.65` / `0.1` | 核心、主体、辉光透明度 0–1 |
| `GlowScale` | `2.5` | 辉光宽度倍率 0–8 |
| `StartScale` / `EndScale` | `1` / `0.7` | 出现、消失时的宽度倍率 0–8 |

模式和形状忽略大小写及首尾空格，未知值分别回退到 `Pulse`、`Circle`。

`WavePulse` 只显示首次判定。矩形截面的长边控制流光分布范围，短边乘以 `CoreRatio` 决定圆形光芯直径。外围流光比光芯更早淡去。粒子设置为最少时保留光芯和少量流光，省略发射口的三重电弧环（后环、扩散大环、前推环）。不改变 `Ray` 判定。

## 附加效果

各子对象省略时关闭，写 `{}` 时使用默认参数。均支持 `Enabled`（默认 `true`）；除 `Flicker` 外均可指定 `Color`。

| 子对象 | 参数（默认值；范围） |
| --- | --- |
| `MuzzleGlow` / `ImpactGlow` | 起点 / 命中光晕 `Size`（1.5；0–32） |
| `EnergyRing` | 环数 `Count`（3；整数 1–16），`Size`（1.8；0.01–16），`Width`（0.06；0.001–2），`Animated`（`true`） |
| `Helix` | 条数 `Count`（2；整数 1–4），`RadiusScale`（1.2；0–8），`Width`（0.025；0.001–2），`Turns`（8；0–32），`Speed`（2；−20–20） |
| `Flicker` | 波动幅度 `Amplitude`（0.08；0–1），频率 `Frequency`（2；0–20 Hz） |

客户端粒子设置为“全部”时显示全部效果；“减少”时省略螺旋；“最少”时同时省略螺旋和能量环，仍保留主光束。起点和命中光晕的 `Size` 指直径。第一人称乘坐本车时不绘制起点光晕，`ShowInFirstPerson: false` 则隐藏本车整束效果，不影响旁观者。未命中时不显示命中光晕。

## 载具齐射与射线事件

`Salvo`、`Ray` 和 `LaserEffect` 都放在 `Weapons.<武器名>` 下。前两个对象描述游戏行为，最后一个只控制客户端显示。以歼灭者为例：

```json
{
  "Projectile": "@ray",
  "ShootPos": {
    "Positions": ["muzzle_main_1", "muzzle_main_2", "muzzle_main_3"],
    "Directions": ["Barrel:main"],
    "ShootPositionForHud": "muzzle_main_1"
  },
  "Salvo": { "Enabled": true, "AmmoConsumption": "Shared" },
  "Ray": { "Mode": "Sustained", "Duration": 10, "Interval": 1, "Impact": "Blast", "Shape": "Circle", "Width": 0.5 },
  "LaserEffect": { "Mode": "Continuous", "Duration": 3, "FadeOut": 2, "Shape": "Circle", "Width": 0.5 }
}
```

`Salvo` 不限于 `@ray`。省略或写 `{}` 时保留原有单点选择规则。开启后，一次操作可同时使用 `ShootPos.Positions` 中的多个位置。`ShootPositionForHud` 单独指定 HUD 参照点；歼灭者模型的中央骨骼是 `muzzle_main_1`。

| 字段 | 默认值 | 说明 |
| --- | --- | --- |
| `Salvo.Enabled` | `false` | 是否启用齐射 |
| `Salvo.AmmoConsumption` | `Shared` | `Shared` 整组消耗一次；`PerPosition` 每个位置独立消耗，资源不足时仅使用可支付的位置数 |
| `Ray.Mode` | `Instant` | 仅用于 `@ray`。`Instant` 只结算一次；`Sustained` 在有效期内重复结算 |
| `Ray.Duration` | `1` | 持续事件总时长，整数 1–200 tick |
| `Ray.Interval` | `1` | 两次结算的间隔，整数 1–`Ray.Duration` tick |
| `Ray.Impact` | `Default` | 命中处理类型：`Default` 通用、`Blast` 歼灭者的爆炸、`Arc` 光棱坦克和波能塔的连锁、`Static` 激光塔和 Ju 87 |
| `Ray.Shape` | `Circle` | 服务端判定截面：`Circle` 圆形、`Rectangle` 矩形 |
| `Ray.Width` | `0` | 圆的直径或矩形全宽，单位为格。`0` 只检测中心线，忽略高度；正值限制在 0.001–16 |
| `Ray.Height` | `null` | 矩形全高，单位为格，限制在 0.001–16；省略时等于 `Ray.Width` |
| `Ray.Rotation` | `0` | 矩形绕光束轴线的旋转角，单位为度，按 360 取余 |
| `Ray.CompensatePlayers` | `true` | 仅对玩家目标启用判定补偿。玩家操作时按射手延迟回溯目标状态；AI 射手（如自动塔）不做延迟回溯 |

`Ray` 的服务端尺寸独立于 `LaserEffect`，不会自动读取视觉宽高、旋转、首尾缩放或辉光。光棱坦克两种模式的视觉截面均为 0.375 × 1.125 格，因此共用武器级的 `Ray`。每束光每次结算只取路径上最近的有效命中，不依次穿透多个目标；连锁等后续效果由 `Ray.Impact` 单独处理。

字符串选项忽略大小写和首尾空格，未知值回退到默认值。示例中的服务端事件覆盖第 0–9 tick；`LaserEffect.Duration` 则从最后一次视觉刷新算起，保留 3 tick，其中最后 2 tick 淡出。仅设置 `Continuous` 不会触发持续结算。两座塔的 `Range` 与各自的 `SeekInfo.MaxSeekRange` 分别显式设为 72（激光塔）和 128（波能塔）；两个字段不会自动联动。

`Sustained` 在服务端按发射点独立计时。切换弹种、载具损毁或卸载会结束当前光束；`Continuous` 收到停止通知后进入淡出。`Pulse` 只显示首次判定，持续判定建议搭配 `Continuous`。齐射的 `ProjectileAmount` 仍表示每个参与位置生成的数量，不增加扣费次数。

扩展事件：`ShootEvent` 按整次操作触发。服务端 `VehicleRayEvent` 按光束触发 `Started`、`Updated`（路径采样）、`Resolved`（到达结算间隔，含未命中）和 `Finished`。通过 `beam.vehicle`、`beam.weapon`、`beam.slot`、`beam.instance` 区分同一载具上的不同光束。

## 弹种覆盖

`AmmoType` 中的 `Override.Salvo` 和 `Override.Ray` 各自替换对应的整个对象，省略整个对象则沿用武器原配置。例如 `"Override": { "Ray": { "Impact": "Static" } }` 会使用默认的 `Instant` 模式，不改变 `Salvo` 或 `LaserEffect`。

`AmmoType` 条目的 `Override.LaserEffect` **替换整个对象**，未写的字段使用特效默认值，不继承原来的环、光晕等。若只想对某一弹种关闭，可写 `"LaserEffect": { "Enabled": false }`。以下为 `Override` 内的示例：

```json
{
  "LaserEffect": {
    "Mode": "Continuous",
    "Color": "0x00FFF6",
    "Width": 0.12,
    "Duration": 3,
    "FadeOut": 2,
    "Flicker": { "Amplitude": 0.08, "Frequency": 4 }
  }
}
```

内置参考：[光棱坦克的脉冲与连续模式](../src/main/resources/data/superbwarfare/sbw/vehicles/prism_tank.json)、[波能塔的 WavePulse 流光](../src/main/resources/data/superbwarfare/sbw/vehicles/waveforce_tower.json)、[激光塔的短脉冲](../src/main/resources/data/superbwarfare/sbw/vehicles/laser_tower.json)、[歼灭者的橙红光晕](../src/main/resources/data/superbwarfare/sbw/vehicles/annihilator.json)。
