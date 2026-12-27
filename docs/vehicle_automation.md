# 载具自动化组件

自动化是 `VehicleEntity` 的可选组件，不再使用 `AutoAimableEntity` 子类。任意载具都可以显式声明自动化；仅有 `SeekInfo`、武器或炮塔不会启用 AI。没有旧子类、旧自动化字段或隐式武器/炮塔选择的兼容层。

## 数据声明

`Automation.ChargeDisplay` 可填写一个控制器的 `Id`，将该通道的充能进度同步到模型脚本的 `vehicle.getChargeProgress()`（0–1）。例如波能塔使用 `"ChargeDisplay": "main"`。不配置时，自动化不会写入载具的显示进度。

在载具 JSON 的顶层添加：

```json
{
  "Automation": {
    "Enabled": true,
    "DefaultActive": false,
    "AllowRadar": true,
    "AllowConfigurator": true,
    "Controllers": [
      { "Id": "main", "Weapon": "Main", "Turret": "main" },
      { "Id": "side", "Weapon": "Secondary", "Turret": "side" }
    ]
  },
  "Weapons": {
    "Main": {
      "SeekInfo": {
        "MinSeekRange": 3,
        "MaxSeekRange": 128,
        "ChangeTargetTime": 60,
        "SeekIterative": 20,
        "MinTargetSize": 0.25,
        "SeekEnergyCost": 5000
      }
    },
    "Secondary": {
      "SeekInfo": { "MaxSeekRange": 48, "SeekIterative": 10 }
    }
  }
}
```

将示例中的 `SeekInfo` 合并到已有的武器定义，保留其他武器字段，并声明 `main`、`side` 两座炮塔。引用区分大小写。载具顶层不再读取 `SeekInfo`，也不从玩家锁定用的 `SeekWeaponInfo` 继承参数。

每个控制器使用对应武器的 `SeekInfo`，支持 `Template` 继承。显式写 `{}` 使用默认值：最小/最大距离 1/64，切换时间 60，扫描间隔 20，最小目标尺寸 0.25，扫描能耗 1000。配置器只显示当前交互组内有效绑定的范围，实际索敌和雷达指定仍逐个检查。

| 字段 | 默认值 | 含义 |
| --- | --- | --- |
| `Automation` | `null` | 未声明则没有自动化组件 |
| `Enabled` | `false` | 显式允许创建组件 |
| `DefaultActive` | `false` | 尚无保存状态时的初始开关；不代替 `Enabled` |
| `AllowRadar` | `true` | 是否接受外部雷达指定的目标；不关闭组件自身索敌 |
| `AllowConfigurator` | `true` | 是否允许炮塔配置器配置目标规则 |
| `Controllers` | `[]` | 每个控制器对应一个武器和一个炮塔 |
| `Controllers[].Id` | `""` | 控制器的唯一标识，也用于保存该控制器状态 |
| `Controllers[].Weapon` | `""` | `Weapons` 中的精确键名 |
| `Controllers[].Turret` | `""` | `Turrets[].Id` 中的精确标识 |

### 校验和失效规则

`DefaultVehicleData.automationBindings()` 每次根据当前声明重新校验，不缓存失效结果：

- 未声明 `Automation` 或 `Enabled: false` 时返回空列表。武器缺少 `SeekInfo` 时警告并跳过该绑定，不影响其他绑定。
- 过滤任何 `Id`、`Weapon`、`Turret` 为空白的条目，以及引用不存在的武器/炮塔。
- 每个控制器 Id、武器、炮塔只能出现一次。按声明顺序保留第一个**有效**条目；无效条目不会占用标识。
- 每个被过滤的条目会写警告；同一份载具定义中的相同警告只记录一次，避免每 tick 重复刷屏。
- 过滤后没有有效控制器时，不创建 AI。不会退回第一个武器、`main` 炮塔或默认索敌配置。

多个控制器各自保留索敌、目标和充能状态，所有者仍由整车共享。模型发射点与炮塔骨骼关联仍沿用现有规则。

## 独立交互

在载具 `OBB` 数组中用 `Turret` 指向炮塔 Id（不是控制器 Id 或武器名）。例如 YX100：

```json
[
  { "Bone": "obb_laser_1", "Part": "Interactive", "Turret": "laser_1" },
  { "Bone": "obb_laser_2", "Part": "Interactive", "Turret": "laser_2" }
]
```

- 潜行空手右键命中的炮塔只切换该炮塔。配置器编辑、复制、粘贴和重置也只针对该炮塔。打开界面后转动视角不会改变编辑对象。
- 没有绑定交互盒的控制器仍共享开关和规则，通过车身操作。所有控制器都有交互盒时，点击车身不会操作任何炮塔。
- 独立开关和规则按炮塔 Id 保存。已有整车配置首次拆分时作为各炮塔的初始值。

## 运行时操作

- 潜行、主手空手右键载具可切换自动化激活状态。首次切换记录操作者为所有者；已有所有者时其他玩家不能切换。
- `DefaultActive` 只决定未保存开关时的初始状态；保存后的激活状态优先。
- `AllowConfigurator: false` 禁用配置器入口，`AllowRadar: false` 拒绝外部雷达指定目标；二者均不自动激活 AI。
- 载具残骸、停用状态、无效/损坏/烧毁的炮塔、丢失武器或被乘员控制的相应武器站均不会继续自动射击。
- 自动化开关、所有者及控制器状态随载具保存；控制器 Id 应保持稳定。

内置 HPJ-11、激光塔和波能塔均声明 `Enabled: true`、`DefaultActive: false`，显式绑定 `Main` 武器和 `main` 炮塔，并保留原有 `SeekInfo` 参数。默认不会自动开火，需要激活。

## 回归验证

可选的生产代码探针（不会启动世界或服务器）：

```powershell
./gradlew --no-configuration-cache -I gradle/probeAutomation.init.gradle probeAutomation
```

探针依赖 `classes`，测试实际序列化默认值/PascalCase/往返、缺失/禁用/缺少 `SeekInfo` 门控、空白/不存在引用、重复控制权、当前数据重校验，以及三套内置配置的真实绑定。它不替代游戏内操作测试：还需验证空手潜行开关与所有者权限、保存/加载、配置器/雷达开关、各控制器独立索敌/射击、乘员接管和炮塔损伤。
