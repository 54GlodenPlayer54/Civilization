package com.civilization;

import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Random;
import net.minecraft.ChatFormatting;
import net.minecraft.core.BlockPos;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.Container;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.item.trading.ItemCost;
import net.minecraft.world.item.trading.MerchantOffer;
import net.minecraft.world.item.trading.MerchantOffers;

/**
 * Mercado: o feirante atende na barraca com a tela de troca do jogo. Vende o que sobra no armazém (as esmeraldas
 * vão para lá), compra colheita e material com as esmeraldas do armazém e tem algumas mercadorias de fora, que
 * mudam todo dia. Durante o dia ele também vende um pouco do que sobra para gente de passagem.
 */
final class Market {
    // o que o mercado vende e compra: quantos itens valem uma esmeralda
    private static final Map<Item, Integer> PRICES = new LinkedHashMap<>();

    static {
        Object[] table = {
            Items.WHEAT, 16, Items.CARROT, 16, Items.POTATO, 16, Items.BEETROOT, 14, Items.PUMPKIN, 6, Items.MELON_SLICE, 24,
            Items.BREAD, 6, Items.BAKED_POTATO, 12, Items.COOKED_BEEF, 4, Items.COOKED_PORKCHOP, 4, Items.COOKED_CHICKEN, 5, Items.APPLE, 8,
            Items.OAK_LOG, 16, Items.SPRUCE_LOG, 16, Items.BIRCH_LOG, 16, Items.ACACIA_LOG, 16, Items.DARK_OAK_LOG, 16, Items.JUNGLE_LOG, 16,
            Items.CHERRY_LOG, 12, Items.OAK_PLANKS, 48, Items.SPRUCE_PLANKS, 48, Items.COBBLESTONE, 48, Items.STONE, 32, Items.STONE_BRICKS, 32,
            Items.SAND, 32, Items.GLASS, 12, Items.BRICKS, 8, Items.COAL, 12, Items.CHARCOAL, 12, Items.RAW_IRON, 5, Items.IRON_INGOT, 4,
            Items.RAW_COPPER, 16, Items.COPPER_INGOT, 12, Items.GOLD_INGOT, 3, Items.LEATHER, 5, Items.WHITE_WOOL, 8, Items.STRING, 14,
            Items.OAK_SAPLING, 6, Items.SPRUCE_SAPLING, 6, Items.BIRCH_SAPLING, 6
        };
        for (int i = 0; i < table.length; i += 2) {
            PRICES.put((Item)table[i], (Integer)table[i + 1]);
        }
    }

    // quanto de cada coisa a vila guarda antes de vender (além do que as obras precisam)
    private static final int KEPT = 64;
    private static final int MAX_SELLS = 8;

    // uma barraca aberta: as ofertas e o que cada uma faz com o estoque
    record Stall(VillageData.Village village, MerchantOffers offers, List<Kind> kinds) {
    }

    // STOCK = sai do armazém; BUY = entra no armazém, pago por ele; OUTSIDE = mercadoria de fora
    enum Kind {
        STOCK, BUY, OUTSIDE
    }

    private Market() {
    }

    static boolean ready(MinecraftServer server, VillageData.Village village) {
        return Places.ready(village, Job.MERCADO) && keeper(village) != null;
    }

    static VillageData.Resident keeper(VillageData.Village village) {
        return village.residents.stream().filter(r -> r.job == Job.MERCADO).findFirst().orElse(null);
    }

    // abrir a barraca

    // clique no feirante: abre a troca (agachado abre a tela normal do morador, pra quem é da vila)
    static boolean interact(ServerPlayer player, VillageData.Village village, Entity target) {
        VillageData.Resident res = keeper(village);
        if (res == null || !target.getUUID().equals(res.entityId) || player.isShiftKeyDown() && CityProtection.belongs(player, village)
            || !Places.ready(village, Job.MERCADO)) {
            return false;
        }

        return open(player, village, res);
    }

    // clique no bloco do Mercado (visitante) ou botão da tela do local de trabalho
    static boolean visit(ServerPlayer player, BlockPos pos) {
        VillageData.Village village = VillageData.get(player.server).near(player.serverLevel(), pos, 96);
        if (village == null || !pos.equals(village.works.get(Job.MERCADO)) || !player.blockPosition().closerThan(pos, 24.0)) {
            return false;
        }

        // a tela da cidade de NPC é livre; na vila de um jogador vale a permissão Usar
        if (!village.auto && !CityProtection.can(player.server, player, village, CityProtection.USE)) {
            return false;
        }

        VillageData.Resident res = keeper(village);
        if (!Places.ready(village, Job.MERCADO) || res == null) {
            player.sendSystemMessage(Lang.tr("msg.market_no_keeper", village.name).withStyle(ChatFormatting.GRAY));
            return true;
        }

        if (!open(player, village, res)) {
            player.sendSystemMessage(Lang.tr("msg.market_closed", res.fullName()).withStyle(ChatFormatting.GRAY));
        }

        return true;
    }

    private static boolean open(ServerPlayer player, VillageData.Village village, VillageData.Resident res) {
        ServerLevel level = player.serverLevel();
        if (!(VillageManager.entity(level, res.entityId) instanceof ResidentEntity body) || !body.isAlive() || body.distanceToSqr(player) > 24.0 * 24.0
            || VillageLife.night(level) || Invasions.INSTANCE.active(village)) {
            return false;
        }

        if (Reputation.refuses(player, village, res)) {
            return true;
        }

        if (body.getTradingPlayer() != null && body.getTradingPlayer() != player && body.getTradingPlayer().containerMenu instanceof net.minecraft.world.inventory.MerchantMenu) {
            VillageManager.whisper(player, res, Lang.tr("say.market_busy"));
            return true;
        }

        Stall stall = stall(level, village, Reputation.bonus(player.server, village, player.getUUID()));
        if (stall.offers.isEmpty()) {
            VillageManager.whisper(player, res, Lang.tr("say.market_empty"));
            return true;
        }

        Life.talk(res, player);
        body.openStall(player, stall, Lang.tr("gui.market.title", village.name));
        return true;
    }

    // a tela fechou: o feirante volta ao trabalho
    static void closed(ResidentEntity body, Player player) {
        if (player instanceof ServerPlayer sp) {
            for (VillageData.Village v : VillageData.get(sp.server).villages) {
                VillageData.Resident res = keeper(v);
                if (res != null && body.getUUID().equals(res.entityId)) {
                    Life.endTalk(res, sp);
                }
            }
        }
    }

    // ofertas

    // quantas esmeraldas valem estes itens, pela tabela do mercado (armas e o que não está nela valem mais)
    static int worth(Item item, int count) {
        Integer n = PRICES.get(item);
        return n == null ? (item == Items.ARROW ? Math.round(count / 12.0F) : count * 3) : Math.round(count / (float)n);
    }

    static Map<Item, Integer> prices() {
        return Collections.unmodifiableMap(PRICES);
    }

    // quanto a vila pode vender deste item: o que passa da reserva e do que as obras precisam
    static int spare(List<Container> store, Map<Item, Integer> needs, VillageData.Village village, Item item) {
        ItemStack one = new ItemStack(item);
        int kept = Storage.food(one) > 0 ? Math.max(16, village.residents.size() * 6) : KEPT;
        return Storage.count(store, Storage.plain(item)) - needs.getOrDefault(item, 0) - kept;
    }

    // bônus = preço de amigo (ver Reputation.bonus)
    static Stall stall(ServerLevel level, VillageData.Village village, float bonus) {
        MerchantOffers offers = new MerchantOffers();
        List<Kind> kinds = new ArrayList<>();
        int lv = Math.max(1, Levels.of(village, Job.MERCADO));
        List<Container> store = VillageLife.warehouse(level.getServer(), level, village);
        Map<Item, Integer> needs = ConstructionManager.INSTANCE.needs(level.getServer(), village);

        // 1) o que sobra no armazém
        List<Item> stock = new ArrayList<>(PRICES.keySet());
        stock.removeIf(i -> spare(store, needs, village, i) < PRICES.get(i));
        stock.sort(java.util.Comparator.comparingInt((Item i) -> -spare(store, needs, village, i) / PRICES.get(i)));
        for (Item item : stock.subList(0, Math.min(stock.size(), Math.min(MAX_SELLS, 3 + lv)))) {
            int n = PRICES.get(item);
            offers.add(new MerchantOffer(new ItemCost(Items.EMERALD), new ItemStack(item, n), Math.min(8, spare(store, needs, village, item) / n), 0, 0.0F));
            kinds.add(Kind.STOCK);
        }

        // 2) mercadorias de fora, outras a cada dia
        outside(level, village, lv, offers, kinds);

        // 3) o que a vila compra, com as esmeraldas do armazém (nas cidades de NPC o clã paga)
        int purse = village.auto ? 8 * lv : Storage.count(store, Storage.plain(Items.EMERALD));
        if (purse > 0 && !store.isEmpty()) {
            List<Item> buys = new ArrayList<>(PRICES.keySet());
            buys.removeAll(stock);
            Map<Item, Integer> want = ConstructionManager.INSTANCE.demand(level.getServer(), village);
            // primeiro o que falta nas obras; o resto muda com o dia
            Collections.shuffle(buys, new Random(village.id.getMostSignificantBits() ^ level.getDayTime() / 24000L));
            buys.sort(java.util.Comparator.comparingInt((Item i) -> want.containsKey(i) ? 0 : 1));
            for (Item item : buys.subList(0, Math.min(buys.size(), 2 + lv))) {
                // paga um pouco menos do que cobra; a conta cabe em uma pilha
                int n = Math.min(64, Math.max(1, Math.round(PRICES.get(item) * 1.25F)));
                offers.add(new MerchantOffer(new ItemCost(item, n), new ItemStack(Items.EMERALD), Math.min(8, purse), 0, 0.0F));
                kinds.add(Kind.BUY);
            }
        }

        offers.replaceAll(o -> {
            MerchantOffer best = Merchants.better(o, bonus);
            // o que sai do armazém nao pode passar do que sobra nele
            int spare = kinds.get(offers.indexOf(o)) == Kind.STOCK ? spare(store, needs, village, o.getResult().getItem()) : Integer.MAX_VALUE;
            return best != o && spare / best.getResult().getCount() < o.getMaxUses() ? o : best;
        });
        return new Stall(village, offers, kinds);
    }

    // mercadorias trazidas de fora (as mesmas do mascate): 2 + nível por dia, com quantidade limitada
    private static void outside(ServerLevel level, VillageData.Village village, int lv, MerchantOffers offers, List<Kind> kinds) {
        long day = level.getDayTime() / 24000L;
        CompoundTag tag = village.market;
        if (!tag.contains("day") || tag.getLong("day") != day) {
            tag.putLong("day", day);
            tag.put("used", new CompoundTag());
            VillageData.get(level.getServer()).setDirty();
        }

        CompoundTag used = tag.getCompound("used");
        List<MerchantOffer> goods = Merchants.goods(new Random(village.id.getLeastSignificantBits() ^ day * 31L));
        for (MerchantOffer offer : goods.subList(0, Math.min(goods.size(), 2 + lv))) {
            int left = offer.getMaxUses() - used.getInt(id(offer.getResult().getItem()));
            if (left > 0) {
                offers.add(new MerchantOffer(offer.getItemCostA(), offer.getResult(), left, 0, 0.0F));
                kinds.add(Kind.OUTSIDE);
            }
        }
    }

    private static String id(Item item) {
        return BuiltInRegistries.ITEM.getKey(item).toString();
    }

    // uma troca feita: mexe no armazém ou conta a mercadoria de fora
    static void traded(ServerLevel level, Stall stall, MerchantOffer offer, Player buyer) {
        int i = stall.offers.indexOf(offer);
        if (i < 0) {
            return;
        }

        VillageData.Village village = stall.village;
        List<Container> store = VillageLife.warehouse(level.getServer(), level, village);
        ItemStack result = offer.getResult();
        ItemStack paid = offer.getBaseCostA();
        switch (stall.kinds.get(i)) {
            case STOCK -> {
                Storage.remove(store, Storage.plain(result.getItem()), result.getCount());
                Storage.insert(store, paid.copy());
            }
            case BUY -> {
                if (!village.auto) {
                    Storage.remove(store, Storage.plain(Items.EMERALD), result.getCount());
                }

                Storage.insert(store, paid.copy());
            }
            case OUTSIDE -> {
                CompoundTag used = village.market.getCompound("used");
                String key = id(result.getItem());
                used.putInt(key, used.getInt(key) + 1);
                village.market.put("used", used);
            }
        }

        VillageData.get(level.getServer()).setDirty();
        if (buyer != null) {
            Reputation.traded(buyer, village);
        }
    }

    // vendas do dia

    // zera as vendas quando o dia muda
    static void newDay(ServerLevel level, VillageData.Village village) {
        long day = level.getDayTime() / 24000L;
        CompoundTag tag = village.market;
        if (tag.getLong("soldDay") != day) {
            tag.putLong("soldDay", day);
            tag.putInt("sold", 0);
        }
    }

    // trabalho do feirante: vende para gente de passagem o que está sobrando de verdade, até 2 esmeraldas por nível ao dia
    static boolean sellSurplus(ServerLevel level, VillageData.Village village, List<Container> store) {
        if (store.isEmpty()) {
            return false;
        }

        newDay(level, village);
        CompoundTag tag = village.market;
        if (tag.getInt("sold") >= 2 * Math.max(1, Levels.of(village, Job.MERCADO))) {
            return false;
        }

        Map<Item, Integer> needs = ConstructionManager.INSTANCE.needs(level.getServer(), village);
        Item best = null;
        int most = 0;
        for (Map.Entry<Item, Integer> e : PRICES.entrySet()) {
            // só o que sobra bastante: o dobro da reserva
            int lots = (spare(store, needs, village, e.getKey()) - KEPT) / e.getValue();
            if (lots > most) {
                most = lots;
                best = e.getKey();
            }
        }

        if (best == null) {
            return false;
        }

        Storage.remove(store, Storage.plain(best), PRICES.get(best));
        ItemStack emerald = new ItemStack(Items.EMERALD);
        Storage.insert(store, emerald);
        tag.putInt("sold", tag.getInt("sold") + 1);
        return true;
    }
}
