package com.civilization;

import com.cobblemon.mod.common.Cobblemon;
import com.cobblemon.mod.common.api.storage.party.PlayerPartyStore;
import com.cobblemon.mod.common.api.types.ElementalType;
import com.cobblemon.mod.common.entity.pokemon.PokemonEntity;
import com.cobblemon.mod.common.pokemon.Pokemon;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import net.minecraft.core.BlockPos;
import net.minecraft.core.particles.ParticleTypes;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.sounds.SoundEvents;
import net.minecraft.sounds.SoundSource;
import net.minecraft.tags.BlockTags;
import net.minecraft.world.entity.Mob;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.block.AbstractFurnaceBlock;
import net.minecraft.world.level.block.AnvilBlock;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.BonemealableBlock;
import net.minecraft.world.level.block.CropBlock;
import net.minecraft.world.level.block.FarmBlock;
import net.minecraft.world.level.block.StemBlock;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.phys.Vec3;

/**
 * Ajuda dos Pokémon dos moradores (só com Cobblemon). Em vez de um bônus seco, o Pokémon vai até o lugar e faz
 * alguma coisa visível, de acordo com o elemento e a profissão do dono:
 * Desde a 0.42.0 a ajuda vale numa área (plantas, água, arado, frutos) e melhora com a evolução (3x3, 5x5, 7x7) e com
 * o nível (cresce mais de uma vez, descansa menos, bônus de trabalho de 2x a 5x por 1 a 2 minutos).
 * - Ferreiro: fogo acende a fornalha (forja mais rápida); elétrico/aço solta faíscas na bigorna (idem).
 * - Fazendeiro: planta/inseto faz uma plantação crescer; água molha a terra arada e faz crescer; terra ara o solo.
 * - Lenhador: planta/inseto faz a muda crescer; lutador/pedra/terra/aço ajuda a cortar (corte mais rápido).
 * - Minerador: pedra/terra/aço/lutador ajuda a cavar (mais rápido).
 * - Coletor de Apricorn: planta/inseto faz muda ou fruto crescer; voador colhe um fruto maduro lá no alto.
 * - Curandeiro (Centro Pokémon): fada/psíquico/normal/água cura um morador ou Pokémon ferido.
 */
final class PokemonHelp {
    private static final int TIMEOUT = 300;
    // duração mínima do trabalho mais rápido (60 s, mais 0,6 s por nível)
    private static final int BOOST = 1200;

    private PokemonHelp() {
    }

    // estágio da evolução: 0 = ainda evolui e não evoluiu, 1 = evoluiu uma vez (ou não tem evolução), 2 = evoluiu duas
    static int stage(Pokemon p) {
        int n = 0;
        var form = p.getForm();
        for (var pre = form.getPreEvolution(); pre != null && n < 2; pre = pre.getForm().getPreEvolution()) {
            n++;
        }
        return n == 0 && form.getEvolutions().isEmpty() ? 1 : n;
    }

    // raio da área: 3x3 sem evoluir, 5x5 com uma evolução, 7x7 com duas
    private static int radius(Pokemon p) {
        return 1 + stage(p);
    }

    // quantas vezes a planta cresce por ajuda: 1 até o nível 33, 2 até o 66, 3 daí em diante
    private static int strength(Pokemon p) {
        return 1 + Math.min(2, p.getLevel() / 34);
    }

    // tempo de trabalho do dono enquanto dura o bônus: de 0,5 (2x mais rápido) até 0,2 (5x, evolução final no nível 100)
    private static float pace(Pokemon p) {
        return Math.max(0.2F, 0.5F - 0.05F * stage(p) - 0.002F * p.getLevel());
    }

    private static void boost(VillageData.Resident res, Pokemon p) {
        res.pkBoost = BOOST + 12 * p.getLevel();
        res.pkPace = pace(p);
    }

    static Set<String> types(PokemonEntity pk) {
        Set<String> out = new HashSet<>();
        for (ElementalType type : pk.getPokemon().getTypes()) {
            out.add(type.getShowdownId());
        }
        return out;
    }

    private static boolean any(Set<String> types, String... wanted) {
        for (String w : wanted) {
            if (types.contains(w)) {
                return true;
            }
        }
        return false;
    }

    static void assist(ServerLevel level, VillageData.Village village, VillageData.Resident res, Mob body, BlockPos work) {
        if (res.pkBoost > 0) {
            res.pkBoost -= 20;
        }
        if (!(VillageManager.entity(level, res.pokemonId) instanceof PokemonEntity pk) || work == null || body == null
            || body.blockPosition().distSqr(work) > 40 * 40) {
            res.pkTask = null;
            return;
        }

        long now = level.getGameTime();
        if (res.pkTask == null) {
            if (now < res.pkNext) {
                return;
            }
            res.pkNext = now + 400 + level.getRandom().nextInt(400);
            // nível mais alto descansa menos entre uma ajuda e outra (até 40% menos)
            res.pkNext -= (res.pkNext - now) * Math.min(100, pk.getPokemon().getLevel()) / 250;
            Object[] plan = choose(level, village, res, types(pk), body, work);
            if (plan != null) {
                res.pkTask = (BlockPos)plan[0];
                res.pkAction = (String)plan[1];
                res.pkTaskTicks = 0;
            }
            return;
        }

        res.pkTaskTicks += 20;
        if (res.pkTaskTicks > TIMEOUT) {
            res.pkTask = null;
            return;
        }
        if (pk.position().distanceToSqr(Vec3.atCenterOf(res.pkTask)) > 7.0) {
            return;
        }

        perform(level, village, res, pk, body);
        res.pkTask = null;
    }

    private static Object[] choose(ServerLevel level, VillageData.Village village, VillageData.Resident res, Set<String> t, Mob body, BlockPos work) {
        Zones zones = ZoneWork.zonesFor(village, res.job);
        switch (res.job) {
            case FERREIRO -> {
                if (any(t, "fire")) {
                    BlockPos f = find(level, work, 7, s -> s.getBlock() instanceof AbstractFurnaceBlock);
                    if (f != null) {
                        return new Object[]{f, "fire"};
                    }
                }
                if (any(t, "electric", "steel")) {
                    BlockPos a = find(level, work, 7, s -> s.getBlock() instanceof AnvilBlock);
                    return new Object[]{a != null ? a : body.blockPosition(), "spark"};
                }
            }
            case FAZENDEIRO -> {
                if (zones == null) {
                    return null;
                }
                if (any(t, "grass", "bug")) {
                    BlockPos c = pick(level, zones, s -> s.getBlock() instanceof CropBlock crop && !crop.isMaxAge(s));
                    if (c != null) {
                        return new Object[]{c, "grow"};
                    }
                }
                if (any(t, "water")) {
                    BlockPos c = pick(level, zones, s -> s.getBlock() instanceof CropBlock);
                    if (c != null) {
                        return new Object[]{c, "water"};
                    }
                }
                if (any(t, "ground")) {
                    for (BlockPos p : zones.get(Marker.PLANT)) {
                        BlockState soil = level.getBlockState(p.below());
                        if (level.getBlockState(p).isAir() && (soil.is(Blocks.DIRT) || soil.is(Blocks.GRASS_BLOCK) || soil.is(Blocks.COARSE_DIRT))) {
                            return new Object[]{p, "till"};
                        }
                    }
                }
            }
            case LENHADOR -> {
                if (any(t, "grass", "bug") && zones != null) {
                    BlockPos c = pick(level, zones, s -> s.is(BlockTags.SAPLINGS));
                    if (c != null) {
                        return new Object[]{c, "grow"};
                    }
                }
                if (any(t, "fighting", "rock", "ground", "steel")) {
                    return new Object[]{body.blockPosition(), "power"};
                }
            }
            case MINERADOR -> {
                if (any(t, "rock", "ground", "steel", "fighting")) {
                    return new Object[]{body.blockPosition(), "power"};
                }
            }
            case APRICORN -> {
                if (zones == null) {
                    return null;
                }
                if (any(t, "flying")) {
                    BlockPos ripe = nearTrees(level, zones, true);
                    if (ripe != null) {
                        return new Object[]{ripe, "pick"};
                    }
                }
                if (any(t, "grass", "bug")) {
                    BlockPos c = pick(level, zones, s -> s.getBlock() instanceof BonemealableBlock && !s.is(BlockTags.LOGS));
                    if (c == null) {
                        c = nearTrees(level, zones, false);
                    }
                    if (c != null) {
                        return new Object[]{c, "grow"};
                    }
                }
            }
            case NURSE -> {
                if (any(t, "fairy", "psychic", "normal", "water")) {
                    for (VillageData.Resident other : village.residents) {
                        if (VillageManager.entity(level, other.entityId) instanceof Mob m && m.getHealth() < m.getMaxHealth()
                            && m.blockPosition().closerThan(work, 24)) {
                            return new Object[]{m.blockPosition(), "heal"};
                        }
                        if (VillageManager.entity(level, other.pokemonId) instanceof PokemonEntity p && Partner.hurt(p)
                            && p.blockPosition().closerThan(work, 24)) {
                            return new Object[]{p.blockPosition(), "heal"};
                        }
                    }
                }
            }
            default -> {
            }
        }
        return null;
    }

    private static void perform(ServerLevel level, VillageData.Village village, VillageData.Resident res, PokemonEntity pk, Mob body) {
        BlockPos pos = res.pkTask;
        double x = pos.getX() + 0.5, y = pos.getY() + 0.5, z = pos.getZ() + 0.5;
        pk.getLookControl().setLookAt(x, y, z);
        int r = radius(pk.getPokemon());
        int times = strength(pk.getPokemon());
        switch (res.pkAction) {
            case "fire" -> {
                BlockState s = level.getBlockState(pos);
                if (s.hasProperty(AbstractFurnaceBlock.LIT) && !s.getValue(AbstractFurnaceBlock.LIT)) {
                    level.setBlock(pos, s.setValue(AbstractFurnaceBlock.LIT, true), 3);
                }
                Fx.cast(pk, new Vec3(x, y + 0.2, z), "ember", true, "impact_fire", "ember_impactlinger");
                level.sendParticles(ParticleTypes.FLAME, x, y + 0.3, z, 14, 0.35, 0.3, 0.35, 0.02);
                level.playSound(null, pos, SoundEvents.FIRECHARGE_USE, SoundSource.BLOCKS, 0.6F, 1.2F);
                boost(res, pk.getPokemon());
                // o fogo dele também vale como combustível para algumas fundições
                Workshop.fuelSet(res, Math.max(Workshop.fuelLeft(res), 8 * (stage(pk.getPokemon()) + times) * 200));
            }
            case "spark" -> {
                if (types(pk).contains("electric")) {
                    Fx.cast(pk, new Vec3(x, y + 0.6, z), "thundershock", true, "impact_electric");
                } else {
                    Fx.cast(pk, new Vec3(x, y + 0.6, z), "bulletpunch", false, "impact_steel", "metal_sparks");
                }
                level.sendParticles(ParticleTypes.ELECTRIC_SPARK, x, y + 0.6, z, 16, 0.3, 0.3, 0.3, 0.1);
                level.playSound(null, pos, SoundEvents.ANVIL_USE, SoundSource.BLOCKS, 0.4F, 1.6F);
                boost(res, pk.getPokemon());
            }
            case "power" -> {
                Set<String> t = types(pk);
                String kind = t.contains("rock") ? "rock" : (t.contains("ground") ? "ground" : (t.contains("steel") ? "steel" : "fighting"));
                Fx.cast(pk, new Vec3(x, y + 0.4, z), kind.equals("rock") ? "rockthrow" : (kind.equals("ground") ? "bulldoze" : "closecombat"), false, "impact_" + kind);
                level.sendParticles(ParticleTypes.CRIT, x, y + 0.6, z, 12, 0.4, 0.4, 0.4, 0.2);
                level.playSound(null, pos, SoundEvents.PLAYER_ATTACK_STRONG, SoundSource.NEUTRAL, 0.5F, 1.0F);
                boost(res, pk.getPokemon());
            }
            case "grow" -> {
                // área em volta da planta escolhida: 3x3, 5x5 ou 7x7 conforme a evolução (nos frutos de Apricorn, também em altura)
                boolean any = false;
                boolean fruit = apricorn(level.getBlockState(pos));
                for (BlockPos q : BlockPos.betweenClosed(pos.offset(-r, fruit ? -r : 0, -r), pos.offset(r, fruit ? r : 0, r))) {
                    BlockPos p = q.immutable();
                    BlockState s = level.getBlockState(p);
                    if (!p.equals(pos) && !(s.getBlock() instanceof CropBlock) && !(s.getBlock() instanceof StemBlock) && !s.is(BlockTags.SAPLINGS)
                        && !s.is(level.getBlockState(pos).getBlock()) && !apricorn(s)) {
                        // não espalha grama e flores em volta
                        continue;
                    }
                    boolean grew = false;
                    for (int i = 0; i < times; i++) {
                        // a muda pode já ter virado árvore: olha o bloco de novo a cada vez
                        s = level.getBlockState(p);
                        if (s.getBlock() instanceof BonemealableBlock b && !(i > 0 && !grew) && b.isValidBonemealTarget(level, p, s)) {
                            b.performBonemeal(level, level.getRandom(), p, s);
                        } else if (!growApricorn(level, p, s)) {
                            break;
                        }
                        grew = true;
                    }
                    if (grew) {
                        any = true;
                        level.levelEvent(1505, p, 15);
                    }
                }
                if (any) {
                    Fx.cast(pk, new Vec3(x, y + 0.3, z), "razorleaf", true, types(pk).contains("bug") ? "impact_bug" : "impact_grass");
                    level.playSound(null, pos, SoundEvents.BONE_MEAL_USE, SoundSource.BLOCKS, 0.8F, 1.0F);
                }
            }
            case "water" -> {
                // molha e faz crescer a área (3x3 a 7x7); a água alcança um bloco a mais
                for (BlockPos p : BlockPos.betweenClosed(pos.offset(-r - 1, -1, -r - 1), pos.offset(r + 1, -1, r + 1))) {
                    BlockState soil = level.getBlockState(p);
                    if (soil.getBlock() instanceof FarmBlock) {
                        level.setBlock(p, soil.setValue(FarmBlock.MOISTURE, 7), 2);
                    }
                }
                for (BlockPos p : BlockPos.betweenClosed(pos.offset(-r, 0, -r), pos.offset(r, 0, r))) {
                    BlockState s = level.getBlockState(p);
                    if (s.getBlock() instanceof CropBlock crop && !crop.isMaxAge(s)) {
                        level.setBlock(p, crop.getStateForAge(Math.min(crop.getMaxAge(), crop.getAge(s) + times)), 2);
                    }
                }
                Fx.cast(pk, new Vec3(x, y + 0.3, z), "watergun", true, "impact_water");
                level.sendParticles(ParticleTypes.RAIN, x, y + 2.2, z, 60, r + 0.6, 0.2, r + 0.6, 0.0);
                level.sendParticles(ParticleTypes.SPLASH, x, y + 0.2, z, 50, 1.4, 0.2, 1.4, 0.1);
                level.playSound(null, pos, SoundEvents.BUCKET_EMPTY, SoundSource.BLOCKS, 0.4F, 1.4F);
            }
            case "till" -> {
                // ara a área (3x3 a 7x7), só dentro da zona de plantio
                Zones zones = ZoneWork.zonesFor(village, res.job);
                for (BlockPos q : BlockPos.betweenClosed(pos.offset(-r, 0, -r), pos.offset(r, 0, r))) {
                    BlockPos p = q.immutable();
                    BlockState soil = level.getBlockState(p.below());
                    if (zones != null && zones.get(Marker.PLANT).contains(p) && level.getBlockState(p).isAir()
                        && (soil.is(Blocks.DIRT) || soil.is(Blocks.GRASS_BLOCK) || soil.is(Blocks.COARSE_DIRT))) {
                        level.setBlock(p.below(), Blocks.FARMLAND.defaultBlockState(), 3);
                        level.sendParticles(ParticleTypes.POOF, p.getX() + 0.5, p.getY() + 0.1, p.getZ() + 0.5, 6, 0.3, 0.1, 0.3, 0.02);
                    }
                }
                Fx.cast(pk, new Vec3(x, y, z), "bulldoze", false, "impact_ground");
                level.playSound(null, pos.below(), SoundEvents.HOE_TILL, SoundSource.BLOCKS, 1.0F, 0.9F);
            }
            case "pick" -> {
                // derruba todos os frutos maduros da área; o coletor recolhe do chão
                for (BlockPos q : BlockPos.betweenClosed(pos.offset(-r, -r, -r), pos.offset(r, r, r))) {
                    BlockPos p = q.immutable();
                    BlockState s = level.getBlockState(p);
                    if (!ZoneWork.ripeApricorn(s)) {
                        continue;
                    }
                    List<ItemStack> drops = Block.getDrops(s, level, p, null);
                    level.setBlock(p, Blocks.AIR.defaultBlockState(), 3);
                    drops.forEach(drop -> Block.popResource(level, p, drop));
                    level.sendParticles(ParticleTypes.CLOUD, p.getX() + 0.5, p.getY() + 0.5, p.getZ() + 0.5, 6, 0.3, 0.3, 0.3, 0.02);
                }
                Fx.cast(pk, new Vec3(x, y, z), "gust", true, "impact_flying");
                level.playSound(null, pos, SoundEvents.SWEET_BERRY_BUSH_PICK_BERRIES, SoundSource.BLOCKS, 0.8F, 1.0F);
            }
            case "heal" -> {
                // cura todos os feridos em volta, não só um
                for (VillageData.Resident other : village.residents) {
                    if (VillageManager.entity(level, other.entityId) instanceof Mob m && m.getHealth() < m.getMaxHealth() && m.blockPosition().closerThan(pos, 4 + 2 * r)) {
                        Fx.sparkles(level, m.position().add(0.0, m.getBbHeight() * 0.5, 0.0));
                        m.heal(8.0F + 4.0F * stage(pk.getPokemon()) + pk.getPokemon().getLevel() / 10.0F);
                        level.sendParticles(ParticleTypes.HEART, m.getX(), m.getY() + m.getBbHeight() + 0.3, m.getZ(), 4, 0.3, 0.2, 0.3, 0.0);
                    }
                    if (VillageManager.entity(level, other.pokemonId) instanceof PokemonEntity p && Partner.hurt(p) && p.blockPosition().closerThan(pos, 4 + 2 * r)) {
                        Partner.heal(p);
                        Fx.sparkles(level, p.position().add(0.0, p.getBbHeight() * 0.5, 0.0));
                        level.sendParticles(ParticleTypes.HEART, p.getX(), p.getY() + p.getBbHeight() + 0.3, p.getZ(), 4, 0.3, 0.2, 0.3, 0.0);
                    }
                }
                Fx.animate(pk, "cry", "special", "status");
                Fx.particle(level, "heal_circles", pk.position().add(0.0, 0.3, 0.0));
                level.playSound(null, pos, SoundEvents.AMETHYST_BLOCK_CHIME, SoundSource.NEUTRAL, 0.8F, 1.3F);
            }
            default -> {
            }
        }
        pk.swing(net.minecraft.world.InteractionHand.MAIN_HAND);
    }

    // fruto de Apricorn, de qualquer idade
    private static boolean apricorn(BlockState s) {
        var key = net.minecraft.core.registries.BuiltInRegistries.BLOCK.getKey(s.getBlock());
        return key.getNamespace().equals("cobblemon") && key.getPath().endsWith("_apricorn");
    }

    // fruto de Apricorn ainda verde: sobe uma idade
    private static boolean growApricorn(ServerLevel level, BlockPos pos, BlockState s) {
        for (var prop : s.getProperties()) {
            if (prop.getName().equals("age") && prop instanceof net.minecraft.world.level.block.state.properties.IntegerProperty age) {
                int max = age.getPossibleValues().stream().mapToInt(Integer::intValue).max().orElse(0);
                int cur = s.getValue(age);
                if (cur < max) {
                    level.setBlock(pos, s.setValue(age, cur + 1), 2);
                    return true;
                }
            }
        }
        return false;
    }

    private static BlockPos find(ServerLevel level, BlockPos center, int r, java.util.function.Predicate<BlockState> test) {
        for (BlockPos p : BlockPos.betweenClosed(center.offset(-r, -2, -r), center.offset(r, 3, r))) {
            if (test.test(level.getBlockState(p))) {
                return p.immutable();
            }
        }
        return null;
    }

    private static BlockPos pick(ServerLevel level, Zones zones, java.util.function.Predicate<BlockState> test) {
        List<BlockPos> ok = new ArrayList<>();
        for (BlockPos p : zones.get(Marker.PLANT)) {
            if (level.isLoaded(p) && test.test(level.getBlockState(p))) {
                ok.add(p);
            }
        }
        return ok.isEmpty() ? null : ok.get(level.getRandom().nextInt(ok.size()));
    }

    // fruto de Apricorn perto das árvores do pomar: maduro (ripe = true) ou ainda crescendo
    private static BlockPos nearTrees(ServerLevel level, Zones zones, boolean ripe) {
        for (BlockPos p : zones.get(Marker.PLANT)) {
            if (!level.isLoaded(p) || !level.getBlockState(p).is(BlockTags.LOGS)) {
                continue;
            }
            for (BlockPos q : BlockPos.betweenClosed(p.offset(-3, 0, -3), p.offset(3, 9, 3))) {
                BlockState s = level.getBlockState(q);
                var key = net.minecraft.core.registries.BuiltInRegistries.BLOCK.getKey(s.getBlock());
                if (!key.getNamespace().equals("cobblemon") || !key.getPath().endsWith("_apricorn")) {
                    continue;
                }
                boolean isRipe = false;
                for (var prop : s.getProperties()) {
                    if (prop.getName().equals("age") && prop instanceof net.minecraft.world.level.block.state.properties.IntegerProperty age) {
                        isRipe = s.getValue(age) >= age.getPossibleValues().stream().mapToInt(Integer::intValue).max().orElse(0);
                    }
                }
                if (isRipe == ripe) {
                    return q.immutable();
                }
            }
        }
        return null;
    }

    // cura o time dos jogadores perto do Centro Pokémon
    static boolean healPlayers(ServerLevel level, BlockPos center) {
        boolean any = false;
        for (ServerPlayer player : level.players()) {
            if (!player.blockPosition().closerThan(center, 8)) {
                continue;
            }
            PlayerPartyStore party = Cobblemon.INSTANCE.getStorage().getParty(player);
            boolean hurt = false;
            for (Pokemon p : party) {
                if (!p.isFullHealth()) {
                    hurt = true;
                    break;
                }
            }
            if (hurt) {
                party.heal();
                level.sendParticles(ParticleTypes.HEART, player.getX(), player.getY() + 2.1, player.getZ(), 6, 0.4, 0.2, 0.4, 0.0);
                level.playSound(null, center, SoundEvents.AMETHYST_BLOCK_CHIME, SoundSource.BLOCKS, 1.0F, 1.0F);
                player.displayClientMessage(Lang.tr("msg.party_healed"), true);
                any = true;
            }
        }
        return any;
    }
}
