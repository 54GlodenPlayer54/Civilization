package com.civilization;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import net.minecraft.core.BlockPos;
import net.minecraft.network.chat.Component;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.monster.Enemy;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.item.BucketItem;
import net.minecraft.world.level.Level;
import net.neoforged.bus.api.EventPriority;
import net.neoforged.bus.api.SubscribeEvent;
import net.neoforged.neoforge.event.entity.living.LivingIncomingDamageEvent;
import net.neoforged.neoforge.event.entity.player.AttackEntityEvent;
import net.neoforged.neoforge.event.entity.player.PlayerInteractEvent;
import net.neoforged.neoforge.event.level.BlockEvent;
import net.neoforged.neoforge.event.level.ExplosionEvent;

/**
 * Proteção das cidades.
 *
 * Dentro do raio de uma cidade (Config.CITY_RADIUS a partir da prefeitura) só mexe quem tem permissão:
 * o dono, os membros do clã do dono, os jogadores liberados com /city allow e operadores no criativo.
 * Com a gamerule civilizationCityPvp ligada (e o pvp do servidor ligado), a cidade fica aberta para guerra:
 * qualquer um pode quebrar, colocar, abrir e atacar, e os guardas da cidade revidam contra quem não tem permissão.
 *
 * PvP: sem a gamerule, jogadores só se ferem dentro das cidades que ligaram o PvP delas (ver duel). Membros do mesmo clã nunca se ferem
 * (a não ser com clanFriendlyFire na config).
 */
final class CityProtection {
    static final CityProtection INSTANCE = new CityProtection();
    // quanto tempo (ticks) um invasor fica marcado como inimigo dos guardas
    private static final long ENEMY_TICKS = 20L * 90L;
    private final Map<UUID, Long> lastWarning = new HashMap<>();

    private CityProtection() {
    }

    static VillageData.Village cityAt(Level level, BlockPos pos) {
        MinecraftServer server = level.getServer();
        if (server == null) {
            return null;
        }

        return VillageData.get(server).near(level, pos, Config.CITY_RADIUS.get());
    }

    static final int PVP_OFF = 0;
    static final int PVP_OUTSIDERS = 1;
    static final int PVP_ALL = 2;

    /**
     * O PvP desta cidade (Village.pvp, aba Clã) deixa os dois lutarem? Vale só para luta entre jogadores: quebrar e
     * saquear continuam proibidos sem a gamerule civilizationCityPvp.
     */
    static boolean duel(MinecraftServer server, VillageData.Village village, Player a, Player b) {
        return village.pvp == PVP_ALL || village.pvp == PVP_OUTSIDERS && !(allowed(server, a, village) && allowed(server, b, village));
    }

    // construir e quebrar (também atacar animais e moradores)
    static final int BUILD = 1;
    // usar portas, baús, botões, alavancas, camas e interagir com animais e moradores
    static final int USE = 2;

    // tem alguma permissão (construir ou usar) na cidade: dono, clã do dono, liberado ou operador no criativo
    static boolean allowed(MinecraftServer server, Player player, VillageData.Village village) {
        return can(server, player, village, BUILD) || can(server, player, village, USE);
    }

    // tem a permissão pedida, pelas regras da cidade (Village.perms, editadas na aba Clã da prefeitura)
    static boolean can(MinecraftServer server, Player player, VillageData.Village village, int flag) {
        return player.isCreative() && player.hasPermissions(2) || member(server, player.getUUID(), village, flag);
    }

    // como can(), mas só pelas regras da cidade: operador no criativo que não é da vila não conta
    private static boolean member(MinecraftServer server, UUID id, VillageData.Village village, int flag) {
        if (village.owner.equals(id)) {
            return true;
        }

        ClanData.Clan clan = ClanData.get(server).of(village.owner);
        if (clan != null) {
            switch (clan.rank(id)) {
                case LEADER:
                    return true;
                case OFFICER:
                    if ((village.perms[0] & flag) != 0) {
                        return true;
                    }
                    break;
                case MEMBER:
                    if ((village.perms[1] & flag) != 0) {
                        return true;
                    }
                    break;
                default:
                    break;
            }
        }

        return village.trusted.contains(id) && (village.perms[2] & flag) != 0;
    }

    /**
     * Governa a vila como o dono: empregos, obras, evoluções, Estalagem, pedidos do prefeito, guardas.
     * Vale para o dono e para todo grupo com a permissão Construir. Cidades de NPC só obedecem ao líder delas.
     */
    static boolean runs(Player player, VillageData.Village village) {
        return !village.auto && player.getServer() != null && member(player.getServer(), player.getUUID(), village, BUILD);
    }

    // Usa a vila como o dono: itens dos moradores, armazém, item de referência. Grupos com a permissão Usar
    static boolean uses(Player player, VillageData.Village village) {
        return !village.auto && player.getServer() != null && member(player.getServer(), player.getUUID(), village, USE);
    }

    // é da vila: dono ou alguém com qualquer uma das permissões (ouve os moradores, vê as obras)
    static boolean belongs(Player player, VillageData.Village village) {
        return runs(player, village) || uses(player, village);
    }

    // Jogadores online da vila, o dono primeiro. Vazio nas cidades de NPC
    static List<ServerPlayer> people(MinecraftServer server, VillageData.Village village) {
        List<ServerPlayer> out = new ArrayList<>();
        for (ServerPlayer player : server.getPlayerList().getPlayers()) {
            if (belongs(player, village)) {
                out.add(village.owner.equals(player.getUUID()) ? 0 : out.size(), player);
            }
        }

        return out;
    }

    // quem recebe os avisos da vila: o dono, ou outro jogador da vila se ele não estiver online; null = ninguém
    static ServerPlayer contact(MinecraftServer server, VillageData.Village village) {
        List<ServerPlayer> people = people(server, village);
        return people.isEmpty() ? null : people.get(0);
    }

    // pode mexer na prefeitura (clã e permissões): dono, líder e oficiais do clã do dono
    static boolean manages(MinecraftServer server, Player player, VillageData.Village village) {
        if (village.owner.equals(player.getUUID()) || player.hasPermissions(2)) {
            return true;
        }

        ClanData.Clan clan = ClanData.get(server).of(village.owner);
        return clan != null && clan.manages(player.getUUID());
    }

    // pode interagir agora: tem permissão ou o PvP das cidades está ligado
    static boolean open(MinecraftServer server, Player player, VillageData.Village village) {
        return allowed(server, player, village) || Rules.cityPvp(server);
    }

    // marca o jogador como inimigo da cidade (os guardas vão atrás dele)
    static void enemy(ServerPlayer player, VillageData.Village village) {
        if (!player.isCreative() && !player.isSpectator()) {
            village.enemies.put(player.getUUID(), player.serverLevel().getGameTime() + ENEMY_TICKS);
        }
    }

    /**
     * Confere a ação de um jogador numa posição. Devolve false (e avisa) se ele não pode; se pode só porque o PvP
     * das cidades está ligado, vira inimigo dos guardas.
     */
    private boolean check(ServerPlayer player, BlockPos pos, int flag) {
        VillageData.Village village = cityAt(player.level(), pos);
        if (village == null) {
            return true;
        }

        MinecraftServer server = player.server;
        if (can(server, player, village, flag) || flag == USE && village.auto && this.visitor(player, pos)) {
            return true;
        } else if (Rules.cityPvp(server)) {
            enemy(player, village);
            return true;
        }

        this.warn(player, village);
        return false;
    }

    private void warn(ServerPlayer player, VillageData.Village village) {
        long now = player.serverLevel().getGameTime();
        Long last = this.lastWarning.get(player.getUUID());
        if (last == null || now - last > 40L || now < last) {
            this.lastWarning.put(player.getUUID(), now);
            player.displayClientMessage(
                Lang.tr(allowed(player.server, player, village) ? "city.denied_action" : "city.denied", village.name).withStyle(net.minecraft.ChatFormatting.RED), true
            );
        }
    }

    @SubscribeEvent(priority = EventPriority.HIGH)
    public void onBreak(BlockEvent.BreakEvent event) {
        if (event.getPlayer() instanceof ServerPlayer player && !this.check(player, event.getPos(), BUILD)) {
            event.setCanceled(true);
        }
    }

    @SubscribeEvent(priority = EventPriority.HIGH)
    public void onPlace(BlockEvent.EntityPlaceEvent event) {
        if (event.getEntity() instanceof ServerPlayer player && !this.check(player, event.getPos(), BUILD)) {
            event.setCanceled(true);
            player.containerMenu.sendAllDataToRemote();
        }
    }

    @SubscribeEvent(priority = EventPriority.HIGH)
    public void onUseBlock(PlayerInteractEvent.RightClickBlock event) {
        if (event.getEntity() instanceof ServerPlayer player) {
            VillageData.Village raided = cityAt(player.level(), event.getPos());
            if (Reputation.loots(player, raided, event.getPos())) {
                // cidade de NPC: o baú abre, mas levar as coisas é roubo (ver Reputation)
                event.setUseItem(net.neoforged.neoforge.common.util.TriState.FALSE);
                Reputation.INSTANCE.touch(player, raided);
            } else if (!this.check(player, event.getPos(), USE)) {
                event.setCanceled(true);
            } else {
                VillageData.Village village = cityAt(player.level(), event.getPos());
                if (village != null && village.auto && !can(player.server, player, village, USE) && !Rules.cityPvp(player.server)) {
                    // visitante: usa a porta ou a City Hall, mas não o item da mão (isqueiro, balde...)
                    event.setUseItem(net.neoforged.neoforge.common.util.TriState.FALSE);
                }
            }
        }
    }

    /**
     * Cidades de NPC recebem visitas: qualquer um abre portas e portões, toca o sino e olha a City Hall e as outras
     * construções do mod. Baús podem ser saqueados (Reputation.loots); camas e o resto continuam sendo da cidade.
     */
    private boolean visitor(ServerPlayer player, BlockPos pos) {
        net.minecraft.world.level.block.Block block = player.level().getBlockState(pos).getBlock();
        return block instanceof net.minecraft.world.level.block.DoorBlock || block instanceof net.minecraft.world.level.block.FenceGateBlock
            || block instanceof net.minecraft.world.level.block.TrapDoorBlock || block instanceof net.minecraft.world.level.block.BellBlock
            || block instanceof net.minecraft.world.level.block.CraftingTableBlock || block instanceof TownHallBlock || block instanceof BuilderHutBlock
            || block instanceof VillageBlock || block instanceof WorkBlock;
    }

    // conversar com um morador (ou comprar do mascate) de uma cidade de NPC é livre
    private boolean talks(ServerPlayer player, Entity target) {
        if (Caravans.abandoned(target)) {
            return true;
        }

        VillageData.Village village = cityAt(player.level(), target.blockPosition());
        return village != null && village.auto && (target instanceof ResidentEntity || target.getPersistentData().contains(Merchants.TAG));
    }

    // baldes despejam pelo uso do item (não passam pelo evento de colocar bloco)
    @SubscribeEvent(priority = EventPriority.HIGH)
    public void onUseItem(PlayerInteractEvent.RightClickItem event) {
        if (event.getEntity() instanceof ServerPlayer player && event.getItemStack().getItem() instanceof BucketItem
            && !this.check(player, player.blockPosition(), BUILD)) {
            event.setCanceled(true);
        }
    }

    private boolean protectedEntity(Entity target) {
        return !(target instanceof Player) && !(target instanceof Enemy) && !target.getPersistentData().contains("civilization_raid")
            && !target.getPersistentData().contains(Invasions.TAG) && !Wars.isWarrior(target)
            // ladrões e salteadores: qualquer jogador pode lutar com eles e ficar com o saque
            && !Thieves.free(target);
    }

    @SubscribeEvent(priority = EventPriority.HIGH)
    public void onUseEntity(PlayerInteractEvent.EntityInteract event) {
        if (event.getEntity() instanceof ServerPlayer player && this.protectedEntity(event.getTarget()) && !this.talks(player, event.getTarget())
            && !this.check(player, event.getTarget().blockPosition(), USE)) {
            event.setCanceled(true);
        }
    }

    @SubscribeEvent(priority = EventPriority.HIGH)
    public void onUseEntityAt(PlayerInteractEvent.EntityInteractSpecific event) {
        if (event.getEntity() instanceof ServerPlayer player && this.protectedEntity(event.getTarget()) && !this.talks(player, event.getTarget())
            && !this.check(player, event.getTarget().blockPosition(), USE)) {
            event.setCanceled(true);
        }
    }

    @SubscribeEvent(priority = EventPriority.HIGH)
    public void onAttack(AttackEntityEvent event) {
        if (event.getEntity() instanceof ServerPlayer player && this.protectedEntity(event.getTarget()) && !Reputation.attacks(player, event.getTarget()) && !Caravans.robs(player, event.getTarget())
            && !this.check(player, event.getTarget().blockPosition(), BUILD)) {
            event.setCanceled(true);
        }
    }

    // dano entre jogadores, e dano de jogadores (flechas, etc.) em moradores e animais da cidade
    @SubscribeEvent(priority = EventPriority.HIGH)
    public void onDamage(LivingIncomingDamageEvent event) {
        LivingEntity target = event.getEntity();
        if (target.level().isClientSide() || !(event.getSource().getEntity() instanceof ServerPlayer attacker) || attacker == target) {
            return;
        }

        MinecraftServer server = attacker.server;
        if (target instanceof ServerPlayer victim) {
            VillageData.Village village = cityAt(victim.level(), victim.blockPosition());
            if (village != null && village.pvp == PVP_ALL) {
                // cidade em "todos": até aliados treinam entre si
            } else if (!Config.CLAN_FRIENDLY_FIRE.get() && ClanData.get(server).allies(attacker.getUUID(), victim.getUUID())) {
                event.setCanceled(true);
                return;
            }

            if (village == null) {
                return;
            }

            if (!Rules.cityPvp(server) && !duel(server, village, attacker, victim)) {
                event.setCanceled(true);
                this.warnPvp(attacker);
            } else if (!allowed(server, attacker, village) && allowed(server, victim, village)) {
                // atacou um defensor dentro da cidade dele: os guardas reagem
                enemy(attacker, village);
            }
        } else if (this.protectedEntity(target) && !Reputation.attacks(attacker, target) && !Caravans.robs(attacker, target) && !this.check(attacker, target.blockPosition(), BUILD)) {
            event.setCanceled(true);
        }
    }

    private void warnPvp(ServerPlayer player) {
        long now = player.serverLevel().getGameTime();
        Long last = this.lastWarning.get(player.getUUID());
        if (last == null || now - last > 40L || now < last) {
            this.lastWarning.put(player.getUUID(), now);
            player.displayClientMessage(Lang.tr("city.no_pvp").withStyle(net.minecraft.ChatFormatting.RED), true);
        }
    }

    // TNT acesa por quem não tem permissão não quebra blocos dentro da cidade
    @SubscribeEvent
    public void onExplosion(ExplosionEvent.Detonate event) {
        if (!(event.getLevel() instanceof ServerLevel level) || !(event.getExplosion().getIndirectSourceEntity() instanceof ServerPlayer player)) {
            return;
        }

        MinecraftServer server = level.getServer();
        if (Rules.cityPvp(server)) {
            return;
        }

        event.getAffectedBlocks().removeIf(pos -> {
            VillageData.Village village = cityAt(level, pos);
            return village != null && !can(server, player, village, BUILD);
        });
        event.getAffectedEntities().removeIf(e -> {
            if (!this.protectedEntity(e) && !(e instanceof Player)) {
                return false;
            }

            VillageData.Village village = cityAt(level, e.blockPosition());
            return village != null && !can(server, player, village, BUILD);
        });
    }

    static Component status(MinecraftServer server) {
        return Lang.tr(Rules.cityPvp(server) ? "clan.pvp_on" : "clan.pvp_off");
    }
}
