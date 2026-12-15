// SPDX-License-Identifier: MIT
// Copyright (c) 2026 caca
// CopyPoly 1.9.1; see third_party/copypoly/LICENSE.

package com.hooya.stabilizedturret.copypoly.client;

import net.minecraft.core.BlockPos;
import net.minecraft.world.level.Level;
import net.neoforged.fml.ModList;
import org.joml.Matrix4d;

public final class EditorBlockTransform {
    private EditorBlockTransform() {}

    public static Matrix4d capture(Level level, BlockPos pos, float partialTick) {
        if (ModList.get().isLoaded("sable")) return SableEditorBlockTransform.capture(level,pos,partialTick);
        return new Matrix4d().translation(pos.getX(),pos.getY(),pos.getZ());
    }
}
