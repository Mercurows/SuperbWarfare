# SuperbWarfare 0.8.9.2 → 0.8.10

适用版本为 Minecraft 1.20.1 / Forge。原有条目对比 `0.8.9.2-1.20` 的 `65d985a644` 与 `superbwarfare` 的 `0f691e0723`（`0.8.10-snapshot`），列出扩展代码、数据包和资源包的主要迁移点。多炮塔一节另记录从 `cd37a64e` 到 `b8144e6b` 的三个提交。

For Minecraft 1.20.1 on Forge. The original entries compare `0.8.9.2-1.20` at `65d985a644` with `superbwarfare` at `0f691e0723` (`0.8.10-snapshot`) and cover the main migration points for extension code, data packs, and resource packs. The multi-turret section also covers the three commits from `cd37a64e` through `b8144e6b`.

类和方法按源码中的完整限定名书写。Kotlin 顶层函数使用包名加函数名。方法签名也使用完整类型名，泛型参数沿用源码中的名称。多炮塔一节在注明所属类后可简写成员名。

Class and method names use their fully qualified source names. Kotlin top-level functions use the package name and function name. Method signatures use fully qualified types and retain the source's generic parameter names. Where an owning class is given, the multi-turret section uses short names for its members.

## 枪械属性、状态与数据加载

*Gun properties, state, and data loading*

- **属性修改链（PMC）重做。** `com.atsuishio.superbwarfare.data.gun.DefaultGunData` 改为 Kotlin `data class`，模板字段以只读属性为主。原来的就地 `com.atsuishio.superbwarfare.data.gun.DefaultGunData.limit()` 改为返回副本的 `com.atsuishio.superbwarfare.data.gun.DefaultGunData.clamped(): com.atsuishio.superbwarfare.data.gun.DefaultGunData`。`com.atsuishio.superbwarfare.data.PMC` 构造器增加可选起点 `computed: DEFAULT_DATA? = null`，新增 `com.atsuishio.superbwarfare.data.PMC.dirtyProps()` 和 `com.atsuishio.superbwarfare.data.PMC.diffSnapshot()`，可查询显式修改的属性。配件在开火模式前应用，充能动作在弹种后、Perk 前应用。

  **Property modifier chain (PMC) overhaul.** `com.atsuishio.superbwarfare.data.gun.DefaultGunData` is now a Kotlin `data class`, with primarily read-only template properties. The in-place `com.atsuishio.superbwarfare.data.gun.DefaultGunData.limit()` method became `com.atsuishio.superbwarfare.data.gun.DefaultGunData.clamped(): com.atsuishio.superbwarfare.data.gun.DefaultGunData`, which returns a clamped copy. The `com.atsuishio.superbwarfare.data.PMC` constructor adds the optional starting value `computed: DEFAULT_DATA? = null`. The new `com.atsuishio.superbwarfare.data.PMC.dirtyProps()` and `com.atsuishio.superbwarfare.data.PMC.diffSnapshot()` methods expose explicitly modified properties. Attachments apply before fire mode modifiers. Charge actions apply after ammo type modifiers and before Perks.

- **属性接口。** `com.atsuishio.superbwarfare.data.Prop.prop` 从 `kotlin.reflect.KMutableProperty1` 改为 `kotlin.reflect.KProperty1`，`com.atsuishio.superbwarfare.data.Prop.transform` 从公开属性改为 `private`，构造器增加可选的 `contextTransform`。

  **Property interface.** `com.atsuishio.superbwarfare.data.Prop.prop` changes from `kotlin.reflect.KMutableProperty1` to `kotlin.reflect.KProperty1`. `com.atsuishio.superbwarfare.data.Prop.transform` becomes `private`, and the constructor adds an optional `contextTransform`.

  - `com.atsuishio.superbwarfare.data.Prop.getDefault(data: DATA, defaultData: DEFAULT_DATA): RESULT` 原先只接受 `data: DEFAULT_DATA`，现在还接收运行时上下文。

    `com.atsuishio.superbwarfare.data.Prop.getDefault(data: DATA, defaultData: DEFAULT_DATA): RESULT` now accepts runtime context in addition to `data: DEFAULT_DATA`.

  - `com.atsuishio.superbwarfare.data.Prop.deserialize(data: DATA, element: kotlinx.serialization.json.JsonElement): RESULT` 在原 `element` 前新增运行时参数。

    `com.atsuishio.superbwarfare.data.Prop.deserialize(data: DATA, element: kotlinx.serialization.json.JsonElement): RESULT` adds the runtime argument before the existing `element` argument.

  - 读取枪械最终属性使用 `com.atsuishio.superbwarfare.data.gun.GunData.get(prop: com.atsuishio.superbwarfare.data.gun.GunProp<*, T>): T`，可用新增的 `com.atsuishio.superbwarfare.data.gun.GunData.invalidateProperties()` 使计算结果失效。

    Read a gun's final property value with `com.atsuishio.superbwarfare.data.gun.GunData.get(prop: com.atsuishio.superbwarfare.data.gun.GunProp<*, T>): T`. The new `com.atsuishio.superbwarfare.data.gun.GunData.invalidateProperties()` method invalidates the computed values.

- **枪械模板入口。**

  **Gun template API.**

  - 移除实例方法 `com.atsuishio.superbwarfare.data.gun.GunData.compute(useCache: kotlin.Boolean = true): com.atsuishio.superbwarfare.data.gun.DefaultGunData` 与静态重载 `com.atsuishio.superbwarfare.data.gun.GunData.compute(stack: net.minecraft.world.item.ItemStack): com.atsuishio.superbwarfare.data.gun.DefaultGunData`。

    Removed the instance method `com.atsuishio.superbwarfare.data.gun.GunData.compute(useCache: kotlin.Boolean = true): com.atsuishio.superbwarfare.data.gun.DefaultGunData` and the static overload `com.atsuishio.superbwarfare.data.gun.GunData.compute(stack: net.minecraft.world.item.ItemStack): com.atsuishio.superbwarfare.data.gun.DefaultGunData`.

  - `com.atsuishio.superbwarfare.data.gun.GunData.from(stack: net.minecraft.world.item.ItemStack): com.atsuishio.superbwarfare.data.gun.GunData` 去掉了第二个参数 `defaultDataSupplier: (() -> com.atsuishio.superbwarfare.data.gun.DefaultGunData)? = null`。

    `com.atsuishio.superbwarfare.data.gun.GunData.from(stack: net.minecraft.world.item.ItemStack): com.atsuishio.superbwarfare.data.gun.GunData` drops its second parameter, `defaultDataSupplier: (() -> com.atsuishio.superbwarfare.data.gun.DefaultGunData)? = null`.

  - 移除 `com.atsuishio.superbwarfare.data.gun.GunData.updateDefaultDataSupplier(supplier: () -> com.atsuishio.superbwarfare.data.gun.DefaultGunData)`。按物品栈指定模板使用 `com.atsuishio.superbwarfare.data.gun.GunData.setDefaultDataId(stack: net.minecraft.world.item.ItemStack, defaultDataId: kotlin.String)`。

    Removed `com.atsuishio.superbwarfare.data.gun.GunData.updateDefaultDataSupplier(supplier: () -> com.atsuishio.superbwarfare.data.gun.DefaultGunData)`. Use `com.atsuishio.superbwarfare.data.gun.GunData.setDefaultDataId(stack: net.minecraft.world.item.ItemStack, defaultDataId: kotlin.String)` to specify a template for an item stack.

- **运行状态和 NBT。** 新增不可变 `com.atsuishio.superbwarfare.data.gun.GunState`、状态字段适配、`com.atsuishio.superbwarfare.data.stack.GunStackStorage` 与默认实现 `com.atsuishio.superbwarfare.data.stack.ItemStackStorage`，移除 `com.atsuishio.superbwarfare.data.gun.NbtVersion`。

  **Runtime state and NBT.** Added immutable `com.atsuishio.superbwarfare.data.gun.GunState`, state field adapters, `com.atsuishio.superbwarfare.data.stack.GunStackStorage`, and its default implementation `com.atsuishio.superbwarfare.data.stack.ItemStackStorage`. Removed `com.atsuishio.superbwarfare.data.gun.NbtVersion`.

  - `com.atsuishio.superbwarfare.data.gun.GunData.update(block: (com.atsuishio.superbwarfare.data.gun.GunState) -> com.atsuishio.superbwarfare.data.gun.GunState): com.atsuishio.superbwarfare.data.gun.GunState` 更新并请求持久化，`com.atsuishio.superbwarfare.data.gun.GunData.updateLocal(block: (com.atsuishio.superbwarfare.data.gun.GunState) -> com.atsuishio.superbwarfare.data.gun.GunState): com.atsuishio.superbwarfare.data.gun.GunState` 更新本地状态。

    `com.atsuishio.superbwarfare.data.gun.GunData.update(block: (com.atsuishio.superbwarfare.data.gun.GunState) -> com.atsuishio.superbwarfare.data.gun.GunState): com.atsuishio.superbwarfare.data.gun.GunState` updates state and requests persistence. `com.atsuishio.superbwarfare.data.gun.GunData.updateLocal(block: (com.atsuishio.superbwarfare.data.gun.GunState) -> com.atsuishio.superbwarfare.data.gun.GunState): com.atsuishio.superbwarfare.data.gun.GunState` updates local state.

  - `com.atsuishio.superbwarfare.data.gun.GunData.batch(block: () -> T): T` 合并写入，`com.atsuishio.superbwarfare.data.gun.GunData.flush()` 提交，`com.atsuishio.superbwarfare.data.gun.GunData.pullFromTag()` 从标签回读。

    `com.atsuishio.superbwarfare.data.gun.GunData.batch(block: () -> T): T` groups writes, `com.atsuishio.superbwarfare.data.gun.GunData.flush()` commits them, and `com.atsuishio.superbwarfare.data.gun.GunData.pullFromTag()` reads state back from the tag.

  - 新增顶层函数 `com.atsuishio.superbwarfare.serialization.encodeToCompoundTag` 和 `com.atsuishio.superbwarfare.serialization.decodeFromCompoundTag`。

    Added the top-level functions `com.atsuishio.superbwarfare.serialization.encodeToCompoundTag` and `com.atsuishio.superbwarfare.serialization.decodeFromCompoundTag`.

- **JSON 编解码统一到 kotlinx.serialization。** 移除 `com.atsuishio.superbwarfare.data.DataLoader.GSON`、`com.atsuishio.superbwarfare.data.DataLoader.JSON_OBJECT_CACHE`、`com.atsuishio.superbwarfare.data.DataLoader.createCommonBuilder(): com.google.gson.GsonBuilder` 和旧的 Gson 类型适配器。新增 `com.atsuishio.superbwarfare.data.DataCodec`、`com.atsuishio.superbwarfare.data.DataValidator`，分别负责数据转换、覆写合并与加载校验。同步数据使用 `com.atsuishio.superbwarfare.data.DataLoader.GeneralData.mapSerializer`。

  **JSON encoding and decoding now use kotlinx.serialization.** Removed `com.atsuishio.superbwarfare.data.DataLoader.GSON`, `com.atsuishio.superbwarfare.data.DataLoader.JSON_OBJECT_CACHE`, `com.atsuishio.superbwarfare.data.DataLoader.createCommonBuilder(): com.google.gson.GsonBuilder`, and the old Gson type adapters. Added `com.atsuishio.superbwarfare.data.DataCodec` for data conversion and override merging, and `com.atsuishio.superbwarfare.data.DataValidator` for load-time validation. Data synchronization uses `com.atsuishio.superbwarfare.data.DataLoader.GeneralData.mapSerializer`.

  - `com.atsuishio.superbwarfare.data.DataLoader.createData(directory: kotlin.String, clazz: java.lang.Class<T>, synced: kotlin.Boolean = false, onReload: java.util.function.Consumer<kotlin.collections.Map<kotlin.String, kotlin.Any>>? = null): com.atsuishio.superbwarfare.data.DataMap<T>` 去掉了原先位于 `synced` 与 `onReload` 之间的 `isKtData: kotlin.Boolean = false`。

    `com.atsuishio.superbwarfare.data.DataLoader.createData(directory: kotlin.String, clazz: java.lang.Class<T>, synced: kotlin.Boolean = false, onReload: java.util.function.Consumer<kotlin.collections.Map<kotlin.String, kotlin.Any>>? = null): com.atsuishio.superbwarfare.data.DataMap<T>` removes `isKtData: kotlin.Boolean = false`, formerly between `synced` and `onReload`.

  - `com.atsuishio.superbwarfare.data.DataLoader.createResource(directory: kotlin.String, clazz: java.lang.Class<T>, onReload: java.util.function.Consumer<kotlin.collections.Map<kotlin.String, kotlin.Any>>? = null): com.atsuishio.superbwarfare.data.DataMap<T>` 去掉了原先位于 `clazz` 与 `onReload` 之间的 `isKtData: kotlin.Boolean = false`。

    `com.atsuishio.superbwarfare.data.DataLoader.createResource(directory: kotlin.String, clazz: java.lang.Class<T>, onReload: java.util.function.Consumer<kotlin.collections.Map<kotlin.String, kotlin.Any>>? = null): com.atsuishio.superbwarfare.data.DataMap<T>` removes `isKtData: kotlin.Boolean = false`, formerly between `clazz` and `onReload`.

- **类型改名。** `com.atsuishio.superbwarfare.data.JsonPropertyModifier` → `com.atsuishio.superbwarfare.data.JsonOverrideApplier`，`com.atsuishio.superbwarfare.data.ObjectToList` → `com.atsuishio.superbwarfare.data.SingleOrList`，`com.atsuishio.superbwarfare.data.StringToObject` → `com.atsuishio.superbwarfare.data.StringOrObject`。数据集和嵌套覆写使用 kotlinx 的 `kotlinx.serialization.json.JsonObject`、`@kotlinx.serialization.Serializable` 与 `@kotlinx.serialization.SerialName`。

  **Type renames.** `com.atsuishio.superbwarfare.data.JsonPropertyModifier` → `com.atsuishio.superbwarfare.data.JsonOverrideApplier`, `com.atsuishio.superbwarfare.data.ObjectToList` → `com.atsuishio.superbwarfare.data.SingleOrList`, and `com.atsuishio.superbwarfare.data.StringToObject` → `com.atsuishio.superbwarfare.data.StringOrObject`. Data sets and nested overrides use kotlinx `kotlinx.serialization.json.JsonObject`, `@kotlinx.serialization.Serializable`, and `@kotlinx.serialization.SerialName`.

## 射击、弹药与换弹

*Firing, ammunition, and reloading*

- **射击接口。** `com.atsuishio.superbwarfare.data.gun.ShootParameters` 的构造器在末尾增加 `power: kotlin.Double = 1.0` 并添加 `@kotlin.jvm.JvmOverloads`，保留独立的 `ammoSupplier`、`shooter` 和锁定目标字段。`com.atsuishio.superbwarfare.data.gun.GunData.shoot` 与 `com.atsuishio.superbwarfare.item.gun.GunItem.shoot` 新增带 `power: kotlin.Double` 的重载。

  **Firing API.** The `com.atsuishio.superbwarfare.data.gun.ShootParameters` constructor appends `power: kotlin.Double = 1.0` and adds `@kotlin.jvm.JvmOverloads`. The separate `ammoSupplier`, `shooter`, and lock-on target fields remain available. `com.atsuishio.superbwarfare.data.gun.GunData.shoot` and `com.atsuishio.superbwarfare.item.gun.GunItem.shoot` add overloads with `power: kotlin.Double`.

- **移除旧射击重载。** 以下入口统一使用 `com.atsuishio.superbwarfare.data.gun.ShootParameters`。旧重载的共同参数为 `shooter: net.minecraft.world.entity.Entity?, level: net.minecraft.server.level.ServerLevel, shootPosition: net.minecraft.world.phys.Vec3, shootDirection: net.minecraft.world.phys.Vec3, data: com.atsuishio.superbwarfare.data.gun.GunData, spread: kotlin.Double, zoom: kotlin.Boolean`。

  **Removed firing overloads.** The entry points below now use `com.atsuishio.superbwarfare.data.gun.ShootParameters`. The old overloads shared the parameters `shooter: net.minecraft.world.entity.Entity?, level: net.minecraft.server.level.ServerLevel, shootPosition: net.minecraft.world.phys.Vec3, shootDirection: net.minecraft.world.phys.Vec3, data: com.atsuishio.superbwarfare.data.gun.GunData, spread: kotlin.Double, zoom: kotlin.Boolean`.

  - `com.atsuishio.superbwarfare.item.gun.GunItem.beforeShoot(parameters: com.atsuishio.superbwarfare.data.gun.ShootParameters)`。移除仅含上述七个参数的重载。

    `com.atsuishio.superbwarfare.item.gun.GunItem.beforeShoot(parameters: com.atsuishio.superbwarfare.data.gun.ShootParameters)` replaces the overload that took only those seven parameters.

  - `com.atsuishio.superbwarfare.item.gun.GunItem.afterShoot(parameters: com.atsuishio.superbwarfare.data.gun.ShootParameters)`、`com.atsuishio.superbwarfare.item.gun.GunItem.shoot(parameters: com.atsuishio.superbwarfare.data.gun.ShootParameters)` 和 `com.atsuishio.superbwarfare.item.gun.GunItem.shootBullet(parameters: com.atsuishio.superbwarfare.data.gun.ShootParameters): kotlin.Boolean`。移除在上述七个参数后接 `uuid: java.util.UUID?` 的重载。

    `com.atsuishio.superbwarfare.item.gun.GunItem.afterShoot(parameters: com.atsuishio.superbwarfare.data.gun.ShootParameters)`, `com.atsuishio.superbwarfare.item.gun.GunItem.shoot(parameters: com.atsuishio.superbwarfare.data.gun.ShootParameters)`, and `com.atsuishio.superbwarfare.item.gun.GunItem.shootBullet(parameters: com.atsuishio.superbwarfare.data.gun.ShootParameters): kotlin.Boolean` replace the overloads that appended `uuid: java.util.UUID?` to those seven parameters.

  - 新增可覆写的 `com.atsuishio.superbwarfare.item.gun.GunItem.onProjectileCreated(data: com.atsuishio.superbwarfare.data.gun.GunData, entity: net.minecraft.world.entity.Entity)` 与 `com.atsuishio.superbwarfare.item.gun.GunItem.onProjectileCreated(parameters: com.atsuishio.superbwarfare.data.gun.ShootParameters, entity: net.minecraft.world.entity.Entity)`。

    Added the overridable hooks `com.atsuishio.superbwarfare.item.gun.GunItem.onProjectileCreated(data: com.atsuishio.superbwarfare.data.gun.GunData, entity: net.minecraft.world.entity.Entity)` and `com.atsuishio.superbwarfare.item.gun.GunItem.onProjectileCreated(parameters: com.atsuishio.superbwarfare.data.gun.ShootParameters, entity: net.minecraft.world.entity.Entity)`.

- **换弹和拉栓由数据定义事件。** 新增 `com.atsuishio.superbwarfare.data.gun.GunActionStep`、`com.atsuishio.superbwarfare.data.gun.GunActionStepExecutor` 及 `ActionSteps` 数据。弹匣容量支持多档，`DrumLevels` 和 `ReloadTypesWithAttachment` 为不同档位和配件提供换弹配置。开膛待击、膛内留弹和战术装填分别由 `OpenBolt`、`HasBarrelBullet`、`TacticalReload` 控制。

  **Data-driven reload and bolt events.** Added `com.atsuishio.superbwarfare.data.gun.GunActionStep`, `com.atsuishio.superbwarfare.data.gun.GunActionStepExecutor`, and `ActionSteps` data. Magazines support multiple capacity tiers. `DrumLevels` and `ReloadTypesWithAttachment` configure reload behavior by tier and attachment. `OpenBolt`, `HasBarrelBullet`, and `TacticalReload` control open-bolt operation, chambered rounds, and tactical reloads, respectively.

  - 移除 `com.atsuishio.superbwarfare.item.gun.GunItem.addReloadTimeBehavior(behaviors: kotlin.collections.MutableMap<kotlin.Int, java.util.function.Consumer<com.atsuishio.superbwarfare.data.gun.GunData>?>?)` 和 `com.atsuishio.superbwarfare.item.gun.GunItem.addBoltTimeBehavior(behaviors: kotlin.collections.MutableMap<kotlin.Int, java.util.function.Consumer<com.atsuishio.superbwarfare.data.gun.GunData>?>?)`，以及对应的两张回调表。

    Removed `com.atsuishio.superbwarfare.item.gun.GunItem.addReloadTimeBehavior(behaviors: kotlin.collections.MutableMap<kotlin.Int, java.util.function.Consumer<com.atsuishio.superbwarfare.data.gun.GunData>?>?)` and `com.atsuishio.superbwarfare.item.gun.GunItem.addBoltTimeBehavior(behaviors: kotlin.collections.MutableMap<kotlin.Int, java.util.function.Consumer<com.atsuishio.superbwarfare.data.gun.GunData>?>?)` along with their callback maps.

  - 移除 `com.atsuishio.superbwarfare.item.gun.GunItem.hideBulletChainBelowShots(): kotlin.Int` 和 `com.atsuishio.superbwarfare.item.gun.GunItem.whenNoAmmo(data: com.atsuishio.superbwarfare.data.gun.GunData)`。

    Removed `com.atsuishio.superbwarfare.item.gun.GunItem.hideBulletChainBelowShots(): kotlin.Int` and `com.atsuishio.superbwarfare.item.gun.GunItem.whenNoAmmo(data: com.atsuishio.superbwarfare.data.gun.GunData)`.

- **弹种可同时消耗多种资源。** `com.atsuishio.superbwarfare.data.gun.AmmoConsumer` 改为数据类，通过 `com.atsuishio.superbwarfare.data.gun.AmmoSource` 解析 `Ammo` 的单值或列表。第一项负责装填和备弹显示，其余项随每次射击检查并扣除。

  **Ammo types can consume multiple resources.** `com.atsuishio.superbwarfare.data.gun.AmmoConsumer` is now a data class that uses `com.atsuishio.superbwarfare.data.gun.AmmoSource` to parse `Ammo` as a single value or a list. The first entry supplies reloads and the reserve ammo display. Each shot checks and consumes the remaining entries.

  - 移除 `com.atsuishio.superbwarfare.data.gun.AmmoConsumer.initialized(): kotlin.Boolean` 和 `com.atsuishio.superbwarfare.data.gun.AmmoConsumer.init()`，现用 `com.atsuishio.superbwarfare.data.gun.AmmoConsumer.isValid(): kotlin.Boolean` 查询有效性。

    Removed `com.atsuishio.superbwarfare.data.gun.AmmoConsumer.initialized(): kotlin.Boolean` and `com.atsuishio.superbwarfare.data.gun.AmmoConsumer.init()`. Use `com.atsuishio.superbwarfare.data.gun.AmmoConsumer.isValid(): kotlin.Boolean` to check validity.

  - `com.atsuishio.superbwarfare.data.gun.AmmoConsumer.consume(data: com.atsuishio.superbwarfare.data.gun.GunData, shooter: net.minecraft.world.entity.Entity?, count: kotlin.Int): kotlin.Int` 的 `shooter` 从 `net.minecraft.world.entity.Entity` 改为 `net.minecraft.world.entity.Entity?`。

    In `com.atsuishio.superbwarfare.data.gun.AmmoConsumer.consume(data: com.atsuishio.superbwarfare.data.gun.GunData, shooter: net.minecraft.world.entity.Entity?, count: kotlin.Int): kotlin.Int`, `shooter` changes from `net.minecraft.world.entity.Entity` to `net.minecraft.world.entity.Entity?`.

- **能量弹匣与无限弹药。** `AmmoCostPerShoot` 表示一次射击的弹药消耗，`FuelPerAmmo` 表示弹匣型能量武器装填和退弹时的 FE 换算率，无弹匣能量武器直接消耗 FE。新增 `com.atsuishio.superbwarfare.capability.entity.InfiniteAmmoCapability` 和 `/sbw ammo infinite`。

  **Energy magazines and infinite ammo.** `AmmoCostPerShoot` sets the ammo cost per shot. `FuelPerAmmo` sets the FE conversion rate when loading or unloading an energy magazine. Energy weapons without magazines consume FE directly. Added `com.atsuishio.superbwarfare.capability.entity.InfiniteAmmoCapability` and `/sbw ammo infinite`.

  - 新增 `com.atsuishio.superbwarfare.data.gun.GunData.primaryAmmoCostPerShoot(): kotlin.Int`、`com.atsuishio.superbwarfare.data.gun.GunData.hasEnoughPrimaryAmmoToShoot(entity: net.minecraft.world.entity.Entity?): kotlin.Boolean` 和 `com.atsuishio.superbwarfare.data.gun.GunData.isEnergyMagazine(): kotlin.Boolean`。

    Added `com.atsuishio.superbwarfare.data.gun.GunData.primaryAmmoCostPerShoot(): kotlin.Int`, `com.atsuishio.superbwarfare.data.gun.GunData.hasEnoughPrimaryAmmoToShoot(entity: net.minecraft.world.entity.Entity?): kotlin.Boolean`, and `com.atsuishio.superbwarfare.data.gun.GunData.isEnergyMagazine(): kotlin.Boolean`.

- **开火和操控配置扩展。** 新增充能动作 `com.atsuishio.superbwarfare.data.gun.ChargeAction`，以及散布图案 `SpreadPattern`、全局 `RpmMultiplier`、辅助瞄准 `AimAssist`、能量恢复等属性。拟真射击可让射出方向跟随武器姿态，准星与命中提示随之更新。新增 `com.atsuishio.superbwarfare.event.GunEventHandler.gunTick(shooter: net.minecraft.world.entity.Entity?, data: com.atsuishio.superbwarfare.data.gun.GunData, inMainHand: kotlin.Boolean, environmentRate: kotlin.Double)`，保留原三参数重载。

  **Expanded firing and handling settings.** Added the `com.atsuishio.superbwarfare.data.gun.ChargeAction` charge action, `SpreadPattern` for spread patterns, a global `RpmMultiplier`, `AimAssist`, and energy regeneration settings. Realistic shooting can align the shot with the weapon's pose and updates the crosshair and hit indicator accordingly. Added `com.atsuishio.superbwarfare.event.GunEventHandler.gunTick(shooter: net.minecraft.world.entity.Entity?, data: com.atsuishio.superbwarfare.data.gun.GunData, inMainHand: kotlin.Boolean, environmentRate: kotlin.Double)` and retained the three-parameter overload.

## 枪械配件、皮肤与下挂副武器

*Gun attachments, skins, and underbarrel weapons*

- **配件系统重做。** 原有按整数档位取配件的方式扩展为资源 ID 和每槽 NBT。新增服务端数据集 `sbw/attachments`、`com.atsuishio.superbwarfare.data.attachment.AttachmentDefinition`、`com.atsuishio.superbwarfare.data.gun.AttachmentOption`、`com.atsuishio.superbwarfare.data.attachment.AttachmentSlots`、`com.atsuishio.superbwarfare.item.attachment.AttachmentProvider` 与 `com.atsuishio.superbwarfare.item.attachment.BasicAttachmentItem`。

  **Attachment system overhaul.** The integer-tier attachment system now supports resource IDs and per-slot NBT. Added the server-side data set `sbw/attachments` and the types `com.atsuishio.superbwarfare.data.attachment.AttachmentDefinition`, `com.atsuishio.superbwarfare.data.gun.AttachmentOption`, `com.atsuishio.superbwarfare.data.attachment.AttachmentSlots`, `com.atsuishio.superbwarfare.item.attachment.AttachmentProvider`, and `com.atsuishio.superbwarfare.item.attachment.BasicAttachmentItem`.

  - 新增 `com.atsuishio.superbwarfare.data.gun.subdata.Attachment.id(type: com.atsuishio.superbwarfare.data.gun.value.AttachmentType): net.minecraft.resources.ResourceLocation?`。旧的 `com.atsuishio.superbwarfare.data.gun.subdata.Attachment.get(type: com.atsuishio.superbwarfare.data.gun.value.AttachmentType): kotlin.Int` 和 `com.atsuishio.superbwarfare.data.gun.subdata.Attachment.set(type: com.atsuishio.superbwarfare.data.gun.value.AttachmentType, value: kotlin.Int)` 仍可用于读取和写入旧整数槽位。

    Added `com.atsuishio.superbwarfare.data.gun.subdata.Attachment.id(type: com.atsuishio.superbwarfare.data.gun.value.AttachmentType): net.minecraft.resources.ResourceLocation?`. `com.atsuishio.superbwarfare.data.gun.subdata.Attachment.get(type: com.atsuishio.superbwarfare.data.gun.value.AttachmentType): kotlin.Int` and `com.atsuishio.superbwarfare.data.gun.subdata.Attachment.set(type: com.atsuishio.superbwarfare.data.gun.value.AttachmentType, value: kotlin.Int)` can still read and write legacy integer slots.

- **槽位和兼容性。** `com.atsuishio.superbwarfare.data.gun.value.AttachmentType.BARREL` → `com.atsuishio.superbwarfare.data.gun.value.AttachmentType.MUZZLE`，对应数据名 `Barrel` → `Muzzle`。新增副武器、吊坠及上下左右导轨槽。枪械以 `AvailableAttachments` 和 `AttachmentConflicts` 定义适配，可用列表支持物品 ID、标签和 `!` 排除。

  **Slots and compatibility.** `com.atsuishio.superbwarfare.data.gun.value.AttachmentType.BARREL` → `com.atsuishio.superbwarfare.data.gun.value.AttachmentType.MUZZLE`, with the data name changing from `Barrel` to `Muzzle`. Added slots for secondary weapons, charms, and top, bottom, left, and right rails. Guns define compatibility through `AvailableAttachments` and `AttachmentConflicts`. Availability lists support item IDs, tags, and `!` exclusions.

  - `com.atsuishio.superbwarfare.item.gun.GunItem.hasCustomBarrel(data: com.atsuishio.superbwarfare.data.gun.GunData)` 移除，由 `com.atsuishio.superbwarfare.item.gun.GunItem.hasCustomMuzzle(data: com.atsuishio.superbwarfare.data.gun.GunData)` 和 `com.atsuishio.superbwarfare.item.gun.GunItem.hasCustomAttachment(data: com.atsuishio.superbwarfare.data.gun.GunData, type: com.atsuishio.superbwarfare.data.gun.value.AttachmentType)` 接替。

    Removed `com.atsuishio.superbwarfare.item.gun.GunItem.hasCustomBarrel(data: com.atsuishio.superbwarfare.data.gun.GunData)`. Use `com.atsuishio.superbwarfare.item.gun.GunItem.hasCustomMuzzle(data: com.atsuishio.superbwarfare.data.gun.GunData)` and `com.atsuishio.superbwarfare.item.gun.GunItem.hasCustomAttachment(data: com.atsuishio.superbwarfare.data.gun.GunData, type: com.atsuishio.superbwarfare.data.gun.value.AttachmentType)`.

  - 新增 `com.atsuishio.superbwarfare.data.gun.GunData.availableAttachments(slot: com.atsuishio.superbwarfare.data.gun.value.AttachmentType): kotlin.collections.List<net.minecraft.resources.ResourceLocation>`、`com.atsuishio.superbwarfare.data.gun.GunData.attachmentOption(slot: com.atsuishio.superbwarfare.data.gun.value.AttachmentType, id: net.minecraft.resources.ResourceLocation): com.atsuishio.superbwarfare.data.gun.AttachmentOption?` 和 `com.atsuishio.superbwarfare.data.gun.GunData.canInstall(slot: com.atsuishio.superbwarfare.data.gun.value.AttachmentType, id: net.minecraft.resources.ResourceLocation): kotlin.Boolean`。

    Added `com.atsuishio.superbwarfare.data.gun.GunData.availableAttachments(slot: com.atsuishio.superbwarfare.data.gun.value.AttachmentType): kotlin.collections.List<net.minecraft.resources.ResourceLocation>`, `com.atsuishio.superbwarfare.data.gun.GunData.attachmentOption(slot: com.atsuishio.superbwarfare.data.gun.value.AttachmentType, id: net.minecraft.resources.ResourceLocation): com.atsuishio.superbwarfare.data.gun.AttachmentOption?`, and `com.atsuishio.superbwarfare.data.gun.GunData.canInstall(slot: com.atsuishio.superbwarfare.data.gun.value.AttachmentType, id: net.minecraft.resources.ResourceLocation): kotlin.Boolean`.

- **配件能力。** 支持组合瞄具、可调倍率和移动变倍、瞄具增高架、刺刀、枪盾、脚架、测距仪、激光、手电及带摆动效果的吊坠。配件可修改枪械属性、资源和安装点位，并支持旋转、偏移、换肤、激光染色。手电支持常亮和爆闪，改装界面可按配件操作灯光模式，长按灯光快捷键可关闭全部激光和手电。

  **Attachment capabilities.** Supports combined optics, adjustable magnification and zoom transitions, risers, bayonets, gun shields, bipods, rangefinders, lasers, flashlights, and swinging charms. Attachments can modify gun properties, resources, and mounting points, with support for rotation, offsets, skins, and laser colors. Flashlights support steady and strobe modes. The customization screen sets lighting modes per attachment, and holding the light key switches off all lasers and flashlights.

- **配件改装与分享。** 改装界面迁移到 ApricityUI，加入属性展示、兼容配件查询和改枪码。新增 `sbw/gun_skins`、`com.atsuishio.superbwarfare.data.gun_skin.GunSkin` 和枪身换肤入口，配件皮肤有独立数据。

  **Customization and sharing.** The ApricityUI customization screen shows stats, lists compatible attachments, and supports loadout codes. Added `sbw/gun_skins`, `com.atsuishio.superbwarfare.data.gun_skin.GunSkin`, and an entry point for changing gun skins. Attachment skins have their own data.

  - `com.atsuishio.superbwarfare.data.attachment.GunModificationCode.encode(preset: com.atsuishio.superbwarfare.data.attachment.GunModificationPreset): kotlin.String` 与 `com.atsuishio.superbwarfare.data.attachment.GunModificationCode.decode(code: kotlin.String): com.atsuishio.superbwarfare.data.attachment.GunModificationPreset` 负责格式转换。

    `com.atsuishio.superbwarfare.data.attachment.GunModificationCode.encode(preset: com.atsuishio.superbwarfare.data.attachment.GunModificationPreset): kotlin.String` and `com.atsuishio.superbwarfare.data.attachment.GunModificationCode.decode(code: kotlin.String): com.atsuishio.superbwarfare.data.attachment.GunModificationPreset` convert loadout codes.

  - `com.atsuishio.superbwarfare.data.attachment.GunModificationService.capture(data: com.atsuishio.superbwarfare.data.gun.GunData): com.atsuishio.superbwarfare.data.attachment.GunModificationPreset`、`com.atsuishio.superbwarfare.data.attachment.GunModificationService.prepare(data: com.atsuishio.superbwarfare.data.gun.GunData, preset: com.atsuishio.superbwarfare.data.attachment.GunModificationPreset, player: net.minecraft.world.entity.player.Player): com.atsuishio.superbwarfare.data.attachment.GunModificationService.Prepared` 和 `com.atsuishio.superbwarfare.data.attachment.GunModificationService.apply(player: net.minecraft.server.level.ServerPlayer, data: com.atsuishio.superbwarfare.data.gun.GunData, prepared: com.atsuishio.superbwarfare.data.attachment.GunModificationService.Prepared)` 负责读取、校验和应用。

    `com.atsuishio.superbwarfare.data.attachment.GunModificationService.capture(data: com.atsuishio.superbwarfare.data.gun.GunData): com.atsuishio.superbwarfare.data.attachment.GunModificationPreset`, `com.atsuishio.superbwarfare.data.attachment.GunModificationService.prepare(data: com.atsuishio.superbwarfare.data.gun.GunData, preset: com.atsuishio.superbwarfare.data.attachment.GunModificationPreset, player: net.minecraft.world.entity.player.Player): com.atsuishio.superbwarfare.data.attachment.GunModificationService.Prepared`, and `com.atsuishio.superbwarfare.data.attachment.GunModificationService.apply(player: net.minecraft.server.level.ServerPlayer, data: com.atsuishio.superbwarfare.data.gun.GunData, prepared: com.atsuishio.superbwarfare.data.attachment.GunModificationService.Prepared)` capture, validate, and apply loadouts.

- **副武器保持独立运行状态。** 新增 `com.atsuishio.superbwarfare.item.attachment.SubWeaponItem`、`com.atsuishio.superbwarfare.data.attachment.SubWeaponInfo`、`com.atsuishio.superbwarfare.data.gun.subweapon.SubWeaponRuntime` 和 `com.atsuishio.superbwarfare.data.gun.ActiveGun`。GP-25 等配件可展开、收起，展开时开火、换弹和 HUD 切换到副武器。

  **Independent secondary weapon state.** Added `com.atsuishio.superbwarfare.item.attachment.SubWeaponItem`, `com.atsuishio.superbwarfare.data.attachment.SubWeaponInfo`, `com.atsuishio.superbwarfare.data.gun.subweapon.SubWeaponRuntime`, and `com.atsuishio.superbwarfare.data.gun.ActiveGun`. Attachments such as the GP-25 can be deployed or stowed. Deploying one switches firing, reloading, and the HUD to the secondary weapon.

  - `com.atsuishio.superbwarfare.data.gun.ActiveGun.dataOf(player: net.minecraft.world.entity.player.Player): com.atsuishio.superbwarfare.data.gun.GunData?` 和 `com.atsuishio.superbwarfare.data.gun.ActiveGun.stackOf(player: net.minecraft.world.entity.player.Player): net.minecraft.world.item.ItemStack` 返回当前武器。`com.atsuishio.superbwarfare.data.gun.ActiveGun.mainGun(player: net.minecraft.world.entity.player.Player): com.atsuishio.superbwarfare.data.gun.GunData?` 返回主手枪数据。

    `com.atsuishio.superbwarfare.data.gun.ActiveGun.dataOf(player: net.minecraft.world.entity.player.Player): com.atsuishio.superbwarfare.data.gun.GunData?` and `com.atsuishio.superbwarfare.data.gun.ActiveGun.stackOf(player: net.minecraft.world.entity.player.Player): net.minecraft.world.item.ItemStack` return the active weapon. `com.atsuishio.superbwarfare.data.gun.ActiveGun.mainGun(player: net.minecraft.world.entity.player.Player): com.atsuishio.superbwarfare.data.gun.GunData?` returns the main-hand gun data.

- **部署与枪盾。** 新增 `com.atsuishio.superbwarfare.block.TripodBlock`、`com.atsuishio.superbwarfare.event.DeployedWeaponHandler`、`com.atsuishio.superbwarfare.event.ShieldRuntime` 及部署、盾量 HUD。部署武器可使用枪盾。新增可覆写的 `com.atsuishio.superbwarfare.item.gun.GunItem.onUseActionPress(player: net.minecraft.world.entity.player.Player, stack: net.minecraft.world.item.ItemStack, data: com.atsuishio.superbwarfare.data.gun.GunData): kotlin.Boolean` 和 `com.atsuishio.superbwarfare.item.gun.GunItem.onUseActionRelease(player: net.minecraft.world.entity.player.Player, stack: net.minecraft.world.item.ItemStack, data: com.atsuishio.superbwarfare.data.gun.GunData): kotlin.Boolean`。

  **Deployment and gun shields.** Added `com.atsuishio.superbwarfare.block.TripodBlock`, `com.atsuishio.superbwarfare.event.DeployedWeaponHandler`, `com.atsuishio.superbwarfare.event.ShieldRuntime`, and HUD indicators for deployment and shield health. Deployed weapons can use gun shields. Added the overridable hooks `com.atsuishio.superbwarfare.item.gun.GunItem.onUseActionPress(player: net.minecraft.world.entity.player.Player, stack: net.minecraft.world.item.ItemStack, data: com.atsuishio.superbwarfare.data.gun.GunData): kotlin.Boolean` and `com.atsuishio.superbwarfare.item.gun.GunItem.onUseActionRelease(player: net.minecraft.world.entity.player.Player, stack: net.minecraft.world.item.ItemStack, data: com.atsuishio.superbwarfare.data.gun.GunData): kotlin.Boolean`.

## 近战与 Perk

*Melee and Perks*

- **近战系统重做。** 新增 `com.atsuishio.superbwarfare.item.gun.MeleeGunItem`、`com.atsuishio.superbwarfare.data.gun.GunType.MELEE`、`com.atsuishio.superbwarfare.data.gun.melee.MeleeAction`、`com.atsuishio.superbwarfare.data.gun.melee.ResolvedMeleeAction`、`com.atsuishio.superbwarfare.tools.MeleeQuery` 及 `sbw/melee_effects`。刀、锤、警棍、钢管、刺雷等使用共用框架。数据可定义连段、命中时机、扫击范围、重击、蓄力和刺刀冲锋。近战计算接入原版攻击伤害、攻击速度和全局 RPM 加成，部分近战武器可以采掘方块。移除 `com.atsuishio.superbwarfare.item.weapon.ElectricBatonItem`、`com.atsuishio.superbwarfare.item.weapon.SteelPipeItem`、`com.atsuishio.superbwarfare.item.weapon.TBatonItem` 等旧专用类，`com.atsuishio.superbwarfare.item.weapon.HammerItem` 移至 `com.atsuishio.superbwarfare.item.gun.special.HammerItem`，`com.atsuishio.superbwarfare.item.LungeMine` 由 `com.atsuishio.superbwarfare.item.LungeMineItem` 接替。

  **Melee overhaul.** Added `com.atsuishio.superbwarfare.item.gun.MeleeGunItem`, `com.atsuishio.superbwarfare.data.gun.GunType.MELEE`, `com.atsuishio.superbwarfare.data.gun.melee.MeleeAction`, `com.atsuishio.superbwarfare.data.gun.melee.ResolvedMeleeAction`, `com.atsuishio.superbwarfare.tools.MeleeQuery`, and `sbw/melee_effects`. Blades, hammers, batons, steel pipes, lunge mines, and other weapons share a framework. Data can define combos, hit timing, sweep range, heavy attacks, charging, and bayonet charges. Melee calculations use vanilla attack damage, attack speed, and the global RPM bonus. Some melee weapons can mine blocks. Removed specialized classes including `com.atsuishio.superbwarfare.item.weapon.ElectricBatonItem`, `com.atsuishio.superbwarfare.item.weapon.SteelPipeItem`, and `com.atsuishio.superbwarfare.item.weapon.TBatonItem`. Moved `com.atsuishio.superbwarfare.item.weapon.HammerItem` to `com.atsuishio.superbwarfare.item.gun.special.HammerItem` and replaced `com.atsuishio.superbwarfare.item.LungeMine` with `com.atsuishio.superbwarfare.item.LungeMineItem`.

- **近战请求与可见性。** `com.atsuishio.superbwarfare.network.message.send.MeleeAttackMessage` 从单一目标 UUID 列表改为携带武器来源 `source`、动作序号 `actionIndex`、目标信息、挥击编号、命中帧序号及重击标志。

  **Melee requests and method visibility.** `com.atsuishio.superbwarfare.network.message.send.MeleeAttackMessage` now carries the weapon source (`source`), action index (`actionIndex`), target information, swing ID, hit-frame index, and a heavy-attack flag in place of the previous list of target UUIDs.

  - 移除原公开方法 `com.atsuishio.superbwarfare.network.message.send.MeleeAttackMessage.attack(attacker: net.minecraft.world.entity.player.Player, targets: kotlin.collections.List<net.minecraft.world.entity.Entity>)`。新的 `com.atsuishio.superbwarfare.network.message.send.MeleeAttackMessage.attack(attacker: net.minecraft.world.entity.player.Player, data: com.atsuishio.superbwarfare.data.gun.GunData, headshotMultiplier: kotlin.Double, legshotMultiplier: kotlin.Double, action: com.atsuishio.superbwarfare.data.gun.melee.ResolvedMeleeAction, meleeSound: com.atsuishio.superbwarfare.data.gun.MeleeSound?, targets: kotlin.collections.List<com.atsuishio.superbwarfare.network.message.send.MeleeAttackMessage.TargetPayload>, effects: com.atsuishio.superbwarfare.data.gun.melee.MeleeEffectDispatcher, chargeStrike: kotlin.Boolean): kotlin.Boolean` 为 `private`。

    Removed the public method `com.atsuishio.superbwarfare.network.message.send.MeleeAttackMessage.attack(attacker: net.minecraft.world.entity.player.Player, targets: kotlin.collections.List<net.minecraft.world.entity.Entity>)`. The new `com.atsuishio.superbwarfare.network.message.send.MeleeAttackMessage.attack(attacker: net.minecraft.world.entity.player.Player, data: com.atsuishio.superbwarfare.data.gun.GunData, headshotMultiplier: kotlin.Double, legshotMultiplier: kotlin.Double, action: com.atsuishio.superbwarfare.data.gun.melee.ResolvedMeleeAction, meleeSound: com.atsuishio.superbwarfare.data.gun.MeleeSound?, targets: kotlin.collections.List<com.atsuishio.superbwarfare.network.message.send.MeleeAttackMessage.TargetPayload>, effects: com.atsuishio.superbwarfare.data.gun.melee.MeleeEffectDispatcher, chargeStrike: kotlin.Boolean): kotlin.Boolean` is `private`.

- **Perk 槽位与回调。** 新增共振基座和高级重塑界面。生存模式每类默认有一个槽位，默认每提升 10 级再解锁一个。

  **Perk slots and callbacks.** Added the Resonance Base and the advanced reforging screen. Survival mode defaults to one slot per category and unlocks one additional slot every 10 levels by default.

  - `com.atsuishio.superbwarfare.data.gun.GunData.availablePerks(creative: kotlin.Boolean = false): kotlin.collections.List<com.atsuishio.superbwarfare.perk.Perk>`、`com.atsuishio.superbwarfare.data.gun.GunData.canApplyPerk(perk: com.atsuishio.superbwarfare.perk.Perk, creative: kotlin.Boolean = false): kotlin.Boolean` 新增创造模式参数，通过 `@kotlin.jvm.JvmOverloads` 保留原 Java 重载。

    `com.atsuishio.superbwarfare.data.gun.GunData.availablePerks(creative: kotlin.Boolean = false): kotlin.collections.List<com.atsuishio.superbwarfare.perk.Perk>` and `com.atsuishio.superbwarfare.data.gun.GunData.canApplyPerk(perk: com.atsuishio.superbwarfare.perk.Perk, creative: kotlin.Boolean = false): kotlin.Boolean` add a creative-mode parameter and retain the original Java overloads through `@kotlin.jvm.JvmOverloads`.

  - `com.atsuishio.superbwarfare.perk.Perk.onMeleeAttack(data: com.atsuishio.superbwarfare.data.gun.GunData, instance: com.atsuishio.superbwarfare.perk.PerkInstance, target: net.minecraft.world.entity.Entity, source: net.minecraft.world.damagesource.DamageSource, context: com.atsuishio.superbwarfare.perk.MeleeAttackContext.Entry?)` 和 `com.atsuishio.superbwarfare.perk.Perk.onMeleeSwing(data: com.atsuishio.superbwarfare.data.gun.GunData, instance: com.atsuishio.superbwarfare.perk.PerkInstance, entity: net.minecraft.world.entity.Entity?, context: com.atsuishio.superbwarfare.perk.MeleeAttackContext.Entry?)` 新增可选空值的上下文重载，原回调仍会执行。

    `com.atsuishio.superbwarfare.perk.Perk.onMeleeAttack(data: com.atsuishio.superbwarfare.data.gun.GunData, instance: com.atsuishio.superbwarfare.perk.PerkInstance, target: net.minecraft.world.entity.Entity, source: net.minecraft.world.damagesource.DamageSource, context: com.atsuishio.superbwarfare.perk.MeleeAttackContext.Entry?)` and `com.atsuishio.superbwarfare.perk.Perk.onMeleeSwing(data: com.atsuishio.superbwarfare.data.gun.GunData, instance: com.atsuishio.superbwarfare.perk.PerkInstance, entity: net.minecraft.world.entity.Entity?, context: com.atsuishio.superbwarfare.perk.MeleeAttackContext.Entry?)` add overloads with nullable context. The original callbacks still run.

  - 新增 `com.atsuishio.superbwarfare.perk.Perk.afterShoot(data: com.atsuishio.superbwarfare.data.gun.GunData, instance: com.atsuishio.superbwarfare.perk.PerkInstance, shooter: net.minecraft.world.entity.Entity?)`、`com.atsuishio.superbwarfare.perk.Perk.getModifiedMeleeDamage(damage: kotlin.Float, data: com.atsuishio.superbwarfare.data.gun.GunData, instance: com.atsuishio.superbwarfare.perk.PerkInstance, target: net.minecraft.world.entity.Entity, source: net.minecraft.world.damagesource.DamageSource): kotlin.Float`、`com.atsuishio.superbwarfare.perk.Perk.onMeleeDamage(damage: kotlin.Float, data: com.atsuishio.superbwarfare.data.gun.GunData, instance: com.atsuishio.superbwarfare.perk.PerkInstance, target: net.minecraft.world.entity.Entity, source: net.minecraft.world.damagesource.DamageSource)`，以及近战投射物的发射和效果钩子。

    Added `com.atsuishio.superbwarfare.perk.Perk.afterShoot(data: com.atsuishio.superbwarfare.data.gun.GunData, instance: com.atsuishio.superbwarfare.perk.PerkInstance, shooter: net.minecraft.world.entity.Entity?)`, `com.atsuishio.superbwarfare.perk.Perk.getModifiedMeleeDamage(damage: kotlin.Float, data: com.atsuishio.superbwarfare.data.gun.GunData, instance: com.atsuishio.superbwarfare.perk.PerkInstance, target: net.minecraft.world.entity.Entity, source: net.minecraft.world.damagesource.DamageSource): kotlin.Float`, `com.atsuishio.superbwarfare.perk.Perk.onMeleeDamage(damage: kotlin.Float, data: com.atsuishio.superbwarfare.data.gun.GunData, instance: com.atsuishio.superbwarfare.perk.PerkInstance, target: net.minecraft.world.entity.Entity, source: net.minecraft.world.damagesource.DamageSource)`, and hooks for spawning melee projectiles and applying their effects.

- **投射物 Perk。** 新增 `com.atsuishio.superbwarfare.entity.projectile.PerkAwareProjectile`，重塑的重力球、闪电球和光束类投射物可记录发射时的 Perk 并分发命中回调。现有 `com.atsuishio.superbwarfare.entity.projectile.ProjectileEntity` 的弹体属性扩展了友方治疗和爆炸穿透。新增 `com.atsuishio.superbwarfare.perk.js.JsPerk.onHit(attacker: net.minecraft.world.entity.LivingEntity, data: com.atsuishio.superbwarfare.data.gun.GunData, instance: com.atsuishio.superbwarfare.perk.PerkInstance, target: net.minecraft.world.entity.Entity, projectile: net.minecraft.world.entity.Entity?)` 重载。投射物存在时，JS 回调会在前五个参数后多收到一个 `com.atsuishio.superbwarfare.perk.js.ProjectileProxy`。部分武器新增刀光与可继承 Perk 的剑气。

  **Projectile Perks.** Added `com.atsuishio.superbwarfare.entity.projectile.PerkAwareProjectile`. Reforging's gravity balls, lightning balls, and beams can capture Perks at launch and dispatch hit callbacks. `com.atsuishio.superbwarfare.entity.projectile.ProjectileEntity` gains properties for ally healing and explosion penetration. Added an overload of `com.atsuishio.superbwarfare.perk.js.JsPerk.onHit(attacker: net.minecraft.world.entity.LivingEntity, data: com.atsuishio.superbwarfare.data.gun.GunData, instance: com.atsuishio.superbwarfare.perk.PerkInstance, target: net.minecraft.world.entity.Entity, projectile: net.minecraft.world.entity.Entity?)`. When a projectile is present, the JS callback receives a `com.atsuishio.superbwarfare.perk.js.ProjectileProxy` after the first five arguments. Some weapons gain blade trails and sword waves that inherit Perks.

- **新增 Perk。** 本版新增酸液弹、肾上腺素飙升、挑拨离箭、连锁闪电、集束炸弹、千钧之势、追踪弹、辐照弹、智慧芯片、熟能生巧、光速拔枪、破伤风之刃、粉碎帽、速射瞄准、超重弹、精准连击等数据定义。新增精益求精和隐之刃凛的 JS Perk 定义（`superbwarfare:invisible_blade_sharpness`）。现有 Perk 的适配标签、稀有度和研发配方也有调整。

  **New Perks.** Added definitions for Acid Bullet, Adrenaline Rush, Arrow of Discord, Chain Lightning, Cluster Bomb, Crushing Force, Homing Bullet, Irradiation Bullet, Intelligent Chip, Practice Makes Perfect, Quickdraw, Rusted Blade, Shatter Caps, Snapshot Sights, Super Heavy Bullet, Triple Tap, and others. Added JS Perk definitions for Striving For Perfection and Invisible Blade Sharpness (`superbwarfare:invisible_blade_sharpness`). Existing Perks also receive compatibility tag, rarity, and research recipe updates.

## 枪械渲染、音效与界面

*Gun rendering, audio, and interfaces*

- **手持武器统一迁移至 Simple Bedrock Model。** 旧 Java 版 `com.atsuishio.superbwarfare.item.gun.GunGeoItem`、`com.atsuishio.superbwarfare.client.GunRendererBuilder`、`com.atsuishio.superbwarfare.client.renderer.SimpleGunRenderer`、`com.atsuishio.superbwarfare.client.renderer.CustomGunRenderer` 及大批按枪械定义的模型和渲染类移除。新架构使用 `com.atsuishio.superbwarfare.item.gun.GeoGunItem`（开发期间称为 `com.atsuishio.superbwarfare.item.gun.GeoGunItemV2`）。`com.atsuishio.superbwarfare.item.gun.GunItem` 和 `com.atsuishio.superbwarfare.item.gun.vehicle.VehicleGunItem` 移到 `src/main/kotlin`，包名保留。普通枪械复用通用物品和模型类，仍有特殊行为的武器保留专用实现。

  **Handheld weapons migrate to Simple Bedrock Model.** Removed the old Java `com.atsuishio.superbwarfare.item.gun.GunGeoItem`, `com.atsuishio.superbwarfare.client.GunRendererBuilder`, `com.atsuishio.superbwarfare.client.renderer.SimpleGunRenderer`, and `com.atsuishio.superbwarfare.client.renderer.CustomGunRenderer` along with many weapon-specific model and renderer classes. The new architecture uses `com.atsuishio.superbwarfare.item.gun.GeoGunItem`, known as `com.atsuishio.superbwarfare.item.gun.GeoGunItemV2` during development. `com.atsuishio.superbwarfare.item.gun.GunItem` and `com.atsuishio.superbwarfare.item.gun.vehicle.VehicleGunItem` moved to `src/main/kotlin` with their package names preserved. Standard guns share generic item and model classes. Weapons with special behavior retain dedicated implementations.

  - 新增可覆写的客户端方法 `com.atsuishio.superbwarfare.item.gun.GeoGunItem.createRenderer(): com.atsuishio.superbwarfare.client.renderer.gun.GeoGunRenderer` 与 `com.atsuishio.superbwarfare.item.gun.GeoGunItem.armPose(entityLiving: net.minecraft.world.entity.LivingEntity, hand: net.minecraft.world.InteractionHand, itemStack: net.minecraft.world.item.ItemStack): net.minecraft.client.model.HumanoidModel.ArmPose`。

    Added the overridable client methods `com.atsuishio.superbwarfare.item.gun.GeoGunItem.createRenderer(): com.atsuishio.superbwarfare.client.renderer.gun.GeoGunRenderer` and `com.atsuishio.superbwarfare.item.gun.GeoGunItem.armPose(entityLiving: net.minecraft.world.entity.LivingEntity, hand: net.minecraft.world.InteractionHand, itemStack: net.minecraft.world.item.ItemStack): net.minecraft.client.model.HumanoidModel.ArmPose`.

- **枪械资源格式更新。** `com.atsuishio.superbwarfare.resource.gun.GunResource`、`com.atsuishio.superbwarfare.resource.gun.DefaultGunResource`、`com.atsuishio.superbwarfare.resource.gun.GunAnimation` 从 Java 改为 Kotlin，包名保留。武器描述迁到资源数据的 `Description`，新增 `Model`、`Script`、`AnimationController`、`ItemDisplay`、`BuiltinScope`、`MuzzleFx`、`ShellEject`、`BladeTrail` 等字段。新增模型重载器、脚本渲染入口、动画控制器、程序化走跑与掏枪表现，以及物品展示用静态渲染。

  **Gun resource format update.** `com.atsuishio.superbwarfare.resource.gun.GunResource`, `com.atsuishio.superbwarfare.resource.gun.DefaultGunResource`, and `com.atsuishio.superbwarfare.resource.gun.GunAnimation` migrated from Java to Kotlin and kept their package names. Weapon descriptions moved to `Description` in the resource data. New fields include `Model`, `Script`, `AnimationController`, `ItemDisplay`, `BuiltinScope`, `MuzzleFx`, `ShellEject`, and `BladeTrail`. Added a model reload listener, scripted rendering, animation controllers, procedural walk, run, and draw animations, and static rendering for item displays.

  - `com.atsuishio.superbwarfare.resource.gun.GunResource.from(stack: net.minecraft.world.item.ItemStack): com.atsuishio.superbwarfare.resource.gun.GunResource` 改为按物品注册 ID 缓存，移除原公开 `stack` 和 `item` 字段。新增 `com.atsuishio.superbwarfare.resource.gun.GunResource.idOf(stack: net.minecraft.world.item.ItemStack): kotlin.String`。实例方法 `com.atsuishio.superbwarfare.resource.gun.GunResource.compute(): com.atsuishio.superbwarfare.resource.gun.DefaultGunResource` 返回共享的默认资源。

    `com.atsuishio.superbwarfare.resource.gun.GunResource.from(stack: net.minecraft.world.item.ItemStack): com.atsuishio.superbwarfare.resource.gun.GunResource` now caches by the item's registry ID. Removed the public `stack` and `item` fields and added `com.atsuishio.superbwarfare.resource.gun.GunResource.idOf(stack: net.minecraft.world.item.ItemStack): kotlin.String`. The instance method `com.atsuishio.superbwarfare.resource.gun.GunResource.compute(): com.atsuishio.superbwarfare.resource.gun.DefaultGunResource` returns the shared default resource.

- **客户端工具接口。** `com.atsuishio.superbwarfare.client.RenderHelper` 从 Java 静态工具类改为 Kotlin `object`，`com.atsuishio.superbwarfare.client.PoseTool` 也迁移至 Kotlin。

  **Client utility API.** `com.atsuishio.superbwarfare.client.RenderHelper` migrated from a Java static utility class to a Kotlin `object`. `com.atsuishio.superbwarfare.client.PoseTool` also migrated to Kotlin.

  - 移除 `com.atsuishio.superbwarfare.client.RenderHelper.preciseBlit` 的重载，新增 `com.atsuishio.superbwarfare.client.RenderHelper.blitRegion` 和 `com.atsuishio.superbwarfare.client.RenderHelper.Texture.sprite(u: kotlin.Float, v: kotlin.Float, width: kotlin.Float, height: kotlin.Float)`。

    Removed the `com.atsuishio.superbwarfare.client.RenderHelper.preciseBlit` overloads and added `com.atsuishio.superbwarfare.client.RenderHelper.blitRegion` and `com.atsuishio.superbwarfare.client.RenderHelper.Texture.sprite(u: kotlin.Float, v: kotlin.Float, width: kotlin.Float, height: kotlin.Float)`.

  - 移除 `com.atsuishio.superbwarfare.entity.projectile.BasicGeoProjectileEntity.getModel(): net.minecraft.resources.ResourceLocation`、`com.atsuishio.superbwarfare.entity.projectile.BasicGeoProjectileEntity.getAnimation(): net.minecraft.resources.ResourceLocation?`，投射物模型及动画资源自动加载。

    Removed `com.atsuishio.superbwarfare.entity.projectile.BasicGeoProjectileEntity.getModel(): net.minecraft.resources.ResourceLocation` and `com.atsuishio.superbwarfare.entity.projectile.BasicGeoProjectileEntity.getAnimation(): net.minecraft.resources.ResourceLocation?`. Projectile model and animation resources load automatically.

- **渲染与音频。** 翻新枪口火光、烟雾、抛壳及动态光照，加入子弹破空声、瞄具镜内放大和后处理、热融合瞄具及新版热成像护目镜。光影兼容入口由 `com.atsuishio.superbwarfare.compat.oculus.OculusCompat` 改为 `com.atsuishio.superbwarfare.compat.shader.ShaderCompat`。新增 `com.atsuishio.superbwarfare.network.message.receive.GunMuzzleFxMessage` 用于同步枪口效果。

  **Rendering and audio.** Updated muzzle flashes, smoke, shell ejection, and dynamic lighting. Added bullet cracks, magnified optic views with post-processing, fused thermal optics, and updated thermal goggles. Shader compatibility moved from `com.atsuishio.superbwarfare.compat.oculus.OculusCompat` to `com.atsuishio.superbwarfare.compat.shader.ShaderCompat`. Added `com.atsuishio.superbwarfare.network.message.receive.GunMuzzleFxMessage` to synchronize muzzle effects.

- **HUD。** 右下角弹药 HUD 改用 ApricityUI，加入备弹最大显示量、较少动画模式和 Perk 信息。新增能量、部署、刺刀冲锋、枪盾和闪光效果显示。移除客户端配置 `camera_rotate`，新增 `anti_flash_mode`、枪口光照和静态模型缓存等配置。

  **HUD.** The bottom-right ammo HUD now uses ApricityUI, with a reserve ammo display cap, a reduced-animation mode, and Perk details. Added indicators for energy, deployment, bayonet charges, gun shields, and flash effects. Removed the client setting `camera_rotate` and added `anti_flash_mode`, muzzle lighting, static model caching, and other settings.

## 载具、无人机与挂载

*Vehicles, drones, and mounts*

- **无人机遥控重做。** 现在继承新增的 `com.atsuishio.superbwarfare.entity.vehicle.base.RCEntity`，使用标准 `com.atsuishio.superbwarfare.entity.vehicle.base.VehicleEntity` 驱动、座位、镜头和输入。新增 `com.atsuishio.superbwarfare.entity.vehicle.remote.RemoteControl`、`com.atsuishio.superbwarfare.entity.vehicle.remote.RCOperatorBodyEntity`、`com.atsuishio.superbwarfare.world.saveddata.RemoteBindingData` 和 `com.atsuishio.superbwarfare.network.message.receive.RemoteBindingSyncMessage`。操控者进入遥控座，原地留下替身。退出、替身命中或无人机失效时由服务端处理返回。绑定由世界数据保存，原先保存在监视器物品上的绑定需重新建立。

  **Drone remote control overhaul.** Drones now extend `com.atsuishio.superbwarfare.entity.vehicle.base.RCEntity` and use the standard `com.atsuishio.superbwarfare.entity.vehicle.base.VehicleEntity` driving, seating, camera, and input systems. Added `com.atsuishio.superbwarfare.entity.vehicle.remote.RemoteControl`, `com.atsuishio.superbwarfare.entity.vehicle.remote.RCOperatorBodyEntity`, `com.atsuishio.superbwarfare.world.saveddata.RemoteBindingData`, and `com.atsuishio.superbwarfare.network.message.receive.RemoteBindingSyncMessage`. The operator enters a remote seat and leaves a stand-in body behind. The server handles the operator's return on exit, when the stand-in is hit, or when the drone becomes unavailable. Bindings are stored in world data. Existing monitor-item bindings must be recreated.

- **遥控入口。** 移除旧 `com.atsuishio.superbwarfare.item.misc.DroneItem`、`com.atsuishio.superbwarfare.network.message.send.DroneFireMessage`、`com.atsuishio.superbwarfare.client.overlay.DroneHudOverlay`。

  **Remote control API.** Removed `com.atsuishio.superbwarfare.item.misc.DroneItem`, `com.atsuishio.superbwarfare.network.message.send.DroneFireMessage`, and `com.atsuishio.superbwarfare.client.overlay.DroneHudOverlay`.

  - 移除 `com.atsuishio.superbwarfare.item.misc.MonitorItem.link(itemstack: net.minecraft.world.item.ItemStack, id: kotlin.String)`、`com.atsuishio.superbwarfare.item.misc.MonitorItem.disLink(itemstack: net.minecraft.world.item.ItemStack, player: net.minecraft.world.entity.player.Player?)`、`com.atsuishio.superbwarfare.item.misc.MonitorItem.getDronePos(itemstack: net.minecraft.world.item.ItemStack, vec3: net.minecraft.world.phys.Vec3)`。

    Removed `com.atsuishio.superbwarfare.item.misc.MonitorItem.link(itemstack: net.minecraft.world.item.ItemStack, id: kotlin.String)`, `com.atsuishio.superbwarfare.item.misc.MonitorItem.disLink(itemstack: net.minecraft.world.item.ItemStack, player: net.minecraft.world.entity.player.Player?)`, and `com.atsuishio.superbwarfare.item.misc.MonitorItem.getDronePos(itemstack: net.minecraft.world.item.ItemStack, vec3: net.minecraft.world.phys.Vec3)`.

  - 新的绑定入口为 `com.atsuishio.superbwarfare.item.misc.MonitorItem.bindTo(vehicle: com.atsuishio.superbwarfare.entity.vehicle.base.RCEntity, player: net.minecraft.world.entity.player.Player): net.minecraft.world.InteractionResult`。

    The new binding entry point is `com.atsuishio.superbwarfare.item.misc.MonitorItem.bindTo(vehicle: com.atsuishio.superbwarfare.entity.vehicle.base.RCEntity, player: net.minecraft.world.entity.player.Player): net.minecraft.world.InteractionResult`.

  - 新的会话入口为 `com.atsuishio.superbwarfare.entity.vehicle.remote.RemoteControl.startSession(player: net.minecraft.server.level.ServerPlayer, vehicle: com.atsuishio.superbwarfare.entity.vehicle.base.RCEntity): kotlin.Boolean`、`com.atsuishio.superbwarfare.entity.vehicle.remote.RemoteControl.endSession(player: net.minecraft.server.level.ServerPlayer, returnOnDeath: kotlin.Boolean = false): kotlin.Boolean` 或 `com.atsuishio.superbwarfare.entity.vehicle.remote.RemoteControl.endSession(vehicle: com.atsuishio.superbwarfare.entity.vehicle.base.RCEntity)`。

    Use `com.atsuishio.superbwarfare.entity.vehicle.remote.RemoteControl.startSession(player: net.minecraft.server.level.ServerPlayer, vehicle: com.atsuishio.superbwarfare.entity.vehicle.base.RCEntity): kotlin.Boolean` to start a session and `com.atsuishio.superbwarfare.entity.vehicle.remote.RemoteControl.endSession(player: net.minecraft.server.level.ServerPlayer, returnOnDeath: kotlin.Boolean = false): kotlin.Boolean` or `com.atsuishio.superbwarfare.entity.vehicle.remote.RemoteControl.endSession(vehicle: com.atsuishio.superbwarfare.entity.vehicle.base.RCEntity)` to end it.

- **通用载具挂载。** 移除 `com.atsuishio.superbwarfare.data.drone_attachment.DroneAttachmentData`、`com.atsuishio.superbwarfare.data.CustomData.DRONE_ATTACHMENT` 和 `sbw/drone_attachments`。载具模板使用 `MountSlots`，挂载件定义放在 `sbw/vehicle_mounts`，通过 `com.atsuishio.superbwarfare.data.CustomData.VEHICLE_MOUNTS` 读取。新增 `com.atsuishio.superbwarfare.data.vehicle.VehicleMountSlot`、`com.atsuishio.superbwarfare.data.vehicle.VehicleMountDefinition`、`com.atsuishio.superbwarfare.entity.vehicle.base.VehicleMounts` 与 `com.atsuishio.superbwarfare.network.message.send.VehicleMountActionMessage`。

  **General-purpose vehicle mounts.** Removed `com.atsuishio.superbwarfare.data.drone_attachment.DroneAttachmentData`, `com.atsuishio.superbwarfare.data.CustomData.DRONE_ATTACHMENT`, and `sbw/drone_attachments`. Vehicle templates use `MountSlots`. Mount definitions live in `sbw/vehicle_mounts` and load through `com.atsuishio.superbwarfare.data.CustomData.VEHICLE_MOUNTS`. Added `com.atsuishio.superbwarfare.data.vehicle.VehicleMountSlot`, `com.atsuishio.superbwarfare.data.vehicle.VehicleMountDefinition`, `com.atsuishio.superbwarfare.entity.vehicle.base.VehicleMounts`, and `com.atsuishio.superbwarfare.network.message.send.VehicleMountActionMessage`.

  - 新增 `com.atsuishio.superbwarfare.entity.vehicle.base.VehicleMounts.previewInstallation(slotId: kotlin.String, source: net.minecraft.world.item.ItemStack): com.atsuishio.superbwarfare.entity.vehicle.base.VehicleMounts.Installed?` 与 `com.atsuishio.superbwarfare.entity.vehicle.base.VehicleMounts.install(slotId: kotlin.String, source: net.minecraft.world.item.ItemStack, consumeItems: kotlin.Boolean = true): kotlin.Boolean`。

    Added `com.atsuishio.superbwarfare.entity.vehicle.base.VehicleMounts.previewInstallation(slotId: kotlin.String, source: net.minecraft.world.item.ItemStack): com.atsuishio.superbwarfare.entity.vehicle.base.VehicleMounts.Installed?` and `com.atsuishio.superbwarfare.entity.vehicle.base.VehicleMounts.install(slotId: kotlin.String, source: net.minecraft.world.item.ItemStack, consumeItems: kotlin.Boolean = true): kotlin.Boolean`.

  - 新增 `com.atsuishio.superbwarfare.entity.vehicle.base.VehicleMounts.uninstall(slotId: kotlin.String): net.minecraft.world.item.ItemStack` 和 `com.atsuishio.superbwarfare.entity.vehicle.base.VehicleMounts.use(player: net.minecraft.world.entity.player.Player, slotId: kotlin.String? = null)`。

    Added `com.atsuishio.superbwarfare.entity.vehicle.base.VehicleMounts.uninstall(slotId: kotlin.String): net.minecraft.world.item.ItemStack` and `com.atsuishio.superbwarfare.entity.vehicle.base.VehicleMounts.use(player: net.minecraft.world.entity.player.Player, slotId: kotlin.String? = null)`.

- **无人机货仓投放。** 空手右键打开无人机的 9 格货仓。载具可通过 `MountSlots[].BuiltInDefinition` 引用 `superbwarfare:drop_item`，直接获得货仓投放功能。无人机的开火键优先使用已经装上的载荷或机载枪，机腹为空时投放货仓。货物不参与挂载渲染，生成失败的物品留在货仓。

  **Drone cargo drops.** Right-click with an empty hand to open the drone's nine-slot cargo inventory. Vehicles can enable cargo drops by referencing `superbwarfare:drop_item` in `MountSlots[].BuiltInDefinition`. The fire key uses a fitted payload or mounted gun first and drops cargo when the underside is empty. Cargo items are hidden from the mount renderer, and any item that fails to spawn stays in the inventory.

- **无人机机载枪。** `Gun` 挂载使用真实的 `GunItem`，默认通过 `superbwarfare:vehicle_mountable_guns` 物品标签选择兼容枪械。开火与换弹沿用现有键位，弹药来自操控者。空手潜行右键可卸下，弹量和其他枪械状态随物品保存。挂载随载具及其集装箱保存。

  **Drone-mounted guns.** A `Gun` mount uses an actual `GunItem`. The `superbwarfare:vehicle_mountable_guns` item tag controls default compatibility. Firing and reloading use the existing keybinds and draw ammo from the operator. Sneak-right-click with an empty hand to remove the gun. The item retains its ammo and other gun state, and mounts persist with the vehicle and its container.

- **无人机挂载显示与音效。** 第一人称遥控时隐藏本机挂载，操控者听到机载枪的第一人称枪声。第三人称操控和旁观时听到从挂载位置发出的第三人称枪声。

  **Drone mount visibility and audio.** First-person remote control hides the drone's own mounts and plays first-person audio for the mounted gun. Third-person operators and spectators hear third-person gunfire from the mount position.

- **RC 载具掉落。** RC 载具被摧毁时掉落货仓物品和机载枪。允许在销毁时触发的载荷继续按挂载定义释放或引爆。区块卸载和集装箱回收会保存货仓与挂载。

  **RC vehicle drops.** Destroyed RC vehicles drop their cargo and mounted guns. Payloads with destruction triggers are released or detonated as specified by the mount definition. Chunk unloads and packing the vehicle into a container preserve cargo and mounts.

- **载具基类扩展。** 座位可配置 `CameraBone` 以启用骨骼定位和开火镜头晃动。炮塔加入直接输入与世界姿态约束，部分航空载具更新航行灯及发光材质。`ForceQuickPlacement` 可由单个载具模板指定，无人机默认快捷放置。

  **Vehicle base class additions.** Seats can configure `CameraBone` for bone-based positioning and camera shake when firing. Turrets gain direct input and world-orientation constraints. Some aircraft receive updated navigation lights and emissive materials. Individual vehicle templates can set `ForceQuickPlacement`, which defaults to enabled for drones.

  - 新增可覆写的 `com.atsuishio.superbwarfare.entity.vehicle.base.VehicleEntity.createMounts(): com.atsuishio.superbwarfare.entity.vehicle.base.VehicleMounts`、`com.atsuishio.superbwarfare.entity.vehicle.base.VehicleEntity.boardSeat(passenger: net.minecraft.world.entity.Entity, index: kotlin.Int): kotlin.Boolean` 和 `com.atsuishio.superbwarfare.entity.vehicle.base.VehicleEntity.getActiveDriver(): net.minecraft.world.entity.Entity?`。

    Added the overridable methods `com.atsuishio.superbwarfare.entity.vehicle.base.VehicleEntity.createMounts(): com.atsuishio.superbwarfare.entity.vehicle.base.VehicleMounts`, `com.atsuishio.superbwarfare.entity.vehicle.base.VehicleEntity.boardSeat(passenger: net.minecraft.world.entity.Entity, index: kotlin.Int): kotlin.Boolean`, and `com.atsuishio.superbwarfare.entity.vehicle.base.VehicleEntity.getActiveDriver(): net.minecraft.world.entity.Entity?`.

  - 新增可覆写的 `com.atsuishio.superbwarfare.entity.vehicle.base.VehicleEntity.beforeVehicleDestruction()` 和 `com.atsuishio.superbwarfare.entity.vehicle.base.VehicleEntity.canAbsorbPassengerDamage(passenger: net.minecraft.world.entity.Entity): kotlin.Boolean`。

    Added the overridable methods `com.atsuishio.superbwarfare.entity.vehicle.base.VehicleEntity.beforeVehicleDestruction()` and `com.atsuishio.superbwarfare.entity.vehicle.base.VehicleEntity.canAbsorbPassengerDamage(passenger: net.minecraft.world.entity.Entity): kotlin.Boolean`.

- **删除旧载具接口。**

  **Removed vehicle APIs.**

  - 移除 `com.atsuishio.superbwarfare.entity.vehicle.base.VehicleEntity.setDriverAngle(player: net.minecraft.world.entity.player.Player)`，相应入口为 `com.atsuishio.superbwarfare.entity.vehicle.utils.VehicleVecUtils.setDriverAngle(vehicle: com.atsuishio.superbwarfare.entity.vehicle.base.VehicleEntity, player: net.minecraft.world.entity.player.Player)`。

    Removed `com.atsuishio.superbwarfare.entity.vehicle.base.VehicleEntity.setDriverAngle(player: net.minecraft.world.entity.player.Player)`. Use `com.atsuishio.superbwarfare.entity.vehicle.utils.VehicleVecUtils.setDriverAngle(vehicle: com.atsuishio.superbwarfare.entity.vehicle.base.VehicleEntity, player: net.minecraft.world.entity.player.Player)`.

  - 移除 `com.atsuishio.superbwarfare.entity.vehicle.base.VehicleEntity.getWheelMaxHealth(): kotlin.Float` 和 `com.atsuishio.superbwarfare.entity.vehicle.base.VehicleEntity.getEngineMaxHealth(): kotlin.Float`。调用方按部位使用 `com.atsuishio.superbwarfare.entity.vehicle.base.VehicleEntity.getLeftWheelMaxHealth()`、`com.atsuishio.superbwarfare.entity.vehicle.base.VehicleEntity.getRightWheelMaxHealth()`、`com.atsuishio.superbwarfare.entity.vehicle.base.VehicleEntity.getMainEngineMaxHealth()` 或 `com.atsuishio.superbwarfare.entity.vehicle.base.VehicleEntity.getSubEngineMaxHealth()`。

    Removed `com.atsuishio.superbwarfare.entity.vehicle.base.VehicleEntity.getWheelMaxHealth(): kotlin.Float` and `com.atsuishio.superbwarfare.entity.vehicle.base.VehicleEntity.getEngineMaxHealth(): kotlin.Float`. Use the accessor for the specific part, `com.atsuishio.superbwarfare.entity.vehicle.base.VehicleEntity.getLeftWheelMaxHealth()`, `com.atsuishio.superbwarfare.entity.vehicle.base.VehicleEntity.getRightWheelMaxHealth()`, `com.atsuishio.superbwarfare.entity.vehicle.base.VehicleEntity.getMainEngineMaxHealth()`, or `com.atsuishio.superbwarfare.entity.vehicle.base.VehicleEntity.getSubEngineMaxHealth()`.

  - 移除 `protected` 方法 `com.atsuishio.superbwarfare.entity.vehicle.base.VehicleEntity.getDismountOffset(vehicleWidth: kotlin.Double, passengerWidth: kotlin.Double): net.minecraft.world.phys.Vec3`，相应入口为 `com.atsuishio.superbwarfare.entity.vehicle.utils.VehicleMiscUtils.getDismountOffset(vehicle: com.atsuishio.superbwarfare.entity.vehicle.base.VehicleEntity, vehicleWidth: kotlin.Double, passengerWidth: kotlin.Double): net.minecraft.world.phys.Vec3`。

    Removed the `protected` method `com.atsuishio.superbwarfare.entity.vehicle.base.VehicleEntity.getDismountOffset(vehicleWidth: kotlin.Double, passengerWidth: kotlin.Double): net.minecraft.world.phys.Vec3`. Use `com.atsuishio.superbwarfare.entity.vehicle.utils.VehicleMiscUtils.getDismountOffset(vehicle: com.atsuishio.superbwarfare.entity.vehicle.base.VehicleEntity, vehicleWidth: kotlin.Double, passengerWidth: kotlin.Double): net.minecraft.world.phys.Vec3`.

  - `com.atsuishio.superbwarfare.entity.vehicle.utils.VehicleMotionUtils.updateTerrainCompact(entity: com.atsuishio.superbwarfare.entity.vehicle.base.VehicleEntity, landingTarget: net.minecraft.world.phys.Vec3, heightY: kotlin.Double)` 三参重载移除，使用四参重载 `com.atsuishio.superbwarfare.entity.vehicle.utils.VehicleMotionUtils.updateTerrainCompact(entity: com.atsuishio.superbwarfare.entity.vehicle.base.VehicleEntity, landingTarget: net.minecraft.world.phys.Vec3, heightY: kotlin.Double, supportedPos: net.minecraft.world.phys.Vec3)`。

    Removed the three-parameter overload `com.atsuishio.superbwarfare.entity.vehicle.utils.VehicleMotionUtils.updateTerrainCompact(entity: com.atsuishio.superbwarfare.entity.vehicle.base.VehicleEntity, landingTarget: net.minecraft.world.phys.Vec3, heightY: kotlin.Double)`. Use `com.atsuishio.superbwarfare.entity.vehicle.utils.VehicleMotionUtils.updateTerrainCompact(entity: com.atsuishio.superbwarfare.entity.vehicle.base.VehicleEntity, landingTarget: net.minecraft.world.phys.Vec3, heightY: kotlin.Double, supportedPos: net.minecraft.world.phys.Vec3)`.

- **移除旧 GeckoLib 载具桥接类。** `com.atsuishio.superbwarfare.entity.vehicle.base.GeckoArtilleryEntity`、`com.atsuishio.superbwarfare.entity.vehicle.base.GeoVehicleEntity`、旧 `com.atsuishio.superbwarfare.client.model.entity.VehicleModel` 和 `com.atsuishio.superbwarfare.client.renderer.entity.VehicleRenderer` 删除，现有载具按需要使用 `com.atsuishio.superbwarfare.entity.vehicle.BasicGeoVehicleEntity` 与 `com.atsuishio.superbwarfare.client.renderer.entity.GeoVehicleRenderer` / `com.atsuishio.superbwarfare.client.renderer.entity.BasicVehicleRenderer`。

  **Removed legacy GeckoLib vehicle bridge classes.** Removed `com.atsuishio.superbwarfare.entity.vehicle.base.GeckoArtilleryEntity`, `com.atsuishio.superbwarfare.entity.vehicle.base.GeoVehicleEntity`, `com.atsuishio.superbwarfare.client.model.entity.VehicleModel`, and `com.atsuishio.superbwarfare.client.renderer.entity.VehicleRenderer`. Vehicles use `com.atsuishio.superbwarfare.entity.vehicle.BasicGeoVehicleEntity` with `com.atsuishio.superbwarfare.client.renderer.entity.GeoVehicleRenderer` or `com.atsuishio.superbwarfare.client.renderer.entity.BasicVehicleRenderer` as appropriate.

## 载具多炮塔

*Multi-turret vehicles*

- **三个提交的迁移顺序。** `cd37a64e` 引入按 ID 定义的额外炮塔、武器站和座位控制，主炮塔暂沿用旧状态。`362255c9` 把主炮塔和额外炮塔统一到同一运行时，并迁移内置载具的旧炮塔配置。`b8144e6b` 将 AC-130H 接入多炮塔，移除按武器绑定骨骼的旧瞄准路径。

  **Migration across the three commits.** `cd37a64e` introduced ID-based secondary turrets, weapon stations, and seat controls while the main turret still used its existing state. `362255c9` moved all turrets onto the same runtime and migrated the built-in vehicle definitions. `b8144e6b` migrated the AC-130H to the multi-turret system and removed the old per-weapon bone binding used for aiming.

- **载具模板字段迁移。** `com.atsuishio.superbwarfare.data.vehicle.DefaultVehicleData` 新增 `turrets`（`Turrets`）和 `weaponStations`（`WeaponStations`）。自定义载具须把旧的顶层炮塔属性迁到 `Turrets` 条目，原控制座位须声明所控制的炮塔 ID。内置单炮塔载具通常使用 `main`。

  **Vehicle template migration.** `com.atsuishio.superbwarfare.data.vehicle.DefaultVehicleData` adds `turrets` (`Turrets`) and `weaponStations` (`WeaponStations`). Custom vehicles must move their old top-level turret properties into a `Turrets` entry and list the controlled turret IDs on the corresponding seats. Built-in single-turret vehicles typically use `main`.

  - 删除 `turretPos`、`barrelPos`、`turretTurnSpeed`、`turretYawRange`、`turretPitchRange`、`turretCustomPitch` 和 `hasTurretTurnSounds`。JSON 对应关系为 `TurretPos` → `Pivot`、`BarrelPos` → 条目内的 `BarrelPos`、`TurretTurnSpeed` → `TurnSpeed`、`TurretYawRange` → `YawRange`、`TurretPitchRange` → `PitchRange`、`TurretCustomPitch` → `CustomPitch`、`HasTurretTurnSounds` → `TurnSounds`。

    Removed `turretPos`, `barrelPos`, `turretTurnSpeed`, `turretYawRange`, `turretPitchRange`, `turretCustomPitch`, and `hasTurretTurnSounds`. The JSON mappings are `TurretPos` → `Pivot`, `BarrelPos` → the entry's `BarrelPos`, `TurretTurnSpeed` → `TurnSpeed`, `TurretYawRange` → `YawRange`, `TurretPitchRange` → `PitchRange`, `TurretCustomPitch` → `CustomPitch`, and `HasTurretTurnSounds` → `TurnSounds`.

  - 删除载具模板的 `turretControllerIndex`（`TurretControllerIndex`）。在原控制座位的 `Seats[].Turrets` 中填写 ID，一个座位可控制多个炮塔。`com.atsuishio.superbwarfare.data.vehicle.subdata.SeatInfo` 新增 `turrets()`、`hideTurretsInFirstPerson()`、`hideTurretsInAiming()`，均返回 `kotlin.collections.List<kotlin.String>`。后两者对应 `HideTurretsInFirstPerson` 和 `HideTurretsInAiming`，可控制本地座位在两种视角下的炮塔显示。

    Removed `turretControllerIndex` (`TurretControllerIndex`) from the vehicle template. List IDs in `Seats[].Turrets` for the controlling seat, which can control multiple turrets. `com.atsuishio.superbwarfare.data.vehicle.subdata.SeatInfo` adds `turrets()`, `hideTurretsInFirstPerson()`, and `hideTurretsInAiming()`, all returning `kotlin.collections.List<kotlin.String>`. The latter two read `HideTurretsInFirstPerson` and `HideTurretsInAiming` to control turret visibility for the local seat in those views.

- **炮塔和武器站定义。** 新增 `com.atsuishio.superbwarfare.data.vehicle.subdata.TurretInfo`、`com.atsuishio.superbwarfare.data.vehicle.subdata.WeaponStationInfo` 和 `com.atsuishio.superbwarfare.data.vehicle.subdata.AutoAimInfo`。

  **Turret and weapon station definitions.** Added `com.atsuishio.superbwarfare.data.vehicle.subdata.TurretInfo`, `com.atsuishio.superbwarfare.data.vehicle.subdata.WeaponStationInfo`, and `com.atsuishio.superbwarfare.data.vehicle.subdata.AutoAimInfo`.

  - `TurretInfo` 通过 `Id`、`YawBone`、`PitchBone`、`Pivot` 和可选的 `PitchPivot` 描述炮塔结构。`TurnSpeed` 按 `[pitchSpeed, yawSpeed]` 配置，单位为度每 tick。`DefaultBarrelDirection` 按 `[pitch, yaw]` 给出初始角度并优先于 `DefaultYaw`、`DefaultPitch`。`MaxHealth` 提供运行时初始血量，`UseVehicleTurretHooks` 让该炮塔沿用载具级的限位、转速和 AI 等兼容钩子。`Ju87Entity` 删除 `turretYRot`、`turretYRotO` 的覆写，改用 `DefaultYaw`。`Ztz99aEntity` 删除 `turretXRot`、`turretXRotO` 的覆写，改用 `DefaultPitch`。

    `TurretInfo` defines turret geometry through `Id`, `YawBone`, `PitchBone`, `Pivot`, and optional `PitchPivot`. `TurnSpeed` takes `[pitchSpeed, yawSpeed]` in degrees per tick. `DefaultBarrelDirection` sets the initial angles as `[pitch, yaw]` and takes precedence over `DefaultYaw` and `DefaultPitch`. `MaxHealth` initializes runtime health. `UseVehicleTurretHooks` lets the turret use the vehicle's existing limits, turn speeds, and AI hooks. `Ju87Entity` removes its `turretYRot` and `turretYRotO` overrides and uses `DefaultYaw`. `Ztz99aEntity` removes its `turretXRot` and `turretXRotO` overrides and uses `DefaultPitch`.

  - `WeaponStationInfo` 通过 `Turret` 引用父炮塔，包含 `Id`、`Bone`、`Pivot`、`LocalYaw`、`LocalPitch`、可选的 `YawBone` 和 `PitchBone`，以及 `TurnSpeed`、`YawRange`、`PitchRange` 和 `AutoAim` 配置。武器仍通过 `Seats[].Weapons` 分配。当前武器站变换可读取局部安装角和运行时角度，独立自动瞄准逻辑尚未接入。

    `WeaponStationInfo` references a parent turret through `Turret` and holds `Id`, `Bone`, `Pivot`, `LocalYaw`, `LocalPitch`, optional `YawBone` and `PitchBone`, and the `TurnSpeed`, `YawRange`, `PitchRange`, and `AutoAim` settings. `Seats[].Weapons` still assigns weapons. The station transform reads local mounting angles and runtime angles. Independent station auto-aim is pending.

- **载具运行时和兼容入口。** 新增 `com.atsuishio.superbwarfare.entity.vehicle.turret.VehicleTurretRuntime` 和 `com.atsuishio.superbwarfare.entity.vehicle.turret.WeaponStationRuntime`。每个炮塔记录当前角、上一 tick 角、同步目标角、直接控制状态及损伤状态。炮塔运行时提供 `markPrevious()`、`clampAngles()` 和 `applySynced(partialTicks: kotlin.Float)`。

  **Vehicle runtime and compatibility API.** Added `com.atsuishio.superbwarfare.entity.vehicle.turret.VehicleTurretRuntime` and `com.atsuishio.superbwarfare.entity.vehicle.turret.WeaponStationRuntime`. Each turret tracks current and previous angles, synced target angles, direct-control state, and damage state. The turret runtime provides `markPrevious()`, `clampAngles()`, and `applySynced(partialTicks: kotlin.Float)`.

  - `com.atsuishio.superbwarfare.entity.vehicle.base.VehicleEntity` 新增 `turrets`、`weaponStations`、`turretRuntime(id)`、`weaponStation(id)`、`turretIds()`、`controlledTurretIds(seatIndex)`、`controlledTurrets(seatIndex)` 和 `turretControllerSeat(turretId)`，可按 ID 或座位查询运行时及控制关系。

    `com.atsuishio.superbwarfare.entity.vehicle.base.VehicleEntity` adds `turrets`, `weaponStations`, `turretRuntime(id)`, `weaponStation(id)`, `turretIds()`, `controlledTurretIds(seatIndex)`, `controlledTurrets(seatIndex)`, and `turretControllerSeat(turretId)` to look up runtimes and control assignments by ID or seat.

  - `VehicleEntity.hasTurret()` 和新增的 `hasLegacyTurret()` 都检查主炮塔运行时。主炮塔优先选用启用了 `UseVehicleTurretHooks` 的首个定义，否则选第一个定义。`turretYRot`、`turretXRot`、`turretYRotO`、`turretXRotO` 改为读写主炮塔运行时，`turretPos`、`barrelPosition`、转速、限位和自定义俯仰属性改为读取其定义。`VehicleEntity.turretControllerIndex` 从座位配置推导，旧 HUD 中对 `computed().turretControllerIndex` 的访问改用该属性。

    `VehicleEntity.hasTurret()` and the new `hasLegacyTurret()` both check for a primary turret runtime. The first definition with `UseVehicleTurretHooks` takes precedence, with the first definition as a fallback. `turretYRot`, `turretXRot`, `turretYRotO`, and `turretXRotO` now read and write the primary turret runtime. `turretPos`, `barrelPosition`, turn speeds, limits, and custom pitch read its definition. `VehicleEntity.turretControllerIndex` is derived from seat configuration, and legacy HUDs use it in place of `computed().turretControllerIndex`.

  - 第一个提交中的临时入口在第二个提交中统一改名。属性 `extraTurrets` → `turrets`、`extraTurretStates` → `turretStates`。方法 `extraTurret` → `turretRuntime`、`controlledExtraTurrets` → `controlledTurrets`、`addExtraDirectTurretInput` → `addTurretDirectInput`、`applyExtraDirectTurretInput` → `applyTurretDirectInput`、`tickExtraTurrets` → `tickTurrets`、`extraTurretTurnSound` → `turretTurnSoundById`。

    The second commit renamed the first commit's interim APIs. Properties changed from `extraTurrets` to `turrets` and from `extraTurretStates` to `turretStates`. Method renames were `extraTurret` → `turretRuntime`, `controlledExtraTurrets` → `controlledTurrets`, `addExtraDirectTurretInput` → `addTurretDirectInput`, `applyExtraDirectTurretInput` → `applyTurretDirectInput`, `tickExtraTurrets` → `tickTurrets`, and `extraTurretTurnSound` → `turretTurnSoundById`.

- **输入、同步和存档。** 炮塔控制和状态同步现在按 ID 处理。

  **Input, synchronization, and saves.** Turret controls and state synchronization now use turret IDs.

  - 删除 `VehicleEntity.addDirectTurretInput(yawDeg: kotlin.Float, pitchDeg: kotlin.Float)` 和 `applyDirectTurretInput()`，分别改用 `addTurretDirectInput(id, yawDeg, pitchDeg)` 和 `applyTurretDirectInput(turret)`。删除 `adjustTurretAngleFromView()` 与私有 `limitBarrelWorldPitch()`。视线跟随由 `tickTurrets()` 处理，每座炮塔通过 `turretYawRangeFor`、`turretPitchRangeFor`、`turretYawSpeedFor`、`turretPitchSpeedFor` 和 `clampTurretRuntime` 计算限位和转速。旋转音效由 `turretTurnSoundById` 按炮塔位置与 `TurnSounds` 播放。

    Removed `VehicleEntity.addDirectTurretInput(yawDeg: kotlin.Float, pitchDeg: kotlin.Float)` and `applyDirectTurretInput()`. Use `addTurretDirectInput(id, yawDeg, pitchDeg)` and `applyTurretDirectInput(turret)`, respectively. Removed `adjustTurretAngleFromView()` and the private `limitBarrelWorldPitch()`. `tickTurrets()` handles view following, and `turretYawRangeFor`, `turretPitchRangeFor`, `turretYawSpeedFor`, `turretPitchSpeedFor`, and `clampTurretRuntime` handle per-turret limits and speeds. `turretTurnSoundById` plays rotation sounds according to the turret's position and `TurnSounds` setting.

  - `applyDirectTurretRequest(active, yRot, xRot)` 改为 `applyDirectTurretRequest(turretId, active, yRot, xRot)`。`com.atsuishio.superbwarfare.network.message.send.TurretAngleMessage` 的构造器末尾增加必填的 `turretId: kotlin.String`，服务端按发送者座位验证该 ID。`com.atsuishio.superbwarfare.event.ClientMouseHandler` 向当前座位的各个炮塔分发鼠标增量和角度包。新增 `VehicleEntity.seatHasThirdPersonBone(seatIndex)`，供配置了第三人称定位骨骼的座位启用直接控制。

    `applyDirectTurretRequest(active, yRot, xRot)` becomes `applyDirectTurretRequest(turretId, active, yRot, xRot)`. The `com.atsuishio.superbwarfare.network.message.send.TurretAngleMessage` constructor appends a required `turretId: kotlin.String`. The server checks the ID against the sender's seat. `com.atsuishio.superbwarfare.event.ClientMouseHandler` sends mouse deltas and angle packets for each turret the current seat controls. The new `VehicleEntity.seatHasThirdPersonBone(seatIndex)` lets seats with a third-person camera anchor use direct control.

  - `directTurretYawInput`、`directTurretPitchInput` 和 `directTurretRequested` 移至 `VehicleTurretRuntime`，对应 `directYawInput`、`directPitchInput` 和 `directActive`。`directAimDir`、`directAimUp`、`directAimInitialized` 也从载具移到单座炮塔。`synchedTurretYRot`、`synchedTurretXRot`、`synchedDirectTurretActive` 及对应的实体数据常量被删除，角度通过 `turretStates` / `TURRET_STATES` 按 ID 同步。`saveExtraTurretStates()` 和 `loadExtraTurretStates(tag)` 在 `ExtraTurrets` NBT 下按 ID 保存和读取角度、血量及损伤标记，主炮塔现也包含在其中。

    `directTurretYawInput`, `directTurretPitchInput`, and `directTurretRequested` move to `VehicleTurretRuntime` as `directYawInput`, `directPitchInput`, and `directActive`. `directAimDir`, `directAimUp`, and `directAimInitialized` also move from the vehicle to each turret. Removed `synchedTurretYRot`, `synchedTurretXRot`, `synchedDirectTurretActive`, and their entity data constants. `turretStates` / `TURRET_STATES` synchronize angles by ID. `saveExtraTurretStates()` and `loadExtraTurretStates(tag)` write and read angles, health, and damage flags by ID in the `ExtraTurrets` NBT compound, which now includes the primary turret.

- **发射变换与旧接口删除。** `VehicleEntity.getTransformFromString`、`getVectorFromString` 和 `getRotationFromString` 支持 `Turret:<Id>`、`Station:<Id>` 和 `StationBarrel:<Id>`，后两者使用同一武器站变换。新增 `getTurretTransformById`、`getTurretVectorById`、`getStationTransformById` 和 `getStationVectorById`。上述发射变换配置已由骨骼层级取代：`ShootPos.Transform` 已移除，武器实际挂载通过发射骨骼最近的 `YawBone` / `PitchBone` 祖先识别；显式 `ShootPos.Directions` 仍可使用当前支持的 `Turret:<Id>` / `Barrel:<Id>` 命名方向。未配置独立 `BarrelPos` 时，`com.atsuishio.superbwarfare.entity.vehicle.utils.VehicleVecUtils.getBarrelTransform` 使用主炮塔的枢轴。

  **Firing transforms and removed APIs.** `VehicleEntity.getTransformFromString`, `getVectorFromString`, and `getRotationFromString` accept `Turret:<Id>`, `Station:<Id>`, and `StationBarrel:<Id>`. Both station forms use the same transform. Added `getTurretTransformById`, `getTurretVectorById`, `getStationTransformById`, and `getStationVectorById`. The firing-transform setting has since been replaced by the model hierarchy: `ShootPos.Transform` is removed, and the active muzzle's nearest `YawBone` / `PitchBone` ancestor determines attachment. Explicit `ShootPos.Directions` still supports the current `Turret:<Id>` / `Barrel:<Id>` named directions. With no separate `BarrelPos`, `com.atsuishio.superbwarfare.entity.vehicle.utils.VehicleVecUtils.getBarrelTransform` uses the primary turret pivot.

  - 删除 `VehicleEntity.getDefaultBarrelDirection` 的座位索引、乘员和武器名三个重载，以及 `VehicleVecUtils.getDefaultBarrelDirection` 的乘员和武器名两个重载。删除 `com.atsuishio.superbwarfare.data.gun.ShootPos.defaultBarrelDirection`。同名 JSON 字段移到炮塔定义，类型从方向向量或字符串改为 `[pitch, yaw]` 角度，用于初始化炮塔。查询当前朝向使用 `getTurretVectorById` 或 `getStationVectorById`。

    Removed all three `VehicleEntity.getDefaultBarrelDirection` overloads, by seat index, passenger, or weapon name, and both `VehicleVecUtils.getDefaultBarrelDirection` overloads, by passenger or weapon name. Removed `com.atsuishio.superbwarfare.data.gun.ShootPos.defaultBarrelDirection`. The JSON field of the same name moves to the turret definition and changes from a direction vector or string to a `[pitch, yaw]` angle pair for initialization. Use `getTurretVectorById` or `getStationVectorById` to read the current direction.

  - 删除 `com.atsuishio.superbwarfare.data.gun.DefaultGunData` 的 `boundBones`、`boundBonesYaw` 和 `boundBonesPitch`，以及 `com.atsuishio.superbwarfare.data.gun.GunProp` 的 `BOUND_BONES`、`BOUND_BONES_YAW` 和 `BOUND_BONES_PITCH`。将旧的 `BoundBones`、`BoundBonesYaw` 和 `BoundBonesPitch` 配置迁到炮塔的 `YawBone`、`PitchBone`，并让发射变换引用对应炮塔。

    Removed `boundBones`, `boundBonesYaw`, and `boundBonesPitch` from `com.atsuishio.superbwarfare.data.gun.DefaultGunData` and `BOUND_BONES`, `BOUND_BONES_YAW`, and `BOUND_BONES_PITCH` from `com.atsuishio.superbwarfare.data.gun.GunProp`. Migrate the old `BoundBones`, `BoundBonesYaw`, and `BoundBonesPitch` settings to turret `YawBone` and `PitchBone` definitions and reference the turret in the firing transform.

- **相机与模型。** `com.atsuishio.superbwarfare.data.vehicle.subdata.CameraBone` 新增 `thirdPersonDirection`（`ThirdPersonDirection`）。`com.atsuishio.superbwarfare.client.camera.VehicleBoneCamera.resolveThirdPerson` 从 `ThirdPersonBone` 取位置，可从另一个骨骼或方向名取朝向。`hasFirstPersonFreeCamera` 和 `hasThirdPersonFreeCamera` 的默认值由 `true` 改为 `null`。`com.atsuishio.superbwarfare.entity.vehicle.utils.VehicleCameraUtils.mergeCameraBone` 逐字段合并座位与武器的相机设置，自由视角许可检查读取座位设置，缺省时允许。

  **Cameras and models.** `com.atsuishio.superbwarfare.data.vehicle.subdata.CameraBone` adds `thirdPersonDirection` (`ThirdPersonDirection`). `com.atsuishio.superbwarfare.client.camera.VehicleBoneCamera.resolveThirdPerson` takes the position from `ThirdPersonBone` and can take the orientation from a separate bone or named direction. The defaults for `hasFirstPersonFreeCamera` and `hasThirdPersonFreeCamera` change from `true` to `null`. `com.atsuishio.superbwarfare.entity.vehicle.utils.VehicleCameraUtils.mergeCameraBone` merges seat and weapon camera settings field by field. Free-look permission checks read the seat settings and allow free look by default.

  - `com.atsuishio.superbwarfare.client.renderer.entity.GeoVehicleRenderer` 和 `VehicleCameraUtils.applyVehicleBonePose` 改为逐个应用炮塔的偏航与俯仰骨骼。渲染器按本地座位配置隐藏炮塔，新增私有方法 `isFlareInHiddenTurret` 检查火光所在的骨骼子树。FH-77BW 为机枪位新增相机骨骼，并把原先在 `fh_77bw.js` 中控制的机枪和火光隐藏迁到座位数据。`com.atsuishio.superbwarfare.resource.model.VehicleModelReloadListener` 增加对 `turret_` 前缀骨骼的匹配。

    `com.atsuishio.superbwarfare.client.renderer.entity.GeoVehicleRenderer` and `VehicleCameraUtils.applyVehicleBonePose` now apply each turret's yaw and pitch to its configured bones. The renderer hides turrets according to the local seat's settings and uses the new private `isFlareInHiddenTurret` method to check the muzzle flash's bone hierarchy. The FH-77BW gains machine-gunner camera bones and moves machine gun and muzzle flash visibility from `fh_77bw.js` to seat data. `com.atsuishio.superbwarfare.resource.model.VehicleModelReloadListener` now matches bones with the `turret_` prefix.

  - **AC-130H。** 新增 `m61a`、`m61b`、`bofors`、`m102` 四个炮塔定义及对应的偏航、俯仰骨骼。M61 座位同时控制两个炮塔，使用 `Turret:m61a` 变换下的两个局部发射点。Bofors 和 M102 各用自己的炮塔变换。三个武器座位从固定 `CameraPos` 改为 `CameraBone`。

    **AC-130H.** Added four turret definitions, `m61a`, `m61b`, `bofors`, and `m102`, with corresponding yaw and pitch bones. The M61 seat controls both turrets and uses two local firing points in the `Turret:m61a` transform. Bofors and M102 each use their own turret transform. All three weapon seats switch from fixed `CameraPos` to `CameraBone`.

## 生物、方块与其他内容

*Mobs, blocks, and other content*

- **生物持枪重写。** `com.atsuishio.superbwarfare.data.mob_guns.DefaultMobGunData`、`com.atsuishio.superbwarfare.data.mob_guns.GunSpawnData`、`com.atsuishio.superbwarfare.data.mob_guns.MobGunData` 由 Java 改为 Kotlin。`com.atsuishio.superbwarfare.entity.goal.GunShootGoal` 移至 `com.atsuishio.superbwarfare.entity.ai.goal.GunShootGoal` 并重写。新增 `com.atsuishio.superbwarfare.data.mob_guns.MobGunState`、`com.atsuishio.superbwarfare.data.mob_guns.GunDropData` 和 `com.atsuishio.superbwarfare.data.gun.ammo_consumer_strategy.MobAmmoStrategy`，配置支持实体 ID 或标签、加权武器列表、独立备弹、生成时装填与掉落策略。

  **Mob gun handling rewrite.** `com.atsuishio.superbwarfare.data.mob_guns.DefaultMobGunData`, `com.atsuishio.superbwarfare.data.mob_guns.GunSpawnData`, and `com.atsuishio.superbwarfare.data.mob_guns.MobGunData` migrated from Java to Kotlin. `com.atsuishio.superbwarfare.entity.goal.GunShootGoal` moved to `com.atsuishio.superbwarfare.entity.ai.goal.GunShootGoal` and was rewritten. Added `com.atsuishio.superbwarfare.data.mob_guns.MobGunState`, `com.atsuishio.superbwarfare.data.mob_guns.GunDropData`, and `com.atsuishio.superbwarfare.data.gun.ammo_consumer_strategy.MobAmmoStrategy`. Configuration supports entity IDs or tags, weighted weapon lists, separate reserve ammo, loading on spawn, and drop policies.

  - `com.atsuishio.superbwarfare.data.mob_guns.MobGunData.getGunData(): com.atsuishio.superbwarfare.data.gun.GunData?` 改为 `com.atsuishio.superbwarfare.data.mob_guns.MobGunData.gunData(): com.atsuishio.superbwarfare.data.gun.GunData?`。

    `com.atsuishio.superbwarfare.data.mob_guns.MobGunData.getGunData(): com.atsuishio.superbwarfare.data.gun.GunData?` became `com.atsuishio.superbwarfare.data.mob_guns.MobGunData.gunData(): com.atsuishio.superbwarfare.data.gun.GunData?`.

  - 新增 `com.atsuishio.superbwarfare.data.mob_guns.MobGunData.grant(mob: net.minecraft.world.entity.Mob): kotlin.Boolean`、`com.atsuishio.superbwarfare.data.mob_guns.MobGunData.restore(mob: net.minecraft.world.entity.Mob, reapplyOverride: kotlin.Boolean = false): kotlin.Boolean` 和 `com.atsuishio.superbwarfare.data.mob_guns.MobGunData.onDataReload(loaded: kotlin.collections.Map<kotlin.String, kotlin.Any>)`。

    Added `com.atsuishio.superbwarfare.data.mob_guns.MobGunData.grant(mob: net.minecraft.world.entity.Mob): kotlin.Boolean`, `com.atsuishio.superbwarfare.data.mob_guns.MobGunData.restore(mob: net.minecraft.world.entity.Mob, reapplyOverride: kotlin.Boolean = false): kotlin.Boolean`, and `com.atsuishio.superbwarfare.data.mob_guns.MobGunData.onDataReload(loaded: kotlin.collections.Map<kotlin.String, kotlin.Any>)`.

- **武器及制作。** 新增 M1897、Kord 6P68（`a_762`）、汉阳造 88 式及改型、射钉枪、重塑、Raubtier、苗刀、消防斧等。新增 `com.atsuishio.superbwarfare.recipe.UpgradeRecipe`，用于汉阳造 88 式升级。新增武器维修站并支持自动化输入输出。新增硫磺、硝石、铀矿及相关制作材料。

  **Weapons and crafting.** Added the M1897, Kord 6P68 (`a_762`), Hanyang Type-88 and its modified variant, Nail Gun, Reforging, Raubtier, Miaodao, Fire Axe, and more. Added `com.atsuishio.superbwarfare.recipe.UpgradeRecipe` for upgrading the Hanyang Type-88. Added the Equipment Repair Station with automated input and output, plus sulfur, saltpeter, uranium ore, and related crafting materials.

- **方块、生物及投掷物。** 新增物品展示板、货架、伪装诡雷、高能炸药块、共振基座、部署脚架和爬行先辈。新增 88 式集束手雷、M84 震爆弹、诱饵弹、燃烧瓶、水雷及核爆相关内容。`com.atsuishio.superbwarfare.item.HandGrenade`、`com.atsuishio.superbwarfare.item.RgoGrenade` 分别改名为 `com.atsuishio.superbwarfare.item.HandGrenadeItem`、`com.atsuishio.superbwarfare.item.RgoGrenadeItem`。

  **Blocks, mobs, and throwables.** Added the Item Display Board, Shelf, Booby Trap, High Energy Explosives Block, Resonance Base, Weapon Deployment Tripod, and Creeping Senpai. Added Type 88 Cluster Grenades, M84 stun grenades, Decoy Grenades, Molotov cocktails, naval mines, and nuclear explosion content. Renamed `com.atsuishio.superbwarfare.item.HandGrenade` to `com.atsuishio.superbwarfare.item.HandGrenadeItem` and `com.atsuishio.superbwarfare.item.RgoGrenade` to `com.atsuishio.superbwarfare.item.RgoGrenadeItem`.

- **爆炸与状态效果。** 全局爆炸穿透比例调整为按武器、投射物或爆炸物配置。新增 `com.atsuishio.superbwarfare.tools.CustomExplosion.setPenetrationRatio(value: kotlin.Float): com.atsuishio.superbwarfare.tools.CustomExplosion`、`com.atsuishio.superbwarfare.tools.CustomExplosion.setDropBlocks(flag: kotlin.Boolean): com.atsuishio.superbwarfare.tools.CustomExplosion` 及分批方块破坏设置，并修复自定义爆炸掉落。新增酸蚀、震撼、辐射及相应配置与客户端反馈。

  **Explosions and status effects.** Explosion penetration is now configured per weapon, projectile, or explosive. Added `com.atsuishio.superbwarfare.tools.CustomExplosion.setPenetrationRatio(value: kotlin.Float): com.atsuishio.superbwarfare.tools.CustomExplosion`, `com.atsuishio.superbwarfare.tools.CustomExplosion.setDropBlocks(flag: kotlin.Boolean): com.atsuishio.superbwarfare.tools.CustomExplosion`, and settings for block destruction in batches. Fixed drops from custom explosions. Added Acid Etching, Stunned, and Radiation with related settings and client feedback.

## 事件、网络、配置与构建

*Events, networking, configuration, and build*

- **Forge 事件。** 新增 `com.atsuishio.superbwarfare.api.event.ClientGunFireEvent(shooter: net.minecraft.world.entity.Entity, stack: net.minecraft.world.item.ItemStack, hand: net.minecraft.world.InteractionHand = net.minecraft.world.InteractionHand.MAIN_HAND)`。枪盾即将抵挡命中时触发可取消的 `com.atsuishio.superbwarfare.api.event.ShieldHitEvent.Deflect`，可读取目标、命中点及投射物并调整 `damage`。基类 `com.atsuishio.superbwarfare.api.event.ShieldHitEvent` 的构造器为 `private`。

  **Forge events.** Added `com.atsuishio.superbwarfare.api.event.ClientGunFireEvent(shooter: net.minecraft.world.entity.Entity, stack: net.minecraft.world.item.ItemStack, hand: net.minecraft.world.InteractionHand = net.minecraft.world.InteractionHand.MAIN_HAND)`. A gun shield fires the cancellable `com.atsuishio.superbwarfare.api.event.ShieldHitEvent.Deflect` event before deflecting a hit. Listeners can read the target, hit position, and projectile and adjust `damage`. The base class `com.atsuishio.superbwarfare.api.event.ShieldHitEvent` has a `private` constructor.

- **网络注册改用 KSP。** 消息可用 `@com.atsuishio.superbwarfare.ksp.annotation.RegisterPacket` 参与生成注册，启动入口为顶层 `com.atsuishio.superbwarfare.network.initializeNetwork()`。手写编解码的消息仍显式注册。更新时客户端与服务端应使用同一构建。

  **KSP network registration.** Messages can use `@com.atsuishio.superbwarfare.ksp.annotation.RegisterPacket` for generated registration. The top-level `com.atsuishio.superbwarfare.network.initializeNetwork()` function initializes networking. Messages with hand-written codecs still register explicitly. Use the same build on the client and server when updating.

  - 顶层函数 `com.atsuishio.superbwarfare.network.encodeTo`、`com.atsuishio.superbwarfare.network.decodeFrom`、`com.atsuishio.superbwarfare.network.playTo`、`com.atsuishio.superbwarfare.network.playToServer` 和 `com.atsuishio.superbwarfare.network.playToClient` 由 `private` 改为 `internal`，供同模块生成代码调用。

    The top-level functions `com.atsuishio.superbwarfare.network.encodeTo`, `com.atsuishio.superbwarfare.network.decodeFrom`, `com.atsuishio.superbwarfare.network.playTo`, `com.atsuishio.superbwarfare.network.playToServer`, and `com.atsuishio.superbwarfare.network.playToClient` change from `private` to `internal` so generated code in the same module can call them.

- **Capability 注册与同步。** 新增 `com.atsuishio.superbwarfare.capability.ModCapability`、`com.atsuishio.superbwarfare.capability.CapabilityWrapper`、`com.atsuishio.superbwarfare.capability.sync.SyncedCapability`、`com.atsuishio.superbwarfare.capability.sync.CapabilitySync` 和 `com.atsuishio.superbwarfare.capability.sync.ModSyncedCapabilities`。通用 `com.atsuishio.superbwarfare.network.message.receive.CapabilitySyncMessage` 接替 `com.atsuishio.superbwarfare.network.message.receive.PlayerVariablesSyncMessage`。`com.atsuishio.superbwarfare.capability.energy.InfinityEnergyStorage` 改名为 `com.atsuishio.superbwarfare.capability.energy.InfiniteEnergyStorage`。

  **Capability registration and synchronization.** Added `com.atsuishio.superbwarfare.capability.ModCapability`, `com.atsuishio.superbwarfare.capability.CapabilityWrapper`, `com.atsuishio.superbwarfare.capability.sync.SyncedCapability`, `com.atsuishio.superbwarfare.capability.sync.CapabilitySync`, and `com.atsuishio.superbwarfare.capability.sync.ModSyncedCapabilities`. The generic `com.atsuishio.superbwarfare.network.message.receive.CapabilitySyncMessage` replaces `com.atsuishio.superbwarfare.network.message.receive.PlayerVariablesSyncMessage`. Renamed `com.atsuishio.superbwarfare.capability.energy.InfinityEnergyStorage` to `com.atsuishio.superbwarfare.capability.energy.InfiniteEnergyStorage`.

  - 同步对象实现 `com.atsuishio.superbwarfare.capability.sync.SyncedCapability.writeSync(encoder: com.atsuishio.superbwarfare.serialization.ByteBufEncoder, full: kotlin.Boolean)` 和 `com.atsuishio.superbwarfare.capability.sync.SyncedCapability.readSync(decoder: com.atsuishio.superbwarfare.serialization.ByteBufDecoder, full: kotlin.Boolean)`。

    Synced objects implement `com.atsuishio.superbwarfare.capability.sync.SyncedCapability.writeSync(encoder: com.atsuishio.superbwarfare.serialization.ByteBufEncoder, full: kotlin.Boolean)` and `com.atsuishio.superbwarfare.capability.sync.SyncedCapability.readSync(decoder: com.atsuishio.superbwarfare.serialization.ByteBufDecoder, full: kotlin.Boolean)`.

- **配置与命令。** 新增 `com.atsuishio.superbwarfare.config.server.GunConfig`、`com.atsuishio.superbwarfare.config.server.RadiationConfig` 和 `com.atsuishio.superbwarfare.config.ServerConfigSync`，服务端可控制配件与 Perk 的自由改装、拟真射击、快捷放置等行为。新增 `/sbw attachment`、`/sbw subweapon`、`/sbw melee`、`/sbw data`、`/sbw radiation`。`/sbw data` 可导出加载数据供排查，JEI 增加配件及 Perk 适用武器查询，展示板加入 TACZ 兼容。

  **Configuration and commands.** Added `com.atsuishio.superbwarfare.config.server.GunConfig`, `com.atsuishio.superbwarfare.config.server.RadiationConfig`, and `com.atsuishio.superbwarfare.config.ServerConfigSync`. Servers can configure unrestricted attachment and Perk customization, realistic shooting, and quick placement. Added `/sbw attachment`, `/sbw subweapon`, `/sbw melee`, `/sbw data`, and `/sbw radiation`. `/sbw data` can export loaded data for troubleshooting. JEI can look up weapons compatible with attachments and Perks, and the display board gains TACZ compatibility.

- **构建与依赖。** 构建从 ForgeGradle 切换到 ModDevGradle LegacyForge 2.0.91，Gradle Wrapper 从 8.14.2 更新到 8.14.5，并新增 `:ksp` 子模块。Simple Bedrock Model 从 2.5.1 升至 2.6.0，加入 ApricityUI 1.3.0 和 MixinExtras。`mods.toml` 仍声明 GeckoLib 依赖。新增 `@com.atsuishio.superbwarfare.init.RegistryName` 与开发用 `loaderTest` source set，便于物品注册及低代码内容加载测试。

  **Build and dependencies.** Migrated from ForgeGradle to ModDevGradle LegacyForge 2.0.91, updated the Gradle Wrapper from 8.14.2 to 8.14.5, and added the `:ksp` submodule. Updated Simple Bedrock Model from 2.5.1 to 2.6.0 and added ApricityUI 1.3.0 and MixinExtras. `mods.toml` still declares GeckoLib as a dependency. Added `@com.atsuishio.superbwarfare.init.RegistryName` and the development `loaderTest` source set for item registration and low-code content loading tests.

## 当前相机字段合并（CameraPos）

- 座位 `CameraBone` 已删除，功能并入 `CameraPos`。
- `Bone` → `Position`，`ZoomBone` → `ZoomPosition`，`ThirdPersonBone` → `ThirdPersonPosition`。
- `Position`/`ZoomPosition`/`ThirdPersonPosition` 可以写骨骼名字符串或 `[x, y, z]` 坐标。
- `Direction`、`ZoomDirection`、`ThirdPersonDirection` 支持骨骼名/方向名；`Direction` 为 `Bone` 时使用位置骨骼自身旋转。
- 完全移除 `UseAircraftCamera` 和 `AircraftCameraPos`；武器相机配置使用 `CameraPos`（`DefaultGunData.CameraPos`）。

## 当前炮塔限位字段更名

- `YawRange` → `TurretYawRange`：炮塔本体水平旋转（yaw）限位。
- `PitchRange` → `BarrelPitchRange`：炮管俯仰（pitch）限位。

## 当前炮塔 yaw 限位基准

- `TurretYawRange` 现在以 `DefaultBarrelDirection.y`（炮塔初始 yaw）为基准，而不是父级正前方。
- 例如 `DefaultBarrelDirection: [0, 90]`、`TurretYawRange: [-50, 50]` 的有效范围是 `[40, 140]`。

## 当前 ShootPos 清理

- `ShootPos.Positions` 改为严格骨骼名字符串列表（`ArrayList<String>`，默认 `[]`）；`ShootPositionForHud` 改为严格骨骼名字符串（默认 `""`）。两者不再支持 `[x, y, z]`、数值、布尔、对象或 `null`，也不支持位置列表中混入坐标。旧坐标必须迁移到载具主模型定位骨骼；索引轮发、`BoundUpWithAmmoAmount` 弹药槽位绑定与 HUD 回退顺序保留。
- `Directions` 改为严格字符串列表（默认 `[]`），`ShootDirectionForHud` 改为严格字符串（默认 `""`，空白表示未指定）；两者也不再支持方向向量、数值、布尔、对象或 `null`。方向字符串保留大小写精确的 `Default` / `Up` / `DeltaMovement` / `Bomb` / `Passenger` / `ClientCamera` 和 `Turret:<id>` / `Barrel:<id>`，其他非空字符串取主模型骨骼 -Z 轴，命名方向优先于同名骨骼。
- `Directions` 省略/空列表表示自动使用发射骨骼轴，非空列表表示显式方向优先（按发射索引独立轮换，不受弹药绑定影响，空白槽位回退 `Default`）。HUD 方向优先级为非空白 `ShootDirectionForHud` > 非空 `Directions` > HUD 骨骼/当前发射骨骼轴；只有前两者均无时才尝试自动骨骼方向。方向骨骼缺失时普通射向回退 `Default`，显式 HUD 方向回退实际射向。`ShootPos.Transform` 字段已移除，不新增替代变换配置；枪口位置、骨骼方向与炮塔/炮管关联取真实骨骼祖先层级，放在 root / `YawBone` / `PitchBone` 子树下分别选择跟随。严格 JSON 解码会拒绝旧字段；容错解码仅忽略它，重新输出不再包含它。其他用途的 `Transform` 类型不受此清理影响。旧数值方向须迁移为朝向等价的方向骨骼。A-10 炸弹本体及弹药覆盖的 `DeltaMovement` 与 HUD `Bomb` 保持不变；`DeltaMovement` 保留世界速度方向，不再叠加客户端模型的视觉惯性俯仰/横滚。
- 移除 `ShootPos.ViewPosition` 与 `ShootPos.ViewDirection`。
- 移除 `VehicleEntity.getViewVec` / `getViewPos` 及对应的 `VehicleVecUtils` 实现；相关调用改用 `getShootVec` / `getZoomPos` / `getCameraPos`。

## 移除 Collision 类型 OBB

- `OBB.Part.COLLISION` 已删除，载具数据不再支持 `"Part": "Collision"`。
- 物理参考系沿用既有规则：默认以脚底 `bbHeight / 2` 为参考原点，质心偏差由既有 `Physics.CenterOfMassOffset` 表达；履带载具继续使用既有 `Physics.Tracked.ChassisOrigin`，空中载具继续使用既有 `Physics.Air.ReferenceComFoot`。`Collision` 不再参与物理碰撞箱、命中判定、调试渲染或实体占位。
- 删除 `VehicleEntity.getCollisionOBB` / `getCollisionOBBInfo` 及按 `COLLISION` 部件分支的物理/渲染逻辑；物理车体碰撞箱由剩余车体/骨骼 OBB 与各模型兜底规则生成。

## 移除载具地形适应

- 删除 `DefaultVehicleData.TerrainCompat` / `TerrainCompatRotateRate` 及所有内置载具的地形适应点配置；空中载具的起落架/滑撬站点、轮椅与便携装配台统一使用既有 `Wheels` 数据，质心偏移使用既有 `Physics.CenterOfMassOffset`，不再参与地形贴合或姿态修正。
- 删除 `VehicleMotionUtils.terrainCompact` / `terrainCompactAABB` / `updateTerrainCompact` / `computeSupportedPosition` / `sampleTerrainTop` 等地形贴合与姿态修正代码。
- 删除 `VehicleEntity.terrainCompact` 调用与基于 `TerrainCompat` 点的扬尘粒子。

## Wheels.Position 支持骨骼定位

- `Wheels[].Position` 现在既可填 `[x, y, z]` 坐标，也可填载具主模型骨骼名；骨骼名按该骨骼绑定姿态 pivot 解析到载具局部坐标（与 `OBB.Position` 同一空间），原有坐标输入保持兼容。

## 载具安全下车

- 下车时会检查原下车点：若乘客碰撞箱会陷入方块，或与当前/附近载具车体（OBB，AABB 载具则为其包围盒）相交，则在原下车点及载具周围按由近到远搜索合法落点，优先选择有有效地面的位置，并选用能放得下乘客 `dismountPoses` 的姿势。
- 骨骼下车点与无骨骼/骨骼缺失时的地面回退都使用同一安全检查；原有正常下车位置保持不变。
