package com.civilization;

import java.util.EnumSet;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.concurrent.ConcurrentHashMap;
import net.minecraft.commands.Commands;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.entity.EntityType;
import net.minecraft.world.entity.Mob;
import net.minecraft.world.entity.MobCategory;
import net.minecraft.world.entity.MobSpawnType;
import net.minecraft.world.entity.raid.Raider;
import net.neoforged.bus.api.SubscribeEvent;
import net.neoforged.neoforge.event.RegisterCommandsEvent;
import net.neoforged.neoforge.event.entity.EntityJoinLevelEvent;
import net.neoforged.neoforge.event.entity.living.FinalizeSpawnEvent;
import net.neoforged.neoforge.event.entity.living.MobSpawnEvent.PositionCheck;
import net.neoforged.neoforge.event.entity.living.MobSpawnEvent.SpawnPlacementCheck;
import net.neoforged.neoforge.event.entity.living.MobSpawnEvent.SpawnPlacementCheck.Result;

public final class SpawnBlocker {
    private static final String TAG = "civilization_block";
    private static final Set<MobSpawnType> FREE = EnumSet.of(
        MobSpawnType.SPAWN_EGG,
        MobSpawnType.COMMAND,
        MobSpawnType.DISPENSER,
        MobSpawnType.BUCKET,
        MobSpawnType.BREEDING,
        MobSpawnType.CONVERSION,
        MobSpawnType.MOB_SUMMONED,
        MobSpawnType.TRIAL_SPAWNER
    );
    private final Map<String, Integer> blocked = new ConcurrentHashMap<>();

    private static boolean blocks(EntityType<?> type, MobSpawnType mobSpawnType) {
        if (Config.ENABLED.get() && !FREE.contains(mobSpawnType)) {
            if (type.getCategory() == MobCategory.MISC || type.getCategory() == MobCategory.MONSTER && Config.MONSTERS_SPAWN.get()) {
                return false;
            } else {
                ResourceLocation key = BuiltInRegistries.ENTITY_TYPE.getKey(type);
                return key.getNamespace().equals("minecraft") && !Config.ALLOWED_MOBS.get().contains(key.toString());
            }
        } else {
            return false;
        }
    }

    private void count(EntityType<?> type) {
        this.blocked.merge(BuiltInRegistries.ENTITY_TYPE.getKey(type).getPath(), 1, Integer::sum);
    }

    @SubscribeEvent
    public void onPlacement(SpawnPlacementCheck spawnPlacementCheck) {
        if (blocks(spawnPlacementCheck.getEntityType(), spawnPlacementCheck.getSpawnType())) {
            this.count(spawnPlacementCheck.getEntityType());
            spawnPlacementCheck.setResult(Result.FAIL);
        }
    }

    @SubscribeEvent
    public void onPositionCheck(PositionCheck positionCheck) {
        Mob mob = positionCheck.getEntity();
        if (blocks(mob.getType(), positionCheck.getSpawnType())) {
            this.count(mob.getType());
            positionCheck.setResult(net.neoforged.neoforge.event.entity.living.MobSpawnEvent.PositionCheck.Result.FAIL);
        }
    }

    @SubscribeEvent
    public void onFinalize(FinalizeSpawnEvent event) {
        Mob mob = event.getEntity();
        if (blocks(mob.getType(), event.getSpawnType())) {
            if (event.getSpawnType() != MobSpawnType.EVENT || !(mob instanceof Raider)) {
                mob.getPersistentData().putBoolean("civilization_block", true);
                event.setSpawnCancelled(true);
                this.count(mob.getType());
            }
        }
    }

    @SubscribeEvent
    public void onJoin(EntityJoinLevelEvent event) {
        if (!event.getLevel().isClientSide() && event.getEntity().getPersistentData().getBoolean("civilization_block")) {
            event.setCanceled(true);
        }
    }

    @SubscribeEvent
    public void onCommands(RegisterCommandsEvent event) {
        event.getDispatcher().register(Commands.literal("civilization").executes(context -> {
            String text = this.blocked.isEmpty() ? "none yet" : new TreeMap<>(this.blocked).toString();
            context.getSource().sendSuccess(() -> Lang.tr("msg.spawn_blocked", text), false);
            return 1;
        }));
    }
}
