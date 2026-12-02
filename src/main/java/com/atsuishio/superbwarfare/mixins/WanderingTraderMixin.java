package com.atsuishio.superbwarfare.mixins;

import com.atsuishio.superbwarfare.Mod;
import com.atsuishio.superbwarfare.item.container.SmallContainerBlockItem;
import com.mojang.datafixers.util.Pair;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.entity.npc.WanderingTrader;
import net.minecraft.core.component.DataComponents;
import net.minecraft.world.item.trading.ItemCost;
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
    private static final List<Pair<ResourceLocation, Integer>> superbwarfare$containerLootTables = List.of(
            Pair.of(Mod.loc("containers/common"), 8),
            Pair.of(Mod.loc("containers/blueprints"), 16),
            Pair.of(Mod.loc("containers/perks"), 24),
            Pair.of(Mod.loc("containers/charms"), 32)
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

            var data = result.get(DataComponents.CONTAINER_LOOT);
            if (data == null) {
                continue;
            }

            var lootTable = data.lootTable().location();
            if (superbwarfare$containerLootTables.stream()
                    .anyMatch(i -> i.getFirst().equals(lootTable))) {
                return;
            }
        }

        var lootTable = superbwarfare$containerLootTables.get(
                trader.getRandom().nextInt(superbwarfare$containerLootTables.size())
        );
        var container = SmallContainerBlockItem.createInstance(lootTable.getFirst());
        offers.add(new MerchantOffer(new ItemCost(Items.EMERALD, lootTable.getSecond()), container, 10, 0, 0.05F));
    }
}
