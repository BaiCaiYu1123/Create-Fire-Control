package com.hooya.stabilizedturret.content.armor;

import com.hooya.stabilizedturret.copypoly.api.FaceAppearance;
import net.neoforged.neoforge.client.model.data.ModelProperty;
import java.util.List;

public interface PolyArmorAccess {
    ModelProperty<ArmorMesh> MESH = new ModelProperty<>();
    ModelProperty<List<FaceAppearance.Surface>> MESH_APPEARANCES = new ModelProperty<>();
    ArmorDamage fireControl$armorDamage();
    void fireControl$armorChanged();
    int fireControl$armorLevel();
    void fireControl$setArmorLevel(int level);
}
