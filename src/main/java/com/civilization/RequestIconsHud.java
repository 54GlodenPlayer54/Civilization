package com.civilization;

import com.mojang.blaze3d.systems.RenderSystem;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import net.minecraft.ChatFormatting;
import net.minecraft.Util;
import net.minecraft.client.DeltaTracker;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.gui.screens.ChatScreen;
import net.minecraft.core.BlockPos;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.ListTag;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.phys.Vec3;
import net.neoforged.bus.api.IEventBus;
import net.neoforged.neoforge.client.event.ClientPlayerNetworkEvent.LoggingOut;
import net.neoforged.neoforge.client.event.RegisterGuiLayersEvent;
import net.neoforged.neoforge.client.event.RenderLevelStageEvent;
import net.neoforged.neoforge.common.ModConfigSpec;
import net.neoforged.neoforge.common.NeoForge;
import org.joml.Matrix4f;
import org.joml.Vector4f;

/**
 * Desenha os ícones de pedido (RequestIcons): um balão com o item em cima de cada lugar, visível através das paredes.
 * Borda vermelha = trabalho parado, azul = espera uma decisão, dourada = desejo (só aparece de perto). Olhar para o
 * balão mostra o que falta, quem pede e como resolver.
 */
final class RequestIconsHud {
    static final int RED = 0xFFC83232;
    static final int BLUE = 0xFF2F7FD0;
    static final int GOLD = 0xFFD09A20;
    static final ModConfigSpec SPEC;
    // 0 = todos, 1 = só os urgentes, 2 = nenhum
    private static final ModConfigSpec.IntValue MODE;
    private static final ModConfigSpec.BooleanValue BUBBLES;
    private static final double FAR = 64.0;
    private static final double FAR_WISH = 24.0;
    private static final int MAX_LINES = 4;
    // tempo de cada item quando o lugar tem vários pedidos
    private static final long TURN_MS = 1800L;
    private static List<Place> places = List.of();
    // câmera do último quadro, para achar o ponto da tela de cada lugar
    private static final Matrix4f VIEW = new Matrix4f();
    private static Vec3 camera = Vec3.ZERO;

    static {
        ModConfigSpec.Builder builder = new ModConfigSpec.Builder();
        MODE = builder.comment("Request icons: 0 = all, 1 = urgent only, 2 = none").defineInRange("requestIcons", 0, 0, 2);
        BUBBLES = builder.comment("Speech bubbles over residents and their Pokemon").define("speechBubbles", true);
        SPEC = builder.build();
    }

    private record Entry(ItemStack item, Component label, Component who, String how, int kind) {
    }

    private record Place(BlockPos pos, int entity, List<Entry> entries) {
    }

    // balão na tela: centro, tamanho e o que mostra agora
    private record Bubble(float x, float y, float scale, double dist, List<Entry> entries) {
    }

    static void init(IEventBus bus) {
        bus.addListener(
            RegisterGuiLayersEvent.class,
            e -> e.registerBelowAll(ResourceLocation.fromNamespaceAndPath(Civilization.ID, "pedidos"), RequestIconsHud::render)
        );
        NeoForge.EVENT_BUS.addListener(RenderLevelStageEvent.class, e -> {
            if (e.getStage() == RenderLevelStageEvent.Stage.AFTER_PARTICLES) {
                VIEW.set(e.getProjectionMatrix()).mul(e.getModelViewMatrix());
                camera = e.getCamera().getPosition();
            }
        });
        NeoForge.EVENT_BUS.addListener(LoggingOut.class, e -> places = List.of());
    }

    static void set(CompoundTag tag) {
        Minecraft mc = Minecraft.getInstance();
        if (mc.level == null) {
            return;
        }

        var access = mc.level.registryAccess();
        List<Place> out = new ArrayList<>();
        ListTag list = tag.getList("places", 10);
        for (int i = 0; i < list.size(); i++) {
            CompoundTag p = list.getCompound(i);
            List<Entry> entries = new ArrayList<>();
            ListTag needs = p.getList("entries", 10);
            for (int j = 0; j < needs.size(); j++) {
                CompoundTag e = needs.getCompound(j);
                entries.add(new Entry(new ItemStack(BuiltInRegistries.ITEM.get(ResourceLocation.parse(e.getString("item")))),
                    Lang.read(e.getString("label"), access), Lang.read(e.getString("who"), access), e.getString("how"), e.getInt("kind")));
            }

            out.add(new Place(BlockPos.of(p.getLong("pos")), p.getInt("entity"), entries));
        }

        places = out;
    }

    static boolean bubbles() {
        return BUBBLES.get();
    }

    // tecla: todos, só os urgentes, nenhum
    static void toggle() {
        int mode = (MODE.get() + 1) % 3;
        MODE.set(mode);
        MODE.save();
        Minecraft.getInstance().player.displayClientMessage(Lang.tr("msg.icons_" + mode), true);
    }

    private static int color(int kind) {
        return kind == RequestIcons.URGENT ? RED : (kind == RequestIcons.DECISION ? BLUE : GOLD);
    }

    private static Bubble project(Place place, int mode, int width, int height, float partial) {
        Vec3 base = Vec3.atLowerCornerOf(place.pos()).add(0.5, 1.5, 0.5);
        if (place.entity() != 0) {
            Entity body = Minecraft.getInstance().level.getEntity(place.entity());
            if (body == null || SpeechBubbles.speaking(place.entity())) {
                // falando: o balão de fala fica no lugar do pedido
                return null;
            }

            // acima do nome de quem pede
            base = body.getPosition(partial).add(0.0, body.getBbHeight() + 0.8, 0.0);
        }

        double dist = camera.distanceTo(base);
        List<Entry> visible = place.entries().stream()
            .filter(e -> e.kind() == RequestIcons.URGENT || mode == 0 && (e.kind() == RequestIcons.DECISION || dist <= FAR_WISH)).toList();
        if (dist > FAR || visible.isEmpty()) {
            return null;
        }

        Vector4f v = new Vector4f((float)(base.x - camera.x), (float)(base.y + (place.entity() != 0 ? 0.0 : MayorIcon.above(place.pos(), dist)) - camera.y), (float)(base.z - camera.z), 1.0F);
        VIEW.transform(v);
        if (v.w <= 0.05F) {
            return null;
        }

        float x = (v.x / v.w + 1.0F) / 2.0F * width;
        float y = (1.0F - v.y / v.w) / 2.0F * height;
        float scale = (float)Math.max(0.6, Math.min(1.5, 10.0 / dist));
        return x < -20 || x > width + 20 || y < -20 || y > height + 40 ? null : new Bubble(x, y, scale, dist, visible);
    }

    private static void render(GuiGraphics g, DeltaTracker delta) {
        Minecraft mc = Minecraft.getInstance();
        int mode = MODE.get();
        if (places.isEmpty() || mode == 2 || mc.options.hideGui || mc.player == null || mc.screen != null && !(mc.screen instanceof ChatScreen)) {
            return;
        }

        List<Bubble> bubbles = new ArrayList<>();
        for (Place place : places) {
            Bubble b = project(place, mode, g.guiWidth(), g.guiHeight(), delta.getGameTimeDeltaPartialTick(true));
            if (b != null) {
                bubbles.add(b);
            }
        }

        // os mais longe primeiro, para os de perto ficarem na frente
        bubbles.sort(Comparator.comparingDouble(Bubble::dist).reversed());
        Bubble looked = null;
        float best = Float.MAX_VALUE;
        for (Bubble b : bubbles) {
            draw(g, b);
            float dx = b.x() - g.guiWidth() / 2.0F;
            float dy = b.y() - 14.0F * b.scale() - g.guiHeight() / 2.0F;
            float off = dx * dx + dy * dy;
            float reach = 16.0F * b.scale();
            if (off < reach * reach && off < best) {
                best = off;
                looked = b;
            }
        }

        if (looked != null) {
            g.renderComponentTooltip(mc.font, describe(looked), g.guiWidth() / 2 + 12, g.guiHeight() / 2 + 4);
            clearDepth(g);
        }
    }

    // balão de 22x22 com uma pontinha embaixo, apontando para o lugar
    private static void draw(GuiGraphics g, Bubble b) {
        List<Entry> entries = b.entries();
        // com algo urgente, só os urgentes se revezam
        List<Entry> top = entries.stream().filter(e -> e.kind() == RequestIcons.URGENT).toList();
        List<Entry> turn = top.isEmpty() ? entries : top;
        Entry now = turn.get((int)(Util.getMillis() / TURN_MS % turn.size()));
        int edge = color(now.kind());
        g.pose().pushPose();
        g.pose().translate(b.x(), b.y(), 0.0F);
        g.pose().scale(b.scale(), b.scale(), 1.0F);
        g.fill(-10, -26, 10, -4, edge);
        g.fill(-11, -25, 11, -5, edge);
        g.fill(-9, -24, 9, -6, 0xFFF4F4F4);
        g.fill(-3, -4, 3, -3, edge);
        g.fill(-2, -3, 2, -2, edge);
        g.fill(-1, -2, 1, -1, edge);
        g.renderItem(now.item(), -8, -23);
        if (entries.size() > 1) {
            String n = String.valueOf(entries.size());
            var font = Minecraft.getInstance().font;
            g.pose().translate(0.0F, 0.0F, 200.0F);
            g.fill(6, -29, 8 + font.width(n), -19, edge);
            g.drawString(font, n, 7, -28, 0xFFFFFF, false);
        }

        g.pose().popPose();
        clearDepth(g);
    }

    // os itens gravam profundidade; sem limpar, um balão cortaria o outro e o resto da tela
    private static void clearDepth(GuiGraphics g) {
        g.flush();
        RenderSystem.clear(256, Minecraft.ON_OSX);
    }

    private static List<Component> describe(Bubble b) {
        List<Component> lines = new ArrayList<>();
        List<Entry> entries = b.entries();
        for (int i = 0; i < Math.min(MAX_LINES, entries.size()); i++) {
            Entry e = entries.get(i);
            ChatFormatting color = e.kind() == RequestIcons.URGENT ? ChatFormatting.RED
                : (e.kind() == RequestIcons.DECISION ? ChatFormatting.AQUA : ChatFormatting.GOLD);
            lines.add(e.label().copy().withStyle(color));
            if (!e.who().getString().isEmpty()) {
                lines.add(Component.literal("  ").append(e.who()).withStyle(ChatFormatting.WHITE));
            }

            // a mesma explicação só uma vez, depois do último pedido do grupo
            if (i + 1 == Math.min(MAX_LINES, entries.size()) || !entries.get(i + 1).how().equals(e.how())) {
                lines.add(Component.literal("  ").append(Lang.tr("need.how." + e.how())).withStyle(ChatFormatting.GRAY));
            }
        }

        if (entries.size() > MAX_LINES) {
            lines.add(Lang.tr("need.more", entries.size() - MAX_LINES).withStyle(ChatFormatting.GRAY));
        }

        return lines;
    }
}
