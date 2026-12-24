package com.civilization;

import net.minecraft.core.RegistryAccess;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.ListTag;
import net.minecraft.network.chat.Component;
import net.minecraft.network.chat.contents.TranslatableContents;
import net.minecraft.world.entity.EquipmentSlot;
import net.minecraft.world.item.ArmorItem;
import net.minecraft.world.item.ArmorMaterials;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.item.TieredItem;
import net.minecraft.world.item.Tiers;

/**
 * Requisições do morador: o que ele precisa pra trabalhar (o mesmo que ele fala no chat) e o que
 * ele gostaria de ter (ferramenta melhor, casa, comida, armadura). Aparecem na aba Requisições.
 */
final class Requests {
    // quanto tempo um pedido dito no chat continua valendo sem ser repetido (90 s)
    private static final long KEEP = 20L * 90L;
    // avisos de quem trabalha se repetem a cada poucos segundos: somem logo depois de atendidos
    private static final long KEEP_WORK = 20L * 30L;
    // avisos dos construtores: repetidos só a cada minuto
    private static final java.util.Set<String> BUILDING = java.util.Set.of("say.need_tool", "say.out_of_material");

    record Note(Component text, long time) {
    }

    private Requests() {
    }

    private static String key(Component text) {
        return text.getContents() instanceof TranslatableContents t ? t.getKey() : text.getString();
    }

    // guarda o pedido que o morador acabou de fazer (chamado junto com o aviso no chat)
    static void note(VillageData.Resident res, Component text, long now) {
        res.notes.put(key(text), new Note(text, now));
    }

    private static Item icon(VillageData.Village village, VillageData.Resident res, String key) {
        String k = key.replace("civilization.", "");
        return switch (k) {
            case "say.need_seeds" -> Items.WHEAT_SEEDS;
            case "say.need_saplings" -> Items.OAK_SAPLING;
            case "say.need_cobble" -> Items.COBBLESTONE;
            case "say.need_better_pick" -> Items.IRON_PICKAXE;
            case "say.need_tool" -> Items.IRON_AXE;
            case "say.out_of_material" -> Items.CHEST;
            case "say.need_fuel" -> Items.COAL;
            case "say.no_work_zone" -> Registry.PROJECT.get();
            default -> Items.PAPER;
        };
    }

    private static Item toolIcon(Job job) {
        return switch (job) {
            case FAZENDEIRO -> Items.IRON_HOE;
            case LENHADOR -> Items.IRON_AXE;
            case MINERADOR -> Items.IRON_PICKAXE;
            case GUARDA -> Items.IRON_SWORD;
            default -> Items.IRON_PICKAXE;
        };
    }

    private static boolean weak(ItemStack tool) {
        return tool.getItem() instanceof TieredItem t && (t.getTier() == Tiers.WOOD || t.getTier() == Tiers.STONE || t.getTier() == Tiers.GOLD);
    }

    private static CompoundTag entry(Item icon, Component text, boolean urgent, RegistryAccess access) {
        CompoundTag tag = new CompoundTag();
        tag.putString("item", BuiltInRegistries.ITEM.getKey(icon).toString());
        tag.putString("text", Lang.json(text, access));
        tag.putBoolean("urgent", urgent);
        return tag;
    }

    // Um pedido do morador. key = o que falta (tool, food, seeds...), usada também pelos ícones (RequestIcons)
    record Need(String key, Item icon, Component text, boolean urgent) {
    }

    // avisos do chat que não precisam ser lembrados: list() confere na hora se ainda faltam
    private static final java.util.Set<String> LIVE = java.util.Set.of("say.need_job_tool", "say.too_hungry", "say.work_house_missing");

    // o que o morador pede agora: primeiro o que impede o trabalho, depois os desejos
    static java.util.List<Need> list(VillageData.Village village, int index, long now) {
        VillageData.Resident res = village.residents.get(index);
        java.util.List<Need> out = new java.util.ArrayList<>();
        if (res.job.tool != null && !res.has(s -> s.is(res.job.tool))) {
            out.add(new Need("tool", toolIcon(res.job), Lang.tr("say.need_job_tool", res.job.toolName()), true));
        }

        if (res.hunger <= 0) {
            out.add(new Need("food", Items.BREAD, Lang.tr("say.too_hungry"), true));
        }

        if (res.job != Job.NONE && !village.built.contains(res.job.blockId)) {
            out.add(new Need("place", Registry.WORK_BLOCKS.get(res.job).get().asItem(), Lang.tr("say.work_house_missing", res.job.place()), true));
        }

        // o trabalhador repete o aviso enquanto o item faltar; quando para de repetir, o pedido foi atendido
        res.notes.entrySet().removeIf(e -> now - e.getValue().time() > (BUILDING.contains(e.getKey().replace("civilization.", "")) ? KEEP : KEEP_WORK));
        for (var e : res.notes.entrySet()) {
            String k = e.getKey().replace("civilization.", "");
            if (!LIVE.contains(k)) {
                out.add(new Need(BUILDING.contains(k) ? "site" : k.replace("say.need_", "").replace("say.", ""), icon(village, res, e.getKey()), e.getValue().text(), true));
            }
        }

        // desejos: não impedem o trabalho, mas deixam o morador melhor
        if (res.job.tool != null) {
            ItemStack held = res.hand();
            if (held.is(res.job.tool) && weak(held)) {
                out.add(new Need("better_tool", toolIcon(res.job), Lang.tr("request.better_tool", res.job.toolName()), false));
            }
        }

        if (res.job == Job.LENHADOR && !res.has(ToolKind.SHEARS::matches)) {
            out.add(new Need("shears", Items.SHEARS, Lang.tr("request.shears"), false));
        }

        if (res.hunger > 0 && res.hunger <= 8) {
            out.add(new Need("food", Items.BREAD, Lang.tr("request.food", res.hunger), false));
        }

        if (res.home == null) {
            out.add(new Need("home", Items.RED_BED, Lang.tr("request.home"), false));
        }

        if (res.job == Job.GUARDA) {
            ItemStack chest = res.items.getItem(armorSlot(EquipmentSlot.CHEST));
            if (chest.isEmpty() || chest.getItem() instanceof ArmorItem a && a.getMaterial().is(ArmorMaterials.LEATHER)) {
                out.add(new Need("armor", Items.IRON_CHESTPLATE, Lang.tr("request.armor"), false));
            }
        }

        if (village.isBuilder(index) && !res.has(s -> s.is(net.minecraft.tags.ItemTags.PICKAXES) && !weak(s))) {
            out.add(new Need("builder_tools", Items.IRON_PICKAXE, Lang.tr("request.builder_tools"), false));
        }

        return out;
    }

    // lista pra tela do morador
    static ListTag tag(VillageData.Village village, int index, long now, RegistryAccess access) {
        ListTag out = new ListTag();
        for (Need need : list(village, index, now)) {
            out.add(entry(need.icon(), need.text(), need.urgent(), access));
        }

        return out;
    }

    // posição no inventário do morador onde fica a peça de armadura (igual ao VillageManager)
    private static int armorSlot(EquipmentSlot slot) {
        return VillageManager.equipmentSlot(slot);
    }
}
