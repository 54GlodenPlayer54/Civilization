package com.civilization;

import java.util.List;
import java.util.Random;
import net.minecraft.ChatFormatting;
import net.minecraft.core.BlockPos;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.ListTag;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.sounds.SoundEvents;
import net.minecraft.sounds.SoundSource;
import net.minecraft.tags.ItemTags;
import net.minecraft.world.entity.player.Inventory;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;

/**
 * Estalagem: todo dia de jogo chegam candidatos (2 + nível da Estalagem) com os atributos à mostra. O jogador
 * contrata entregando o preço (comida, troncos, pedregulho e esmeraldas pros melhores). O carisma do
 * estalajadeiro baixa o preço. É o único jeito de ganhar moradores novos além dos filhos.
 */
final class Inn {
    static final String[] PRICE_KINDS = {"food", "logs", "cobblestone", "emerald"};

    private Inn() {
    }

    static boolean ready(MinecraftServer server, VillageData.Village village) {
        return village.works.containsKey(Job.ESTALAJADEIRO) && !VillageManager.waiting(server, village, Registry.WORK_BLOCKS.get(Job.ESTALAJADEIRO).get());
    }

    private static VillageData.Village village(ServerPlayer player, BlockPos pos) {
        VillageData.Village v = VillageData.get(player.server).near(player.serverLevel(), pos, 96);
        return v != null && pos.equals(v.works.get(Job.ESTALAJADEIRO)) ? v : null;
    }

    static int open(ServerPlayer player, BlockPos pos) {
        VillageData.Village v = village(player, pos);
        if (v == null) {
            return 0;
        }

        if (!ready(player.server, v)) {
            player.sendSystemMessage(Lang.tr("msg.inn_not_built").withStyle(ChatFormatting.GOLD));
            return 0;
        }

        refresh(player.serverLevel(), v);
        CompoundTag tag = new CompoundTag();
        tag.putLong("pos", pos.asLong());
        tag.putString("village", v.name);
        tag.putBoolean("owner", CityProtection.runs(player, v));
        tag.put("candidates", v.inn.getList("list", 10).copy());
        long day = player.serverLevel().getDayTime();
        tag.putLong("nextIn", 24000L - Math.floorMod(day, 24000L));
        tag.putInt("freeBeds", freeBeds(v));
        tag.putInt("discount", discount(v));
        int keeper = -1;
        for (int i = 0; i < v.residents.size(); i++) {
            if (v.residents.get(i).job == Job.ESTALAJADEIRO) {
                keeper = i;
            }
        }

        if (keeper >= 0) {
            tag.putString("keeper", v.residents.get(keeper).fullName());
        }

        tag.putBoolean("cobblemon", Compat.cobblemon());
        ScreenPayload.send(player, "inn", tag);
        return 1;
    }

    static int freeBeds(VillageData.Village v) {
        int beds = 0;
        for (VillageData.House h : v.houses) {
            if (h.built) {
                beds += h.beds;
            }
        }

        int housed = 0;
        for (VillageData.Resident r : v.residents) {
            if (r.home != null) {
                housed++;
            }
        }

        return Math.max(0, beds - housed);
    }

    // desconto do estalajadeiro: 2% por ponto de carisma acima de 10 (até 20%)
    private static int discount(VillageData.Village v) {
        for (VillageData.Resident r : v.residents) {
            if (r.job == Job.ESTALAJADEIRO) {
                return Math.max(0, Math.min(20, (r.attrs[Social.CHARISMA] - 10) * 2));
            }
        }

        return 0;
    }

    // sorteia os candidatos de novo quando muda o dia do jogo
    static void refresh(ServerLevel level, VillageData.Village v) {
        long day = level.getDayTime() / 24000L;
        int want = Math.min(5, 2 + Math.max(1, Levels.of(v, Job.ESTALAJADEIRO)));
        if (v.inn.contains("list") && v.inn.getLong("day") == day && v.inn.getInt("size") == want) {
            return;
        }

        Random random = new Random(level.getRandom().nextLong());
        ListTag list = new ListTag();
        int discount = discount(v);
        List<String> looks = new java.util.ArrayList<>();
        for (int i = 0; i < want; i++) {
            VillageData.Resident r = VillageManager.makeResident(random, v, random.nextBoolean());
            CompoundTag c = new CompoundTag();
            c.putString("first", r.first);
            c.putString("last", r.last);
            c.putString("name", r.fullName());
            c.putBoolean("female", r.female);
            looks.add(Looks.choose(v, r.first, r.female, looks));
            c.putString("skin", looks.get(i));
            c.putString("species", r.species == null ? "" : r.species);
            c.putString("speciesName", Compat.species(r.species));
            c.putIntArray("attrs", r.attrs);
            c.putString("personality", r.personality.name());
            int sum = 0;
            int high = 0;
            for (int a : r.attrs) {
                sum += a;
                if (a >= 15) {
                    high++;
                }
            }

            c.putInt("total", sum);
            float mult = (100 - discount) / 100.0F;
            int[] price = {
                Math.max(4, Math.round((6 + Math.max(0, sum - 63) / 3.0F) * mult)),
                Math.max(4, Math.round(8 * mult)),
                Math.max(4, Math.round((8 + Math.max(0, sum - 63) / 2.0F) * mult)),
                high
            };
            c.putIntArray("price", price);
            list.add(c);
        }

        v.inn.putLong("day", day);
        v.inn.putInt("size", want);
        v.inn.put("list", list);
        VillageData.get(level.getServer()).setDirty();
    }

    static boolean matches(int kind, ItemStack s) {
        return switch (kind) {
            case 0 -> Storage.food(s) > 0;
            case 1 -> s.is(ItemTags.LOGS);
            case 2 -> s.is(Items.COBBLESTONE) || s.is(Items.COBBLED_DEEPSLATE);
            default -> s.is(Items.EMERALD);
        };
    }

    static int count(Inventory inv, int kind) {
        int n = 0;
        for (int i = 0; i < inv.getContainerSize(); i++) {
            ItemStack s = inv.getItem(i);
            if (!s.isEmpty() && matches(kind, s)) {
                n += s.getCount();
            }
        }

        return n;
    }

    private static void take(Inventory inv, int kind, int amount) {
        for (int i = 0; i < inv.getContainerSize() && amount > 0; i++) {
            ItemStack s = inv.getItem(i);
            if (!s.isEmpty() && matches(kind, s)) {
                int n = Math.min(amount, s.getCount());
                s.shrink(n);
                amount -= n;
            }
        }

        inv.setChanged();
    }

    static int hire(ServerPlayer player, BlockPos pos, int index) {
        VillageData.Village v = village(player, pos);
        if (v == null || !ready(player.server, v)) {
            return 0;
        }

        if (!CityProtection.runs(player, v)) {
            player.sendSystemMessage(Lang.tr("msg.inn_owner").withStyle(ChatFormatting.RED));
            return 0;
        }

        ListTag list = v.inn.getList("list", 10);
        if (index < 0 || index >= list.size()) {
            return 0;
        }

        CompoundTag c = list.getCompound(index);
        int[] price = c.getIntArray("price");
        boolean free = player.isCreative();
        if (!free) {
            for (int k = 0; k < price.length; k++) {
                if (count(player.getInventory(), k) < price[k]) {
                    player.sendSystemMessage(Lang.tr("msg.inn_cant_pay").withStyle(ChatFormatting.RED));
                    open(player, pos);
                    return 0;
                }
            }

            for (int k = 0; k < price.length; k++) {
                take(player.getInventory(), k, price[k]);
            }
        }

        VillageData.Resident r = new VillageData.Resident();
        r.first = c.getString("first");
        r.last = c.getString("last");
        r.female = c.getBoolean("female");
        Looks.keep(v, r, c.getString("skin"));
        r.species = c.getString("species");
        int[] attrs = c.getIntArray("attrs");
        if (attrs.length == Social.ATTRS.length) {
            r.attrs = attrs;
        }

        r.personality = Personality.read(c.getString("personality"), r.id);
        list.remove(index);
        v.inn.put("list", list);
        VillageManager.join(player.server, v, r);
        player.sendSystemMessage(Lang.tr("msg.inn_hired", r.fullName()).withStyle(ChatFormatting.GREEN));
        player.playNotifySound(SoundEvents.EXPERIENCE_ORB_PICKUP, SoundSource.NEUTRAL, 1.0F, 1.0F);
        VillageManager.say(player, r, Lang.tr("say.inn_hello", v.name));
        open(player, pos);
        return 1;
    }
}
