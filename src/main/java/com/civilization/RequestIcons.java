package com.civilization;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.function.Consumer;
import net.minecraft.core.BlockPos;
import net.minecraft.core.RegistryAccess;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.ListTag;
import net.minecraft.network.chat.Component;
import net.minecraft.network.chat.MutableComponent;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.Container;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.Items;
import net.neoforged.bus.api.SubscribeEvent;
import net.neoforged.neoforge.event.entity.player.PlayerEvent.PlayerLoggedOutEvent;
import net.neoforged.neoforge.event.tick.ServerTickEvent;

/**
 * Ícones dos pedidos da vila, em cima do lugar a que cada um pertence (desenhados pelo RequestIconsHud):
 * - local de trabalho: ferramenta, sementes, mudas, pedregulho, carvão, armadura... e vaga sem ninguém;
 * - casa: comida, ferimento e Maçã Doce (quem não tem casa aparece na City Hall);
 * - City Hall: casas que faltam e os pedidos de construção do prefeito; baú da obra: ferramentas e materiais;
 * - armazém cheio.
 * Pedidos iguais no mesmo lugar viram um ícone só. Só os jogadores da vila recebem (CityProtection.belongs).
 */
final class RequestIcons {
    static final RequestIcons INSTANCE = new RequestIcons();
    // impede alguém de trabalhar
    static final int URGENT = 0;
    // espera uma decisão do jogador
    static final int DECISION = 1;
    // ajudaria, mas a vila segue sem
    static final int WISH = 2;
    private static final int RANGE = 128;
    private static final int EVERY = 40;
    private static final int MAX_NAMES = 3;
    private final Map<UUID, CompoundTag> shown = new HashMap<>();

    // um pedido: onde aparece, o que falta (key igual no mesmo lugar = junta), como resolver (need.how.*) e quem pede
    record Need(BlockPos pos, int entity, String key, Item icon, Component label, String how, int kind, String who) {
        Need(BlockPos pos, String key, Item icon, Component label, String how, int kind, String who) {
            this(pos, 0, key, icon, label, how, kind, who);
        }

        // pedido em cima da cabeça de alguém (o balão acompanha a entidade)
        static Need over(Entity entity, String key, Item icon, Component label, String how, int kind, String who) {
            return new Need(BlockPos.ZERO, entity.getId(), key, icon, label, how, kind, who);
        }
    }

    // pedidos de outras partes do mod (quem não é morador ainda, por exemplo)
    interface Source {
        void collect(ServerLevel level, VillageData.Village village, Consumer<Need> out);
    }

    private static final List<Source> SOURCES = new ArrayList<>();

    // liga uma fonte de pedidos; chamada a cada 2 segundos para cada vila com jogador dela por perto
    static void source(Source source) {
        SOURCES.add(source);
    }

    @SubscribeEvent
    public void onTick(ServerTickEvent.Post event) {
        if (event.getServer().getTickCount() % EVERY == 0) {
            Civilization.guard("request icons", () -> this.refresh(event.getServer()));
        }
    }

    @SubscribeEvent
    public void onLogout(PlayerLoggedOutEvent event) {
        this.shown.remove(event.getEntity().getUUID());
    }

    private void refresh(MinecraftServer server) {
        VillageData data = VillageData.get(server);
        Map<UUID, CompoundTag> done = new HashMap<>();
        for (ServerPlayer player : server.getPlayerList().getPlayers()) {
            VillageData.Village village = nearest(data, player);
            CompoundTag tag = village == null ? new CompoundTag()
                : done.computeIfAbsent(village.id, id -> pack(collect(server, player.serverLevel(), village), server.registryAccess()));
            if (!tag.equals(this.shown.getOrDefault(player.getUUID(), new CompoundTag()))) {
                this.shown.put(player.getUUID(), tag);
                ScreenPayload.send(player, "request_icons", tag);
            }
        }
    }

    private static VillageData.Village nearest(VillageData data, ServerPlayer player) {
        VillageData.Village best = null;
        double bestDist = (double)RANGE * RANGE;
        for (VillageData.Village village : data.villages) {
            if (village.dimension == player.level().dimension()) {
                double dist = village.center.distSqr(player.blockPosition());
                if (dist <= bestDist && CityProtection.belongs(player, village)) {
                    best = village;
                    bestDist = dist;
                }
            }
        }

        return best;
    }

    // tudo o que a vila pede agora
    private static List<Need> collect(MinecraftServer server, ServerLevel level, VillageData.Village village) {
        List<Need> out = new ArrayList<>();
        ConstructionManager.INSTANCE.siteNeeds(server, village, out::add);
        boolean healer = VillageLife.healerReady(server, village);
        for (int i = 0; i < village.residents.size(); i++) {
            VillageData.Resident res = village.residents.get(i);
            BlockPos home = res.home != null ? res.home : village.center;
            BlockPos work = village.works.get(res.job);
            for (Requests.Need need : Requests.list(village, i, Life.now())) {
                add(out, village, res, need, home, work == null ? home : work);
            }

            if (!healer && VillageManager.entity(level, res.entityId) instanceof LivingEntity body && body.getHealth() < body.getMaxHealth() * 0.6F) {
                out.add(new Need(home, "heal", Items.GLISTERING_MELON_SLICE, Lang.tr("need.heal"), "healer", URGENT, res.fullName()));
            }
        }

        for (Proposals.Proposal p : village.proposals) {
            Component name = Component.translatable("block.civilization." + p.block);
            Item icon = BuiltInRegistries.ITEM.get(net.minecraft.resources.ResourceLocation.fromNamespaceAndPath(Civilization.ID, p.block));
            out.add(new Need(village.center, "proposal_" + p.block, icon, Lang.tr("need.proposal", name), "requests", DECISION, ""));
        }

        if (village.hut != null && village.builder < 0) {
            out.add(new Need(village.hut, "worker", Items.PLAYER_HEAD, Lang.tr("need.worker", Lang.tr("role.builder.male")), "hire", DECISION, ""));
        }

        village.works.forEach((job, pos) -> {
            if (job.staffed() && job.available() && village.built.contains(job.blockId) && village.residents.stream().noneMatch(r -> r.job == job)) {
                out.add(new Need(pos, "worker", Items.PLAYER_HEAD, Lang.tr("need.worker", job.title(false)), "hire", DECISION, ""));
            }
        });

        List<Container> stock = VillageLife.warehouse(server, level, village);
        if (village.warehouse != null && !stock.isEmpty() && stock.stream().allMatch(RequestIcons::full)) {
            out.add(new Need(village.warehouse, "warehouse_full", Items.CHEST, Lang.tr("need.warehouse_full"), "space", URGENT, ""));
        }

        for (VillageData.House house : village.houses) {
            int[] couple = house.built && !house.loveApple && Family.living(village, house.pos) < house.beds ? Family.couple(village, house.pos) : null;
            if (couple != null) {
                out.add(new Need(house.pos, "apple", Registry.LOVE_APPLE.get(), Lang.tr("need.apple"), "apple", WISH,
                    village.residents.get(couple[0]).first + " & " + village.residents.get(couple[1]).first));
            }
        }

        for (Source source : SOURCES) {
            source.collect(level, village, out::add);
        }

        return out;
    }

    // pedido de um morador: escolhe o lugar, o texto curto e como resolver
    private static void add(List<Need> out, VillageData.Village village, VillageData.Resident res, Requests.Need need, BlockPos home, BlockPos work) {
        String key = need.key();
        BlockPos pos = switch (key) {
            case "food" -> home;
            case "home" -> village.center;
            case "builder_tools" -> village.hut == null ? home : village.hut;
            default -> work;
        };
        if (key.equals("site")) {
            // a obra ja mostra no baú dela exatamente o que falta
            return;
        }

        String how = switch (key) {
            case "place" -> "build";
            case "home" -> "house";
            case "no_work_zone" -> "plan";
            case "better_tool", "better_pick", "armor", "builder_tools" -> "give";
            default -> "stock";
        };
        Component label = switch (key) {
            case "tool", "better_tool" -> Lang.tr("need." + key, res.job.toolName());
            case "place" -> Lang.tr("need.place", res.job.place());
            default -> Lang.tr("need." + key);
        };
        out.add(new Need(pos, key, need.icon(), label, how, need.urgent() ? URGENT : WISH, res.fullName()));
    }

    private static boolean full(Container box) {
        for (int i = 0; i < box.getContainerSize(); i++) {
            if (box.getItem(i).isEmpty()) {
                return false;
            }
        }

        return true;
    }

    // junta os pedidos iguais do mesmo lugar e monta os dados do cliente, um grupo por lugar
    private static CompoundTag pack(List<Need> needs, RegistryAccess access) {
        record Spot(BlockPos pos, int entity) {
        }

        Map<Spot, Map<String, List<Need>>> places = new LinkedHashMap<>();
        for (Need need : needs) {
            places.computeIfAbsent(new Spot(need.pos(), need.entity()), k -> new LinkedHashMap<>()).computeIfAbsent(need.key(), k -> new ArrayList<>()).add(need);
        }

        ListTag list = new ListTag();
        places.forEach((spot, byKey) -> {
            ListTag entries = new ListTag();
            byKey.values().stream().sorted(java.util.Comparator.comparingInt(RequestIcons::kind)).forEach(same -> {
                Need first = same.get(0);
                CompoundTag e = new CompoundTag();
                e.putString("item", BuiltInRegistries.ITEM.getKey(first.icon()).toString());
                e.putString("label", Lang.json(first.label(), access));
                e.putString("who", Lang.json(names(same), access));
                e.putString("how", first.how());
                e.putInt("kind", kind(same));
                entries.add(e);
            });
            CompoundTag place = new CompoundTag();
            place.putLong("pos", spot.pos().asLong());
            if (spot.entity() != 0) {
                place.putInt("entity", spot.entity());
            }

            place.put("entries", entries);
            list.add(place);
        });
        CompoundTag tag = new CompoundTag();
        if (!list.isEmpty()) {
            tag.put("places", list);
        }

        return tag;
    }

    private static int kind(List<Need> same) {
        return same.stream().mapToInt(Need::kind).min().orElse(WISH);
    }

    private static MutableComponent names(List<Need> same) {
        List<String> who = same.stream().map(Need::who).filter(w -> !w.isEmpty()).distinct().toList();
        MutableComponent out = Component.empty();
        for (int i = 0; i < Math.min(MAX_NAMES, who.size()); i++) {
            // quem pede é um morador (ou casal) ou uma obra, pelo nome da planta
            Component known = Names.known(who.get(i));
            out.append(i == 0 ? "" : ", ").append(known != null ? known : Names.plan(who.get(i)));
        }

        return who.size() > MAX_NAMES ? out.append(" ").append(Lang.tr("need.more", who.size() - MAX_NAMES)) : out;
    }
}
