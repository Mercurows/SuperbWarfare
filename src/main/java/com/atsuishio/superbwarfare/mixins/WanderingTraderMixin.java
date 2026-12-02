package com.atsuishio.superbwarfare.mixins;

import com.atsuishio.superbwarfare.Mod;
import com.atsuishio.superbwarfare.item.container.SmallContainerBlockItem;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.entity.npc.WanderingTrader;
import net.minecraft.world.item.BlockItem;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.item.trading.MerchantOffer;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

import java.util.List;

@Mixin(WanderingTrader.class)
public class WanderingTraderMixin {
    @Unique
    private static final List<ResourceLocation> superbwarfare$containerLootTables = List.of(
            Mod.loc("containers/common"),
            Mod.loc("containers/blueprints"),
            Mod.loc("containers/charms"),
            Mod.loc("containers/perks")
    );

    @Inject(method = "updateTrades", at = @At("RETURN"))
    private void superbwarfare$addContainerTrade(CallbackInfo ci) {
        var trader = (WanderingTrader) (Object) this;
        if (trader.level().isClientSide()) {
            return;
        }

        var offers = trader.getOffers();
        for (MerchantOffer offer : offers) {
            ItemStack result = offer.getResult();
            if (!(result.getItem() instanceof SmallContainerBlockItem)) {
                continue;
            }

            var data = BlockItem.getBlockEntityData(result);
            if (data == null) {
                continue;
            }

            var lootTable = ResourceLocation.tryParse(data.getString("LootTable"));
            if (lootTable != null && superbwarfare$containerLootTables.contains(lootTable)) {
                return;
            }
        }

        var lootTable = superbwarfare$containerLootTables.get(
                trader.getRandom().nextInt(superbwarfare$containerLootTables.size())
        );
        var container = SmallContainerBlockItem.Companion.createInstance(lootTable);
        offers.add(new MerchantOffer(new ItemStack(Items.EMERALD, 16), container, 10, 0, 0.05F));
    }
}
