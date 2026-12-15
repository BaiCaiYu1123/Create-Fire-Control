// SPDX-License-Identifier: MIT
// Copyright (c) 2026 caca
// Copyright (c) 2026 BaiCaiYu (Fire Control adaptation)
// Material projection adapted from CopyPoly's PolyModel; see third_party/copypoly/LICENSE.
package com.hooya.stabilizedturret.client.armor;

import com.hooya.stabilizedturret.copypoly.PolyItem;
import com.hooya.stabilizedturret.copypoly.api.FaceAppearance;
import com.hooya.stabilizedturret.copypoly.client.PolyModel;
import com.hooya.stabilizedturret.copypoly.geometry.Polyhedron;
import com.hooya.stabilizedturret.content.armor.ArmorDamage;
import com.hooya.stabilizedturret.content.armor.ArmorMesh;
import net.minecraft.client.resources.model.BakedModel;
import net.minecraft.core.component.DataComponents;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.component.CustomData;
import java.util.List;

/** Uses the block's material projection for a damaged inventory item. */
public final class PolyArmorModel extends PolyModel {
    private PolyArmorModel(BakedModel original, Polyhedron shape, ArmorMesh mesh,List<FaceAppearance.Surface> appearances) {
        super(original,shape,mesh,appearances);
    }

    public static BakedModel damagedItem(BakedModel original, ItemStack stack) {
        var damage = new ArmorDamage();
        damage.read(stack.getOrDefault(DataComponents.CUSTOM_DATA,CustomData.EMPTY).copyTag());
        if (!damage.damaged()) return null;
        var shape=PolyItem.readShape(stack);
        return new PolyArmorModel(original,shape,damage.mesh(shape),damage.renderAppearances(PolyItem.readDocument(stack)));
    }
}
