package com.hooya.stabilizedturret.content.bearing.custom.client;

import com.mojang.blaze3d.vertex.DefaultVertexFormat;
import com.mojang.blaze3d.vertex.VertexFormat;
import net.minecraft.client.renderer.RenderType;

import java.util.OptionalDouble;

final class CustomBearingRenderTypes extends RenderType {
    static final RenderType OUTLINE = create(
            "create_fire_control_custom_bearing_outline",
            DefaultVertexFormat.POSITION_COLOR_NORMAL, VertexFormat.Mode.LINES,
            1536, false, false, CompositeState.builder()
                    .setShaderState(RENDERTYPE_LINES_SHADER)
                    .setLineState(new LineStateShard(OptionalDouble.of(2.0)))
                    .setDepthTestState(NO_DEPTH_TEST)
                    .setWriteMaskState(COLOR_WRITE)
                    .setCullState(NO_CULL)
                    .createCompositeState(false));

    private CustomBearingRenderTypes() {
        super("create_fire_control_custom_bearing_unused", DefaultVertexFormat.POSITION,
                VertexFormat.Mode.LINES, 256, false, false, () -> {}, () -> {});
    }
}
