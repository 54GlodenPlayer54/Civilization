package com.civilization;

import java.util.ArrayList;
import java.util.List;
import java.util.Random;
import java.util.UUID;
import net.minecraft.ChatFormatting;
import net.minecraft.core.BlockPos;
import net.minecraft.world.level.block.DoorBlock;
import net.minecraft.world.level.block.FenceBlock;
import net.minecraft.world.level.block.IronBarsBlock;
import net.minecraft.world.level.block.Block;
import net.minecraft.sounds.SoundSource;
import net.minecraft.sounds.SoundEvents;
import net.minecraft.core.Direction;
import net.minecraft.core.particles.ParticleTypes;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.ListTag;
import net.minecraft.network.chat.Component;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.EquipmentSlot;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.neoforged.bus.api.SubscribeEvent;
import net.neoforged.neoforge.event.entity.EntityJoinLevelEvent;
import net.neoforged.neoforge.event.tick.ServerTickEvent;

/**
 * Prisão do Quartel: uma cela por nível (o Marcador de Cela da planta é onde o preso fica). Quartéis feitos antes
 * das celas existirem guardam os presos ao lado do bloco do Quartel, com a mesma quantidade de vagas.
 *
 * Presos podem ser ladrões (o corpo é da prisão, salvo aqui) ou moradores da própria vila (o corpo continua sendo o
 * do morador; ele não trabalha nem anda enquanto estiver preso). Ladrões cumprem a pena (Config.PRISON_DAYS) e são
 * expulsos; moradores ficam até alguém soltar na tela da prisão.
 */
final class Prison {
    static final Prison INSTANCE = new Prison();
    static final String TAG = "civilization_preso";
    private static final long DAY = 24000L;

    static final class Prisoner {
        UUID id = UUID.randomUUID();
        String name = "";
        boolean female;
        // skin do ladrão preso (a do morador fica com ele)
        String skin = "";
        // morador da vila (pelo id fixo dele) ou null para ladrão
        UUID resident;
        // motivo da prisão (texto em JSON)
        String crime = "";
        // tempo do jogo em que sai (-1 = só quando soltarem)
        long until = -1L;
        int cell;
        // Ladrão: corpo na cela. Não salvo nos moradores (o corpo é o deles)
        UUID body;
        int gone;
    }

    static final class Data {
        final List<Prisoner> list = new ArrayList<>();
        // ladrões: quando vem o próximo grupo (tempo do jogo; 0 = ainda não sorteado)
        long thievesAt;

        CompoundTag save() {
            CompoundTag tag = new CompoundTag();
            tag.putLong("thievesAt", this.thievesAt);
            ListTag out = new ListTag();
            for (Prisoner p : this.list) {
                CompoundTag t = new CompoundTag();
                t.putUUID("id", p.id);
                t.putString("name", p.name);
                t.putBoolean("female", p.female);
                t.putString("skin", p.skin);
                if (p.resident != null) {
                    t.putUUID("resident", p.resident);
                }
                if (p.body != null) {
                    t.putUUID("body", p.body);
                }
                t.putString("crime", p.crime);
                t.putLong("until", p.until);
                t.putInt("cell", p.cell);
                out.add(t);
            }
            tag.put("list", out);
            return tag;
        }

        static Data load(CompoundTag tag) {
            Data data = new Data();
            data.thievesAt = tag.getLong("thievesAt");
            for (int i = 0; i < tag.getList("list", 10).size(); i++) {
                CompoundTag t = tag.getList("list", 10).getCompound(i);
                Prisoner p = new Prisoner();
                if (t.hasUUID("id")) {
                    p.id = t.getUUID("id");
                }
                p.name = t.getString("name");
                p.female = t.getBoolean("female");
                p.skin = t.getString("skin");
                p.resident = t.hasUUID("resident") ? t.getUUID("resident") : null;
                p.body = t.hasUUID("body") ? t.getUUID("body") : null;
                p.crime = t.getString("crime");
                p.until = t.getLong("until");
                p.cell = t.getInt("cell");
                data.list.add(p);
            }
            return data;
        }
    }

    private Prison() {
    }

    // celas

    // lugar de cada cela: os Marcadores de Cela do Quartel ou, em Quartel antigo, pontos ao lado do bloco dele
    static List<BlockPos> cells(ServerLevel level, VillageData.Village village) {
        List<BlockPos> out = new ArrayList<>();
        BlockPos pivot = village.works.get(Job.GUARDA);
        if (pivot == null || VillageManager.waiting(level.getServer(), village, Registry.WORK_BLOCKS.get(Job.GUARDA).get())) {
            return out;
        }

        Zones zones = village.zones.get(Job.GUARDA.blockId);
        if (zones != null && !zones.get(Marker.CELL).isEmpty()) {
            out.addAll(zones.get(Marker.CELL));
            return out;
        }

        int n = Math.max(1, Levels.of(village, Job.GUARDA));
        for (int i = 0; i < n; i++) {
            Random random = new Random(pivot.asLong() * 31L + i);
            BlockPos spot = Spots.find(level, village, pivot, 1, 3, random, false);
            out.add(spot != null ? spot : pivot.above());
        }
        return out;
    }

    static int capacity(ServerLevel level, VillageData.Village village) {
        return cells(level, village).size();
    }

    private static int freeCell(ServerLevel level, VillageData.Village village) {
        int n = capacity(level, village);
        for (int c = 0; c < n; c++) {
            final int cell = c;
            if (village.prison.list.stream().noneMatch(p -> p.cell == cell)) {
                return c;
            }
        }
        return -1;
    }

    static boolean hasFreeCell(ServerLevel level, VillageData.Village village) {
        return freeCell(level, village) >= 0;
    }

    // prender

    /**
     * Prende um morador da própria vila (por exemplo, um assassino descoberto). Devolve false se não houver Quartel
     * com cela livre. Ele fica preso até alguém soltar na tela da prisão.
     */
    static boolean jail(ServerLevel level, VillageData.Village village, int resident, Component crime) {
        if (resident < 0 || resident >= village.residents.size() || jailed(village, resident)) {
            return false;
        }

        int cell = freeCell(level, village);
        if (cell < 0) {
            return false;
        }

        VillageData.Resident res = village.residents.get(resident);
        Prisoner p = new Prisoner();
        p.name = res.fullName();
        p.female = res.female;
        p.skin = Looks.of(village, res);
        p.resident = res.id;
        p.crime = Lang.json(crime, level.registryAccess());
        p.cell = cell;
        village.prison.list.add(p);
        res.guardTarget = null;
        res.zoneSpot = null;
        res.escortOf = null;
        VillageData.get(level.getServer()).setDirty();
        if (VillageManager.entity(level, res.entityId) instanceof ResidentEntity body) {
            put(level, village, p, body);
        }
        VillageManager.tellAll(level.getServer(), village, Lang.tr("prison.jailed", res.fullName(), crime), ChatFormatting.GOLD);
        return true;
    }

    // Ladrão rendido: vai para uma cela livre (ver Thieves). Devolve false se não houver vaga
    static boolean jailThief(ServerLevel level, VillageData.Village village, String name, boolean female, ResidentEntity body) {
        int cell = freeCell(level, village);
        if (cell < 0) {
            return false;
        }

        Prisoner p = new Prisoner();
        p.name = name;
        p.female = female;
        p.skin = body.skin();
        p.crime = Lang.json(Lang.tr("prison.crime.theft"), level.registryAccess());
        p.until = level.getGameTime() + DAY * Config.PRISON_DAYS.get();
        p.cell = cell;
        p.body = body.getUUID();
        village.prison.list.add(p);
        body.getPersistentData().putString(TAG, village.id + "/" + p.id);
        dressPrisoner(body);
        VillageData.get(level.getServer()).setDirty();
        put(level, village, p, body);
        return true;
    }

    // o morador (pela posição na lista) está preso?
    static boolean jailed(VillageData.Village village, int resident) {
        return resident >= 0 && resident < village.residents.size() && jailed(village, village.residents.get(resident));
    }

    static boolean jailed(VillageData.Village village, VillageData.Resident res) {
        if (village.prison.list.isEmpty()) {
            return false;
        }
        for (Prisoner p : village.prison.list) {
            if (res.id.equals(p.resident)) {
                return true;
            }
        }
        return false;
    }

    // Solta um preso (botão da tela da prisão). Ladrão sai da cidade; morador volta à vida normal
    static boolean release(ServerLevel level, VillageData.Village village, UUID id, boolean served) {
        Prisoner p = village.prison.list.stream().filter(x -> x.id.equals(id)).findFirst().orElse(null);
        if (p == null) {
            return false;
        }

        village.prison.list.remove(p);
        VillageData.get(level.getServer()).setDirty();
        if (p.resident == null) {
            Entity body = p.body == null ? null : level.getEntity(p.body);
            if (body != null) {
                level.sendParticles(ParticleTypes.POOF, body.getX(), body.getY() + 1.0, body.getZ(), 12, 0.3, 0.5, 0.3, 0.02);
                body.discard();
            }
            VillageManager.tellAll(level.getServer(), village, Lang.tr(served ? "prison.served" : "prison.released_thief", p.name), ChatFormatting.YELLOW);
        } else {
            // o psicopata não volta para a vila: o Psycho avisa que ele foi embora
            boolean leaves = village.residents.stream().anyMatch(r -> r.id.equals(p.resident) && r.exposed);
            for (VillageData.Resident r : village.residents) {
                if (r.id.equals(p.resident) && VillageManager.entity(level, r.entityId) instanceof ResidentEntity body) {
                    body.setNoAi(false);
                    List<BlockPos> cells = cells(level, village);
                    BlockPos cell = cells.isEmpty() ? null : cells.get(Math.min(p.cell, cells.size() - 1));
                    BlockPos gate = cell == null || !body.blockPosition().closerThan(cell, 2.0) ? null : gate(level, cell);
                    if (gate != null) {
                        level.playSound(null, cell, SoundEvents.IRON_DOOR_OPEN, SoundSource.BLOCKS, 0.7F, 1.0F);
                        Walking.slide(body, gate);
                    }
                }
            }
            if (!leaves) {
                VillageManager.tellAll(level.getServer(), village, Lang.tr("prison.released", p.name), ChatFormatting.YELLOW);
            }
        }
        return true;
    }

    // lado de fora da grade da cela (null = cela sem grade, de Quartel antigo)
    private static BlockPos gate(ServerLevel level, BlockPos cell) {
        Pathfinder.Terrain terrain = Walking.terrain(level, null);
        for (Direction d : Direction.Plane.HORIZONTAL) {
            Block bars = level.getBlockState(cell.relative(d)).getBlock();
            if (bars instanceof IronBarsBlock || bars instanceof FenceBlock || bars instanceof DoorBlock) {
                for (int dy : new int[]{0, -1, 1, -2, 2}) {
                    BlockPos out = cell.relative(d, 2).above(dy);
                    if (Pathfinder.standable(terrain, out.getX(), out.getY(), out.getZ())) {
                        return out;
                    }
                }
            }
        }

        return null;
    }

    // leva o corpo para a cela, a pé, e o deixa parado lá dentro
    private static void put(ServerLevel level, VillageData.Village village, Prisoner p, ResidentEntity body) {
        List<BlockPos> cells = cells(level, village);
        if (cells.isEmpty()) {
            return;
        }

        BlockPos at = cells.get(Math.min(p.cell, cells.size() - 1));
        if (Walking.sliding(body)) {
            return;
        }

        if (body.distanceToSqr(at.getX() + 0.5, at.getY(), at.getZ() + 0.5) > 1.0) {
            // vai a pé até a grade da cela e passa por ela
            BlockPos gate = gate(level, at);
            if (gate != null && body.distanceToSqr(gate.getX() + 0.5, gate.getY(), gate.getZ() + 0.5) < 3.0) {
                level.playSound(null, at, SoundEvents.IRON_DOOR_CLOSE, SoundSource.BLOCKS, 0.7F, 1.0F);
                Walking.slide(body, at);
            } else {
                body.setNoAi(false);
                Walking.go(body, gate != null ? gate : at, null);
            }
            return;
        }

        if (body.isSleeping()) {
            body.stopSleeping();
        }
        Walking.stop(body);
        body.getNavigation().stop();
        body.setNoAi(true);
        body.setDeltaMovement(0.0, 0.0, 0.0);
        if (body.distanceToSqr(at.getX() + 0.5, at.getY(), at.getZ() + 0.5) > 0.6) {
            body.teleportTo(at.getX() + 0.5, at.getY(), at.getZ() + 0.5);
        }
    }

    private static void dressPrisoner(ResidentEntity body) {
        body.setItemSlot(EquipmentSlot.MAINHAND, ItemStack.EMPTY);
        body.setItemSlot(EquipmentSlot.OFFHAND, ItemStack.EMPTY);
        body.setItemSlot(EquipmentSlot.HEAD, ItemStack.EMPTY);
        body.setItemSlot(EquipmentSlot.CHEST, ItemStack.EMPTY);
    }

    // todo segundo

    @SubscribeEvent
    public void onServerTick(ServerTickEvent.Post event) {
        MinecraftServer server = event.getServer();
        if (server.getTickCount() % 20 != 3) {
            return;
        }

        Civilization.guard("prison", () -> {
            VillageData data = VillageData.get(server);
            for (VillageData.Village village : data.villages) {
                ServerLevel level = server.getLevel(village.dimension);
                if (level != null && !village.prison.list.isEmpty()) {
                    this.tick(level, village);
                }
            }
        });
    }

    private void tick(ServerLevel level, VillageData.Village village) {
        long now = level.getGameTime();
        List<BlockPos> cells = cells(level, village);
        for (Prisoner p : new ArrayList<>(village.prison.list)) {
            if (p.until >= 0 && now >= p.until) {
                release(level, village, p.id, true);
                continue;
            }

            if (p.resident != null) {
                VillageData.Resident res = village.residents.stream().filter(r -> r.id.equals(p.resident)).findFirst().orElse(null);
                if (res == null) {
                    // morreu ou saiu da vila
                    village.prison.list.remove(p);
                    VillageData.get(level.getServer()).setDirty();
                    continue;
                }
                res.guardTarget = null;
                res.zoneSpot = null;
                if (VillageManager.entity(level, res.entityId) instanceof ResidentEntity body) {
                    put(level, village, p, body);
                }
                continue;
            }

            if (cells.isEmpty()) {
                continue;
            }

            BlockPos at = cells.get(Math.min(p.cell, cells.size() - 1));
            Entity found = p.body == null ? null : level.getEntity(p.body);
            if (found instanceof ResidentEntity body && body.isAlive()) {
                p.gone = 0;
                put(level, village, p, body);
            } else if (level.isPositionEntityTicking(at) && ++p.gone >= 4) {
                // corpo perdido (chunk recarregado): faz outro na cela
                p.gone = 0;
                ResidentEntity body = Registry.RESIDENT.get().create(level);
                if (body != null) {
                    body.moveTo(at.getX() + 0.5, at.getY(), at.getZ() + 0.5, 0.0F, 0.0F);
                    body.setCustomName(Lang.tr("prison.name", p.name).withStyle(ChatFormatting.GRAY));
                    body.setLook(ResidentEntity.skinKey(p.name, p.female), p.skin);
                    body.getPersistentData().putString(TAG, village.id + "/" + p.id);
                    for (EquipmentSlot slot : EquipmentSlot.values()) {
                        body.setDropChance(slot, 0.0F);
                    }
                    dressPrisoner(body);
                    body.setPersistenceRequired();
                    p.body = body.getUUID();
                    level.addFreshEntity(body);
                    body.setNoAi(true);
                    VillageData.get(level.getServer()).setDirty();
                }
            }
        }
    }

    // corpo de preso que não está mais na lista (solto enquanto o chunk estava fora): não volta ao mundo
    @SubscribeEvent
    public void onJoin(EntityJoinLevelEvent event) {
        if (event.getLevel().isClientSide()) {
            return;
        }

        String tag = event.getEntity().getPersistentData().getString(TAG);
        if (tag.isEmpty()) {
            return;
        }

        VillageData data = VillageData.get(event.getLevel().getServer());
        for (VillageData.Village village : data.villages) {
            for (Prisoner p : village.prison.list) {
                if (tag.equals(village.id + "/" + p.id) && event.getEntity().getUUID().equals(p.body)) {
                    return;
                }
            }
        }
        event.setCanceled(true);
    }

    // comandos

    // botões da tela: /civilization prison open|release <pos> [id]
    @SubscribeEvent
    public void onCommands(net.neoforged.neoforge.event.RegisterCommandsEvent event) {
        var pos = net.minecraft.commands.arguments.coordinates.BlockPosArgument.blockPos();
        event.getDispatcher().register(
            net.minecraft.commands.Commands.literal("civilization").then(
                net.minecraft.commands.Commands.literal("prison")
                    .then(net.minecraft.commands.Commands.literal("open").then(net.minecraft.commands.Commands.argument("pos", pos)
                        .executes(c -> open(c.getSource().getPlayerOrException(),
                            net.minecraft.commands.arguments.coordinates.BlockPosArgument.getBlockPos(c, "pos")))))
                    .then(net.minecraft.commands.Commands.literal("release").then(net.minecraft.commands.Commands.argument("pos", pos)
                        .then(net.minecraft.commands.Commands.argument("id", com.mojang.brigadier.arguments.StringArgumentType.word())
                            .executes(c -> {
                                ServerPlayer player = c.getSource().getPlayerOrException();
                                VillageData.Village v = VillageData.get(player.server).near(player.serverLevel(),
                                    net.minecraft.commands.arguments.coordinates.BlockPosArgument.getBlockPos(c, "pos"), 96);
                                if (v == null || !CityProtection.runs(player, v)) {
                                    c.getSource().sendFailure(Lang.tr("prison.no_perm"));
                                    return 0;
                                }
                                UUID id;
                                try {
                                    id = UUID.fromString(com.mojang.brigadier.arguments.StringArgumentType.getString(c, "id"));
                                } catch (IllegalArgumentException e) {
                                    return 0;
                                }
                                boolean ok = release(player.serverLevel(), v, id, false);
                                open(player, v.works.getOrDefault(Job.GUARDA, v.center));
                                return ok ? 1 : 0;
                            }))))
            )
        );
    }

    private static int open(ServerPlayer player, BlockPos pos) {
        VillageData.Village v = VillageData.get(player.server).near(player.serverLevel(), pos, 96);
        if (v == null || !CityProtection.belongs(player, v)) {
            player.sendSystemMessage(Lang.tr("prison.no_perm").withStyle(ChatFormatting.RED));
            return 0;
        }
        ScreenPayload.send(player, "prison", guiTag(player, player.serverLevel(), v));
        return 1;
    }

    // tela

    // dados da tela da prisão (aberta pelo botão do Quartel)
    static CompoundTag guiTag(ServerPlayer viewer, ServerLevel level, VillageData.Village village) {
        CompoundTag tag = new CompoundTag();
        BlockPos pivot = village.works.get(Job.GUARDA);
        tag.putLong("pos", pivot == null ? village.center.asLong() : pivot.asLong());
        tag.putString("village", village.name);
        tag.putInt("capacity", capacity(level, village));
        Zones zones = village.zones.get(Job.GUARDA.blockId);
        tag.putBoolean("oldCells", zones == null || zones.get(Marker.CELL).isEmpty());
        tag.putBoolean("manage", CityProtection.runs(viewer, village));
        long now = level.getGameTime();
        ListTag list = new ListTag();
        for (Prisoner p : village.prison.list) {
            CompoundTag t = new CompoundTag();
            t.putString("id", p.id.toString());
            t.putString("name", p.name);
            t.putBoolean("female", p.female);
            t.putString("skin", p.skin);
            t.putString("crime", p.crime);
            t.putBoolean("resident", p.resident != null);
            t.putLong("left", p.until < 0 ? -1L : Math.max(0L, p.until - now));
            list.add(t);
        }
        tag.put("prisoners", list);
        return tag;
    }
}
