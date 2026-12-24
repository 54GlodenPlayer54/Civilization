package com.civilization;

import com.mojang.blaze3d.systems.RenderSystem;
import com.mojang.blaze3d.vertex.BufferBuilder;
import com.mojang.blaze3d.vertex.ByteBufferBuilder;
import com.mojang.blaze3d.vertex.DefaultVertexFormat;
import com.mojang.blaze3d.vertex.MeshData;
import com.mojang.blaze3d.vertex.PoseStack;
import com.mojang.blaze3d.vertex.VertexBuffer;
import com.mojang.blaze3d.vertex.VertexFormat;
import org.joml.Matrix4f;
import com.mojang.blaze3d.vertex.VertexConsumer;
import net.minecraft.client.Minecraft;
import net.minecraft.client.renderer.LevelRenderer;
import net.minecraft.client.renderer.MultiBufferSource;
import net.minecraft.client.renderer.RenderType;
import net.minecraft.client.renderer.Sheets;
import net.minecraft.client.renderer.MultiBufferSource.BufferSource;
import net.minecraft.client.renderer.block.BlockRenderDispatcher;
import net.minecraft.client.renderer.texture.OverlayTexture;
import net.minecraft.core.BlockPos;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.RenderShape;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.phys.Vec3;
import net.neoforged.neoforge.client.event.RenderLevelStageEvent;
import net.neoforged.neoforge.client.event.ClientPlayerNetworkEvent.LoggingOut;
import net.neoforged.neoforge.client.event.RenderLevelStageEvent.Stage;
import net.neoforged.neoforge.client.model.data.ModelData;
import net.neoforged.neoforge.common.NeoForge;

final class ClientPreview {
    private static final int MAX_DRAWN = 8000;
    private static PreviewPayload current;
    // malha da prévia montada uma vez por planta (antes era refeita bloco a bloco a cada quadro e travava o jogo)
    private static PreviewPayload meshFor;
    private static VertexBuffer mesh;
    // blocos com modelo especial (baús, camas...) que continuam desenhados a cada quadro
    private static final java.util.List<int[]> special = new java.util.ArrayList<>();

    static void init() {
        NeoForge.EVENT_BUS.addListener(RenderLevelStageEvent.class, ClientPreview::render);
        NeoForge.EVENT_BUS.addListener(LoggingOut.class, loggingOut -> current = null);
    }

    static void set(PreviewPayload previewPayload) {
        current = previewPayload.sizeX() == 0 ? null : previewPayload;
    }

    static boolean active() {
        return current != null && current.index().length > 0;
    }

    private static void build(PreviewPayload previewPayload) {
        if (mesh != null) {
            mesh.close();
            mesh = null;
        }

        special.clear();
        meshFor = previewPayload;
        if (previewPayload == null) {
            return;
        }

        Minecraft minecraft = Minecraft.getInstance();
        BlockRenderDispatcher blockRenderer = minecraft.getBlockRenderer();
        ByteBufferBuilder byteBufferBuilder = new ByteBufferBuilder(1 << 20);
        try {
            BufferBuilder bufferBuilder = new BufferBuilder(byteBufferBuilder, VertexFormat.Mode.QUADS, DefaultVertexFormat.NEW_ENTITY);
            Faded faded = new Faded(bufferBuilder);
            MultiBufferSource buffers = renderType -> faded;
            PoseStack pose = new PoseStack();
            for (int i = 0; i < Math.min(previewPayload.index().length, MAX_DRAWN); i++) {
                int n = previewPayload.index()[i];
                BlockState state = Block.stateById(previewPayload.states()[i]);
                int count = n % previewPayload.sizeX();
                int index = n / previewPayload.sizeX() % previewPayload.sizeZ();
                int total = n / (previewPayload.sizeX() * previewPayload.sizeZ());
                if (state.getRenderShape() != RenderShape.MODEL) {
                    special.add(new int[]{count, total, index, previewPayload.states()[i]});
                    continue;
                }

                pose.pushPose();
                pose.translate(count + 0.01, total + 0.01, index + 0.01);
                pose.scale(0.98F, 0.98F, 0.98F);
                blockRenderer.renderSingleBlock(state, pose, buffers, 15728880, OverlayTexture.NO_OVERLAY, ModelData.EMPTY, null);
                pose.popPose();
            }

            MeshData meshData = bufferBuilder.build();
            if (meshData != null) {
                mesh = new VertexBuffer(VertexBuffer.Usage.STATIC);
                mesh.bind();
                mesh.upload(meshData);
                VertexBuffer.unbind();
            }
        } finally {
            byteBufferBuilder.close();
        }
    }

    private static void render(RenderLevelStageEvent event) {
        PreviewPayload previewPayload = current;
        if (event.getStage() != Stage.AFTER_TRANSLUCENT_BLOCKS) {
            return;
        }

        if (previewPayload != meshFor) {
            build(previewPayload);
        }

        if (previewPayload != null) {
            Minecraft minecraft = Minecraft.getInstance();
            Vec3 vec = event.getCamera().getPosition();
            PoseStack pose = event.getPoseStack();
            BufferSource bufferSource = minecraft.renderBuffers().bufferSource();
            BlockRenderDispatcher blockRenderer = minecraft.getBlockRenderer();
            BlockPos pos = previewPayload.origin();
            pose.pushPose();
            pose.translate(pos.getX() - vec.x, pos.getY() - vec.y, pos.getZ() - vec.z);
            if (mesh != null) {
                RenderType renderType = Sheets.translucentCullBlockSheet();
                renderType.setupRenderState();
                Matrix4f matrix4f = new Matrix4f(RenderSystem.getModelViewMatrix()).mul(pose.last().pose());
                mesh.bind();
                mesh.drawWithShader(matrix4f, RenderSystem.getProjectionMatrix(), RenderSystem.getShader());
                VertexBuffer.unbind();
                renderType.clearRenderState();
            }

            for (int[] numbers : special) {
                pose.pushPose();
                pose.translate(numbers[0] + 0.01, numbers[1] + 0.01, numbers[2] + 0.01);
                pose.scale(0.98F, 0.98F, 0.98F);
                blockRenderer.renderSingleBlock(Block.stateById(numbers[3]), pose, bufferSource, 15728880, OverlayTexture.NO_OVERLAY, ModelData.EMPTY, null);
                pose.popPose();
            }

            bufferSource.endBatch();
            LevelRenderer.renderLineBox(
                pose, bufferSource.getBuffer(RenderType.lines()), 0.0, 0.0, 0.0, previewPayload.sizeX(), previewPayload.sizeY(), previewPayload.sizeZ(), 0.3F, 0.8F, 1.0F, 1.0F
            );
            bufferSource.endBatch(RenderType.lines());
            pose.popPose();
        }
    }

    private record Faded(VertexConsumer to) implements VertexConsumer {
        @Override
        public VertexConsumer addVertex(float amount, float d, float f) {
            this.to.addVertex(amount, d, f);
            return this;
        }

        @Override
        public VertexConsumer setColor(int n, int count, int index, int total) {
            this.to.setColor(n, count, index, total * 140 / 255);
            return this;
        }

        @Override
        public VertexConsumer setUv(float amount, float d) {
            this.to.setUv(amount, d);
            return this;
        }

        @Override
        public VertexConsumer setUv1(int n, int count) {
            this.to.setUv1(n, count);
            return this;
        }

        @Override
        public VertexConsumer setUv2(int n, int count) {
            this.to.setUv2(n, count);
            return this;
        }

        @Override
        public VertexConsumer setNormal(float amount, float d, float f) {
            this.to.setNormal(amount, d, f);
            return this;
        }
    }
}
