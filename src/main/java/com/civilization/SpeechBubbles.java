package com.civilization;

import com.mojang.blaze3d.vertex.PoseStack;
import com.mojang.blaze3d.vertex.VertexConsumer;
import com.mojang.math.Axis;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import net.minecraft.client.Camera;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.Font;
import net.minecraft.client.renderer.MultiBufferSource;
import net.minecraft.client.renderer.RenderType;
import net.minecraft.client.renderer.texture.OverlayTexture;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.util.FormattedCharSequence;
import net.minecraft.util.Mth;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.item.ItemDisplayContext;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.phys.Vec3;
import net.neoforged.neoforge.client.event.ClientPlayerNetworkEvent.LoggingOut;
import net.neoforged.neoforge.client.event.ClientTickEvent;
import net.neoforged.neoforge.client.event.RenderLevelStageEvent;
import net.neoforged.neoforge.common.NeoForge;
import org.joml.Matrix4f;

/**
 * Balões de fala no mundo, em cima da cabeça de quem fala (ver Speech). Ficam virados pra câmera, somem atrás de
 * paredes, crescem um pouco com a distância para dar para ler e mostram um de cada vez por morador.
 */
final class SpeechBubbles {
    private static final ResourceLocation ATLAS = ResourceLocation.fromNamespaceAndPath(Civilization.ID, "textures/gui/balao.png");
    // desenhos do balao.png, na ordem da folha (8 por linha, 16x16 cada)
    private static final List<String> ICONS = List.of(
        "heart", "broken", "note", "dots", "bang", "question", "zzz", "anger",
        "laugh", "smile", "sad", "sun", "rain", "moon", "sweat", "paw",
        "swords", "hug", "star", "check", "cross", "home", "ball", "cry"
    );
    private static final int COLUMNS = 8;
    private static final int ROWS = 3;
    private static final int LIGHT = 15728880;
    private static final int WIDTH = 132;
    private static final int LINE = 10;
    private static final int POP = 4;
    private static final int FADE = 5;
    // mais que isso ao mesmo tempo vira bagunça: ficam os mais perto
    private static final int MOST = 12;
    private static final int QUEUE = 2;
    private static final Map<Integer, ArrayDeque<Bubble>> BUBBLES = new HashMap<>();

    // um balão: as linhas já quebradas, os desenhos, a forma e quanto tempo fica
    private static final class Bubble {
        final List<FormattedCharSequence> lines;
        final List<String> icons;
        final int style;
        final int life;
        final int width;
        final int height;
        int age;

        Bubble(List<FormattedCharSequence> lines, List<String> icons, int style, int life, Font font) {
            this.lines = lines;
            this.icons = icons;
            this.style = style;
            this.life = life;
            int text = lines.stream().mapToInt(font::width).max().orElse(0);
            int drawn = icons.size() * 18 - (icons.isEmpty() ? 0 : 2);
            this.width = Math.max(14, drawn + text + (drawn > 0 && text > 0 ? 4 : 0));
            this.height = Math.max(icons.isEmpty() ? 0 : 16, lines.isEmpty() ? 0 : lines.size() * LINE - 1);
        }
    }

    private SpeechBubbles() {
    }

    static void init() {
        NeoForge.EVENT_BUS.addListener(ClientTickEvent.Post.class, e -> tick());
        NeoForge.EVENT_BUS.addListener(LoggingOut.class, e -> BUBBLES.clear());
        NeoForge.EVENT_BUS.addListener(RenderLevelStageEvent.class, e -> {
            if (e.getStage() == RenderLevelStageEvent.Stage.AFTER_PARTICLES) {
                render(e);
            }
        });
    }

    // true enquanto a entidade tem um balão na cabeça (o ícone de pedido dela espera)
    static boolean speaking(int entity) {
        return BUBBLES.containsKey(entity);
    }

    static void add(CompoundTag tag) {
        Minecraft mc = Minecraft.getInstance();
        if (mc.level == null || !RequestIconsHud.bubbles()) {
            return;
        }

        List<FormattedCharSequence> lines = List.of();
        int letters = 0;
        if (tag.contains("text")) {
            Component text = Lang.read(tag.getString("text"), mc.level.registryAccess());
            letters = text.getString().length();
            lines = mc.font.split(text, WIDTH);
        }

        List<String> icons = tag.getString("icons").isEmpty() ? List.of() : List.of(tag.getString("icons").split(" "));
        // quanto maior o texto, mais tempo para ler
        int life = tag.getInt("ticks") > 0 ? tag.getInt("ticks") : Mth.clamp(45 + letters * 5 / 4, 55, 190);
        Bubble bubble = new Bubble(lines, icons, tag.getByte("style"), life, mc.font);
        ArrayDeque<Bubble> queue = BUBBLES.computeIfAbsent(tag.getInt("entity"), k -> new ArrayDeque<>());
        while (queue.size() >= QUEUE) {
            queue.removeLast();
        }

        Bubble shown = queue.peekFirst();
        if (shown != null && shown.life - shown.age > 25) {
            // a fala nova não espera a antiga inteira
            queue.removeFirst();
            Bubble rest = new Bubble(shown.lines, shown.icons, shown.style, Math.min(shown.life, Math.max(shown.age + FADE, 30)), mc.font);
            rest.age = shown.age;
            queue.addFirst(rest);
        }

        queue.addLast(bubble);
    }

    private static void tick() {
        Minecraft mc = Minecraft.getInstance();
        if (mc.level == null || mc.isPaused() || BUBBLES.isEmpty()) {
            return;
        }

        BUBBLES.entrySet().removeIf(entry -> {
            ArrayDeque<Bubble> queue = entry.getValue();
            Bubble now = queue.peekFirst();
            if (now != null && ++now.age >= now.life) {
                queue.removeFirst();
            }

            return queue.isEmpty() || mc.level.getEntity(entry.getKey()) == null;
        });
    }

    private static void render(RenderLevelStageEvent event) {
        Minecraft mc = Minecraft.getInstance();
        if (BUBBLES.isEmpty() || mc.options.hideGui || mc.level == null) {
            return;
        }

        float partial = event.getPartialTick().getGameTimeDeltaPartialTick(false);
        Camera camera = event.getCamera();
        Vec3 eye = camera.getPosition();
        List<Map.Entry<Entity, Bubble>> visible = new ArrayList<>();
        BUBBLES.forEach((id, queue) -> {
            Entity e = mc.level.getEntity(id);
            if (e != null && !queue.isEmpty() && !e.isInvisible() && e.distanceToSqr(eye) <= Speech.RANGE * Speech.RANGE) {
                visible.add(Map.entry(e, queue.peekFirst()));
            }
        });
        visible.sort(Comparator.comparingDouble(v -> v.getKey().distanceToSqr(eye)));
        List<Map.Entry<Entity, Bubble>> shown = new ArrayList<>(visible.subList(0, Math.min(MOST, visible.size())));
        // os mais longe primeiro: o contorno é translúcido
        java.util.Collections.reverse(shown);
        MultiBufferSource.BufferSource buffers = mc.renderBuffers().bufferSource();
        PoseStack pose = new PoseStack();
        for (Map.Entry<Entity, Bubble> v : shown) {
            Entity e = v.getKey();
            Vec3 at = e.getPosition(partial).subtract(eye);
            boolean lying = e instanceof LivingEntity l && l.isSleeping();
            // acima do nome (que fica a 0,5 da cabeça)
            double up = (lying ? 0.6 : e.getBbHeight()) + (e.hasCustomName() ? 0.86 : 0.35);
            float dist = (float)at.length();
            pose.pushPose();
            pose.translate(at.x, at.y + up, at.z);
            pose.mulPose(camera.rotation());
            Bubble b = v.getValue();
            float pop = pop(b, partial);
            float size = 0.0215F * Mth.clamp(dist / 9.0F, 0.85F, 2.1F) * pop;
            if (b.style == Speech.Style.SHOUT.ordinal() && b.age < 14) {
                // o grito treme
                pose.mulPose(Axis.ZP.rotationDegrees(Mth.sin((b.age + partial) * 2.4F) * 3.0F));
            }

            pose.scale(size, -size, size);
            draw(pose, buffers, mc, b);
            pose.popPose();
        }

        buffers.endBatch();
    }

    // aparece crescendo (passa um pouco do tamanho e volta) e some encolhendo
    private static float pop(Bubble b, float partial) {
        float age = b.age + partial;
        if (age < POP) {
            float t = age / POP - 1.0F;
            return Math.max(0.05F, t * t * (2.7F * t + 1.7F) + 1.0F);
        }

        float left = b.life - age;
        return left < FADE ? Math.max(0.02F, left / FADE) : 1.0F;
    }

    // origem = ponta do rabinho, o balão sobe a partir dali (y negativo = pra cima)
    private static void draw(PoseStack pose, MultiBufferSource buffers, Minecraft mc, Bubble b) {
        boolean thought = b.style == Speech.Style.THOUGHT.ordinal();
        boolean shout = b.style == Speech.Style.SHOUT.ordinal();
        int edge = shout ? 0xFFB3261E : (thought ? 0xFF7C8AA5 : 0xFF2B2B33);
        int paper = shout ? 0xFFFFF1E0 : (thought ? 0xFFF1F5FF : 0xFFFFFFFF);
        int half = (b.width + 1) / 2 + 5;
        int bottom = -6;
        int top = bottom - b.height - 9;
        VertexConsumer fill = buffers.getBuffer(RenderType.textBackground());
        Matrix4f m = pose.last().pose();
        // contorno e papel com os cantos arredondados
        round(fill, m, -half - 1, top - 1, half + 1, bottom + 1, 0.0F, edge);
        round(fill, m, -half, top, half, bottom, 0.4F, paper);
        if (thought) {
            // bolinhas de pensamento
            rect(fill, m, -4, bottom + 2, 1, bottom + 5, 0.0F, edge);
            rect(fill, m, -3, bottom + 3, 0, bottom + 4, 0.4F, paper);
            rect(fill, m, 1, bottom + 5, 4, bottom + 7, 0.0F, edge);
        } else {
            for (int i = 0; i < 5; i++) {
                rect(fill, m, -4 + i, bottom + i, 5 - i, bottom + i + 1, 0.2F, edge);
                if (i < 4) {
                    rect(fill, m, -3 + i, bottom + i, 4 - i, bottom + i + 1, 0.6F, paper);
                }
            }
        }

        int x = -b.width / 2;
        int middle = (top + bottom) / 2;
        for (String icon : b.icons) {
            if (icon.startsWith("item:")) {
                item(pose, buffers, mc, icon.substring(5), x + 8, middle);
            } else {
                sprite(buffers, m, Math.max(0, ICONS.indexOf(icon)), x, middle - 8);
            }

            x += 18;
        }

        if (!b.icons.isEmpty() && !b.lines.isEmpty()) {
            x += 2;
        }

        int y = middle - (b.lines.size() * LINE - 2) / 2;
        Matrix4f words = new Matrix4f(m).translate(0.0F, 0.0F, 1.0F);
        for (FormattedCharSequence line : b.lines) {
            float lx = b.icons.isEmpty() ? -mc.font.width(line) / 2.0F : x;
            mc.font.drawInBatch(line, lx, y, 0xFF26262E, false, words, buffers, Font.DisplayMode.NORMAL, 0, LIGHT);
            y += LINE;
        }
    }

    private static void round(VertexConsumer fill, Matrix4f m, int x0, int y0, int x1, int y1, float z, int color) {
        rect(fill, m, x0 + 2, y0, x1 - 2, y0 + 1, z, color);
        rect(fill, m, x0 + 1, y0 + 1, x1 - 1, y0 + 2, z, color);
        rect(fill, m, x0, y0 + 2, x1, y1 - 2, z, color);
        rect(fill, m, x0 + 1, y1 - 2, x1 - 1, y1 - 1, z, color);
        rect(fill, m, x0 + 2, y1 - 1, x1 - 2, y1, z, color);
    }

    private static void rect(VertexConsumer fill, Matrix4f m, float x0, float y0, float x1, float y1, float z, int color) {
        fill.addVertex(m, x0, y0, z).setColor(color).setLight(LIGHT);
        fill.addVertex(m, x0, y1, z).setColor(color).setLight(LIGHT);
        fill.addVertex(m, x1, y1, z).setColor(color).setLight(LIGHT);
        fill.addVertex(m, x1, y0, z).setColor(color).setLight(LIGHT);
    }

    private static void sprite(MultiBufferSource buffers, Matrix4f m, int index, int x, int y) {
        float u0 = (index % COLUMNS) / (float)COLUMNS;
        float v0 = (index / COLUMNS) / (float)ROWS;
        float u1 = u0 + 1.0F / COLUMNS;
        float v1 = v0 + 1.0F / ROWS;
        VertexConsumer c = buffers.getBuffer(RenderType.text(ATLAS));
        c.addVertex(m, x, y, 1.0F).setColor(-1).setUv(u0, v0).setLight(LIGHT);
        c.addVertex(m, x, y + 16, 1.0F).setColor(-1).setUv(u0, v1).setLight(LIGHT);
        c.addVertex(m, x + 16, y + 16, 1.0F).setColor(-1).setUv(u1, v1).setLight(LIGHT);
        c.addVertex(m, x + 16, y, 1.0F).setColor(-1).setUv(u1, v0).setLight(LIGHT);
    }

    private static void item(PoseStack pose, MultiBufferSource buffers, Minecraft mc, String id, int cx, int cy) {
        ResourceLocation key = ResourceLocation.tryParse(id);
        ItemStack stack = key == null ? ItemStack.EMPTY : new ItemStack(BuiltInRegistries.ITEM.get(key));
        if (stack.isEmpty()) {
            stack = new ItemStack(Items.PAPER);
        }

        pose.pushPose();
        pose.translate(cx, cy, 1.5F);
        // achatado, pro bloco não sair da frente do balão
        pose.scale(16.0F, -16.0F, 1.0F);
        mc.getItemRenderer().renderStatic(stack, ItemDisplayContext.GUI, LIGHT, OverlayTexture.NO_OVERLAY, pose, buffers, mc.level, 0);
        pose.popPose();
    }
}
