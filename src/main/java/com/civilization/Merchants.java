package com.civilization;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Random;
import net.minecraft.ChatFormatting;
import net.minecraft.core.BlockPos;
import net.minecraft.network.chat.Component;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.sounds.SoundEvents;
import net.minecraft.sounds.SoundSource;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.EntityType;
import net.minecraft.world.entity.npc.WanderingTrader;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.item.trading.ItemCost;
import net.minecraft.world.item.trading.MerchantOffer;
import net.minecraft.world.item.trading.MerchantOffers;
import net.minecraft.world.level.levelgen.Heightmap;
import net.neoforged.bus.api.SubscribeEvent;
import net.neoforged.neoforge.event.tick.ServerTickEvent;

/**
 * Vendedores ambulantes (0.26.0): de tempos em tempos um mascate chega na cidade com a carroça dele, vindo pela
 * estrada de uma cidade vizinha quando há uma, fica até a manhã seguinte perto da City Hall e vai embora.
 * Com o Portão da Cidade (0.30.0) ele chega pela estrada até o portão e atende ali; sem portão, perto da City Hall.
 * Vende sementes, mudas, ferro, couro, carroças e às vezes a Maçã Doce; compra colheita, madeira e pedra.
 * Cidades ligadas por estrada recebem visitas com mais frequência (cada ligação encurta o intervalo em 25%).
 */
final class Merchants {
    static final Merchants INSTANCE = new Merchants();
    static final String TAG = "civilization_mascate";
    // cidade de onde ele veio: comprar dele tambem agrada essa cidade
    static final String ORIGIN = "civilization_mascate_origem";
    private static final long DAY = 24000L;

    private Merchants() {
    }

    @SubscribeEvent
    public void onCommands(net.neoforged.neoforge.event.RegisterCommandsEvent event) {
        event.getDispatcher().register(
            net.minecraft.commands.Commands.literal("civilization").then(
                net.minecraft.commands.Commands.literal("peddler")
                    .requires(s -> s.hasPermission(2))
                    .executes(c -> {
                        ServerPlayer player = c.getSource().getPlayerOrException();
                        VillageData.Village v = CityProtection.cityAt(player.level(), player.blockPosition());
                        if (v == null || v.merchant != null) {
                            c.getSource().sendFailure(Lang.tr(v == null ? "msg.merchant_no_city" : "msg.merchant_already"));
                            return 0;
                        }

                        VillageData data = VillageData.get(player.server);
                        if (arrive(player.server, player.serverLevel(), data, v)) {
                            data.setDirty();
                            return 1;
                        }

                        return 0;
                    })
            )
        );
    }

    static long interval(VillageData data, VillageData.Village v) {
        int links = Roads.connections(data, v);
        // o portão chama 10% a mais por nível, e o porteiro outros 10%
        double gate = gateLevel(v) * 0.1 + (keeper(v) ? 0.1 : 0.0);
        double f = Math.max(0.25, 1.0 - 0.25 * links - gate);
        return (long)(DAY * Config.MERCHANT_DAYS.get() * f);
    }

    // nível do Portão da Cidade pronto, ou 0
    static int gateLevel(VillageData.Village v) {
        return v.works.containsKey(Job.PORTEIRO) && v.built.contains(Job.PORTEIRO.blockId) ? Math.max(1, Levels.of(v, Job.PORTEIRO)) : 0;
    }

    private static boolean keeper(VillageData.Village v) {
        return gateLevel(v) > 0 && v.residents.stream().anyMatch(r -> r.job == Job.PORTEIRO);
    }

    // de que cidade o comerciante vem: uma ligada por estrada; com portão, também outra que o mundo já tenha
    private static VillageData.Village from(MinecraftServer server, VillageData data, VillageData.Village v, Random random) {
        List<VillageData.Village> linked = new ArrayList<>();
        List<VillageData.Village> known = new ArrayList<>();
        for (VillageData.Village o : data.villages) {
            if (o != v && o.dimension.equals(v.dimension) && o.firstBuilt && !embargo(server, v, o)) {
                (v.linked.contains(o.id) ? linked : known).add(o);
            }
        }

        List<VillageData.Village> pick = !linked.isEmpty() ? linked : gateLevel(v) > 0 ? known : linked;
        return pick.isEmpty() ? null : pick.get(random.nextInt(pick.size()));
    }

    // cidade em guerra ou de mal com esta não manda comerciante
    private static boolean embargo(MinecraftServer server, VillageData.Village v, VillageData.Village o) {
        if (v.auto && o.auto) {
            return Relations.is(server, v.id, o.id, Relations.WAR);
        }

        VillageData.Village npc = v.auto ? v : o;
        Reputation.Rel rel = npc.auto ? Reputation.of(server, npc, (npc == v ? o : v).owner) : null;
        return rel != null && (rel.war || rel.score <= Reputation.DISLIKED);
    }

    // a mesma oferta com o preço de amigo: mais mercadoria por esmeralda, ou menos itens pedidos por ela
    static MerchantOffer better(MerchantOffer offer, float bonus) {
        if (bonus <= 0.0F) {
            return offer;
        }

        ItemStack result = offer.getResult().copy();
        ItemStack cost = offer.getBaseCostA();
        if (!cost.is(Items.EMERALD)) {
            return new MerchantOffer(new ItemCost(cost.getItem(), Math.max(1, Math.round(cost.getCount() * (1.0F - bonus * 0.5F)))), result, offer.getMaxUses(), offer.getXp(), 0.0F);
        } else if (result.getMaxStackSize() == 1 || result.getCount() == 1) {
            return new MerchantOffer(new ItemCost(Items.EMERALD, Math.max(1, Math.round(cost.getCount() * (1.0F - bonus)))), result, offer.getMaxUses(), offer.getXp(), 0.0F);
        }

        result.setCount(Math.min(result.getMaxStackSize(), Math.round(result.getCount() * (1.0F + bonus))));
        return new MerchantOffer(new ItemCost(Items.EMERALD, cost.getCount()), result, offer.getMaxUses(), offer.getXp(), 0.0F);
    }

    // lugar do lado de fora do portão, a uns 20 blocos dele, de onde o comerciante vem andando
    private static BlockPos outside(ServerLevel level, VillageData.Village v, BlockPos gate, Random random) {
        BlockPos in = Entrances.gate(level, v, false);
        double dx = gate.getX() - (in == null || in.equals(gate) ? v.center : in).getX();
        double dz = gate.getZ() - (in == null || in.equals(gate) ? v.center : in).getZ();
        double len = Math.max(1.0, Math.sqrt(dx * dx + dz * dz));
        for (int d = 20; d >= 5; d -= 5) {
            BlockPos at = new BlockPos((int)Math.round(gate.getX() + dx / len * d), gate.getY(), (int)Math.round(gate.getZ() + dz / len * d));
            BlockPos spot = level.isLoaded(at) ? Spots.find(level, v, at, 0, 4, random, false) : null;
            if (spot != null) {
                return spot;
            }
        }

        return gate;
    }

    @SubscribeEvent
    public void onServerTick(ServerTickEvent.Post e) {
        MinecraftServer server = e.getServer();
        if (server.getTickCount() % 100 != 37 || !Config.MERCHANTS.get()) {
            return;
        }

        VillageData data = VillageData.get(server);
        for (VillageData.Village v : new ArrayList<>(data.villages)) {
            ServerLevel level = server.getLevel(v.dimension);
            if (level != null && level.isPositionEntityTicking(v.center)) {
                Civilization.guard("merchant", () -> this.tick(server, level, data, v));
            }
        }
    }

    private void tick(MinecraftServer server, ServerLevel level, VillageData data, VillageData.Village v) {
        long now = level.getGameTime();
        if (v.merchant != null) {
            Entity m = level.getEntity(v.merchant);
            if (m == null || !m.isAlive()) {
                v.merchant = null;
                v.merchantCart = null;
                data.setDirty();
            }

            return;
        }

        if (!v.firstBuilt || v.residents.size() < 3) {
            return;
        }

        if (v.merchantAt == 0L) {
            v.merchantAt = now + interval(data, v) / 2;
            data.setDirty();
            return;
        }

        long time = level.getDayTime() % DAY;
        if (now < v.merchantAt || time > 9000L || level.getNearestPlayer(v.center.getX(), v.center.getY(), v.center.getZ(), 96.0, false) == null) {
            return;
        }

        if (arrive(server, level, data, v)) {
            v.merchantAt = now + interval(data, v);
            data.setDirty();
        }
    }

    // por onde chega quem vem a pé, sem cidade de origem: o lado de fora do portão, a estrada ou a beirada da vila
    static BlockPos entry(ServerLevel level, VillageData data, VillageData.Village v, Random random) {
        BlockPos gate = Entrances.gate(level, v, true);
        BlockPos at = gate != null ? outside(level, v, gate, random) : Roads.roadPoint(level, data, v, 40, random);
        return at != null && level.isLoaded(at) ? at : Spots.find(level, v, v.center, 26, 40, random, false);
    }

    // Faz o mascate chegar agora. Também usado pelo comando de op
    static boolean arrive(MinecraftServer server, ServerLevel level, VillageData data, VillageData.Village v) {
        Random random = new Random(level.getRandom().nextLong());
        VillageData.Village from = from(server, data, v, random);
        BlockPos gate = Entrances.gate(level, v, true);
        BlockPos at = from == null ? null : v.arrivals.get(from.id);
        if (gate != null) {
            // vem pela estrada até o portão, e para quem não tem estrada o lado de fora dele serve
            if (at == null || !level.isLoaded(at) || at.distSqr(gate) > 48 * 48) {
                at = outside(level, v, gate, random);
            }
        } else if (at == null) {
            at = Roads.roadPoint(level, data, v, 40, random);
        }

        if (at == null || !level.isLoaded(at)) {
            at = Spots.find(level, v, v.center, 26, 40, random, false);
        }

        if (at == null) {
            at = Spots.find(level, v, v.center, 10, 24, random, false);
        }

        if (at == null) {
            return false;
        }

        WanderingTrader trader = EntityType.WANDERING_TRADER.create(level);
        if (trader == null) {
            return false;
        }

        boolean female = random.nextBoolean();
        List<String> names = female ? VillageManager.FEMALE : VillageManager.MALE;
        String name = names.get(random.nextInt(names.size()));
        trader.moveTo(at.getX() + 0.5, at.getY(), at.getZ() + 0.5, random.nextFloat() * 360.0F, 0.0F);
        trader.setCustomName((from == null ? Lang.tr(female ? "merchant.name.female" : "merchant.name.male", Names.first(name))
            : Lang.tr(female ? "merchant.name_from.female" : "merchant.name_from.male", Names.first(name), from.name)).withStyle(ChatFormatting.GOLD));
        trader.setCustomNameVisible(true);
        // sem a voz de villager
        trader.setSilent(true);
        // fica até a manhã seguinte (pelo menos meio dia)
        long time = level.getDayTime() % DAY;
        trader.setDespawnDelay((int)Math.max(DAY / 2, DAY - time + 1000L));
        // com portão, atende na entrada de dentro dele
        BlockPos stand = gate == null ? v.center : Entrances.gate(level, v, false);
        trader.setWanderTarget(stand);
        if (gate != null) {
            trader.restrictTo(stand, 12);
        }

        trader.getPersistentData().putString(TAG, v.id.toString());
        MerchantOffers offers = trader.getOffers();
        offers.clear();
        offers.addAll(offers(v, random));
        if (from != null) {
            trader.getPersistentData().putString(ORIGIN, from.id.toString());
            float bonus = v.auto ? 0.0F : Reputation.bonus(server, from, v.owner);
            offers.replaceAll(o -> better(o, bonus));
        }

        level.addFreshEntity(trader);

        CartEntity cart = Registry.CART.get().create(level);
        if (cart != null) {
            int lv = Math.max(1, Math.min(4, Levels.of(v, Levels.HALL)));
            cart.setCartLevel(lv);
            cart.lock(trader.getUUID());
            cart.moveTo(at.getX() + 1.5, at.getY(), at.getZ() + 1.5, trader.getYRot(), 0.0F);
            cart.setCustomName(Lang.tr("merchant.cart", Names.first(name)));
            // carga de enfeite (não dá para abrir)
            cart.cargo.setItem(0, new ItemStack(Items.CHEST));
            level.addFreshEntity(cart);
            v.merchantCart = cart.getUUID();
        }

        v.merchant = trader.getUUID();
        level.playSound(null, at, SoundEvents.BELL_BLOCK, SoundSource.NEUTRAL, 1.0F, 1.2F);
        Component msg = Lang.tr(gate == null ? "msg.merchant_arrived" : "msg.merchant_arrived_gate", trader.getCustomName(), v.name);
        for (ServerPlayer p : level.players()) {
            if (CityProtection.belongs(p, v) || p.blockPosition().distSqr(v.center) < 160 * 160) {
                p.sendSystemMessage(msg.copy().withStyle(ChatFormatting.GOLD));
            }
        }

        return true;
    }

    private static MerchantOffer sell(Item item, int count, int emeralds, int uses) {
        return new MerchantOffer(new ItemCost(Items.EMERALD, emeralds), new ItemStack(item, count), uses, 1, 0.05F);
    }

    private static MerchantOffer buy(Item item, int count, int uses) {
        return new MerchantOffer(new ItemCost(item, count), new ItemStack(Items.EMERALD), uses, 1, 0.05F);
    }

    // mercadorias que vêm de fora, embaralhadas (o mascate e a barraca do Mercado escolhem as primeiras)
    static List<MerchantOffer> goods(Random random) {
        List<MerchantOffer> sells = new ArrayList<>(List.of(
            sell(Items.OAK_SAPLING, 2, 1, 8), sell(Items.BIRCH_SAPLING, 2, 1, 8), sell(Items.SPRUCE_SAPLING, 2, 1, 8),
            sell(Items.JUNGLE_SAPLING, 2, 1, 8), sell(Items.ACACIA_SAPLING, 2, 1, 8), sell(Items.DARK_OAK_SAPLING, 2, 1, 8),
            sell(Items.CHERRY_SAPLING, 1, 2, 6), sell(Items.WHEAT_SEEDS, 8, 1, 12), sell(Items.BEETROOT_SEEDS, 8, 1, 12),
            sell(Items.PUMPKIN_SEEDS, 4, 1, 12), sell(Items.MELON_SEEDS, 4, 1, 12), sell(Items.CARROT, 4, 1, 12),
            sell(Items.POTATO, 4, 1, 12), sell(Items.SUGAR_CANE, 4, 1, 12), sell(Items.BAMBOO, 4, 1, 12),
            sell(Items.SWEET_BERRIES, 4, 1, 12), sell(Items.COCOA_BEANS, 4, 1, 12), sell(Items.IRON_INGOT, 3, 2, 10),
            sell(Items.COAL, 8, 1, 16), sell(Items.LEATHER, 3, 1, 12), sell(Items.WHITE_WOOL, 4, 1, 12),
            sell(Items.GLASS, 8, 2, 8), sell(Items.BRICKS, 8, 2, 8), sell(Items.BREAD, 6, 1, 12),
            sell(Items.LANTERN, 2, 2, 8), sell(Items.NAME_TAG, 1, 5, 2), sell(Items.SADDLE, 1, 6, 2), sell(Items.LEAD, 2, 2, 4)
        ));
        Collections.shuffle(sells, random);
        return sells;
    }

    // ofertas do mascate: algumas vendas sorteadas, duas compras, uma carroça do nível da cidade e às vezes a Maçã Doce
    static List<MerchantOffer> offers(VillageData.Village v, Random random) {
        List<MerchantOffer> sells = goods(random);
        List<MerchantOffer> out = new ArrayList<>(sells.subList(0, 6 + gateLevel(v)));
        int hall = Math.max(1, Math.min(4, Levels.of(v, Levels.HALL)));
        int cartLv = 1 + random.nextInt(hall);
        int[] cartPrice = {6, 14, 24, 40};
        out.add(sell(Registry.CARTS.get(cartLv - 1).get(), 1, cartPrice[cartLv - 1], 1));
        if (random.nextFloat() < 0.35F) {
            out.add(sell(Registry.LOVE_APPLE.get(), 1, 8, 1));
        }

        List<MerchantOffer> buys = new ArrayList<>(List.of(
            buy(Items.WHEAT, 20, 12), buy(Items.OAK_LOG, 16, 12), buy(Items.COBBLESTONE, 32, 12), buy(Items.RAW_IRON, 6, 8),
            buy(Items.POTATO, 20, 12), buy(Items.CARROT, 20, 12), buy(Items.SPRUCE_LOG, 16, 12), buy(Items.LEATHER, 6, 8)
        ));
        Collections.shuffle(buys, random);
        out.addAll(buys.subList(0, 2));
        return out;
    }
}
