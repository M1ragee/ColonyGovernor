package com.mirage.colonygovernor;

import net.minecraft.world.effect.MobEffect;
import net.minecraft.world.effect.MobEffectCategory;
import net.minecraftforge.eventbus.api.IEventBus;
import net.minecraftforge.registries.DeferredRegister;
import net.minecraftforge.registries.ForgeRegistries;
import net.minecraftforge.registries.RegistryObject;

/**
 * Effet de potion propre au Gouverneur (v1.5.1) :
 * - Applique en parallele de Vitesse / Hate avec visible=false (zero particule) et showIcon=true.
 * - Fournit son icone 18x18 (textures/mob_effect/governor_boon.png) sur la fiche citoyen et mods HUD.
 */
public final class ModGovernorEffects {

    public static final DeferredRegister<MobEffect> MOB_EFFECTS =
            DeferredRegister.create(ForgeRegistries.MOB_EFFECTS, ColonyGovernorMod.MODID);

    public static final RegistryObject<MobEffect> GOVERNOR_BOON =
            MOB_EFFECTS.register("governor_boon", GovernorBoonEffect::new);

    private ModGovernorEffects() {
    }

    public static void register(IEventBus modEventBus) {
        MOB_EFFECTS.register(modEventBus);
    }

    public static final class GovernorBoonEffect extends MobEffect {
        public GovernorBoonEffect() {
            super(MobEffectCategory.BENEFICIAL, 0xE0B238);
        }
    }
}
