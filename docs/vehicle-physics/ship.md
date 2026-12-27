# 船舶引擎与滑行调校

以[快艇模板](templates/ship.json)为例，车辆顶层使用 `"EngineType": "Ship"`。船体 OBB 决定五个浮力采样点的位置。静浮、阻尼和水流采样与两栖地面载具共用，船舶单独计算推进、转向、滑行升力和姿态。各速度均以相对水流的水平速度为准，1 m/s 等于 3.6 km/h。

## EngineInfo

| 字段 | 标准快艇 | 作用 |
| --- | ---: | --- |
| `DesignDraftM` | 自动 | 静止时龙骨采样平面的设计吃水深度。默认取船体高度的 30%，限制在 0.18～0.75 米。手动填写可用 0.08～10 米 |
| `PlaningStartMps` | 4 | 前进超过此速度后逐渐增加滑行升力和抬头角 |
| `PlaningFullMps` | 16 | 达到此速度后滑行效果不再增大，至少比起始速度高 0.5 m/s |
| `PlaningLift` | 0.32 | 最大额外向上力占整船重量的比例，允许 0～0.65。省略时为 0 |
| `PlaningPitchDeg` | 7 | 最大滑行目标抬头角，允许 0～15 度，实际姿态还受浮力分布影响 |
| `TurnBankDeg` | 9 | 满舵且达到额定前进速度时的目标内倾角，允许 0～25 度 |
| `AccelerationMps2` | 9 | 水中满油门起步加速度。随速度提高，水阻逐渐抵消推进力 |
| `KeelGrip` | 5 | 横向阻尼系数，越大越不容易侧滑 |
| `MaxForwardSpeedRate` | 1.5 | 前进速度倍率，基准为 14.5 m/s |
| `MaxBackwardSpeedRate` | 1 | 倒航速度倍率，基准为 9 m/s |
| `SteeringSpeed` | 0.15 | 此值对应最大目标偏航角速度 58 度/秒，低速时舵效减弱 |
| `SprintMultiply` | 1.3 | 加速键按下时的前进极速倍率 |

滑行效果按实际前进速度平滑过渡。松开油门仍有航速时保留效果，倒航、离水、倾覆或成为残骸时关闭。船底接触水量过少时会减弱升力，避免持续向空中加速。排水型船舶可以将 `PlaningLift` 和 `PlaningPitchDeg` 都设为 0。

旧船的 `BodyPitchRate` 和 `BodyRollRate` 为未填写角度时的兼容值。原有的 `Increment`、`Decrement` 和 `Buoyancy` 不再控制船舶运动，分别改用推进加速度、水阻和设计吃水调校。两栖地面载具的 `Buoyancy` 不受影响。

## 螺旋桨

螺旋桨转向跟随油门方向：前进为正转，倒航（油门为负）为反转。转速经过一阶惯性平滑，换向时会先减速到零再反向，停机也会逐渐降速，不会瞬间翻转。服务端只发布有向转速，客户端按同步快照推进 `propellerRot`，并在相邻快照之间用 `propellerRotO → propellerRot` 配合 `partialTick` 插值，因此旋转在低同步频率下仍保持连续。

## 启动、耗能和音效

顶层 `EngineSound` 指定航行循环声。以下字段放在 `EngineInfo` 内。

| 字段 | 用途 |
| --- | --- |
| `EngineStartSound`、`EngineStopSound` | 启动、停机时各播放一次 |
| `EngineIdleSound` | 怠速循环声，与航行声按油门负载交叉淡化 |
| `EngineSoundVolume` | 四种引擎声的总音量 |
| `EngineStartTicks` | 启动等待时间。标准快艇为 22 游戏刻，正常刻率下约 1.1 秒 |
| `EngineStartEnergy` | 每次启动额外消耗的能量 |
| `IdleEnergyCostRate`、`EnergyCostRate` | 怠速和满负载时每游戏刻的能耗 |

标准快艇使用四段专属音效。小快艇保留自己的航行循环声。未配置的船舶音效不会回退到坦克声音。
