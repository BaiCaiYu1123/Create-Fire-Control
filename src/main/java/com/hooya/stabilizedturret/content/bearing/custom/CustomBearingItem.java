package com.hooya.stabilizedturret.content.bearing.custom;

import dev.ryanhcode.sable.Sable;
import net.minecraft.core.BlockPos;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.sounds.SoundSource;
import net.minecraft.world.InteractionResult;
import net.minecraft.world.item.BlockItem;
import net.minecraft.world.item.context.UseOnContext;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.SoundType;
import net.minecraft.world.level.gameevent.GameEvent;

public final class CustomBearingItem extends BlockItem {
    CustomBearingItem(CustomBearingBlock block, Properties properties) {
        super(block, properties);
    }

    @Override
    public InteractionResult useOn(UseOnContext context) {
        Level level = context.getLevel();
        var player = context.getPlayer();
        BlockPos support = context.getClickedPos();
        BlockPos cell = support.relative(context.getClickedFace());
        if (player == null || !player.mayBuild() || player.isSpectator() || level.getBlockState(support).isAir()
                || !Level.isInSpawnableBounds(cell) || level.isOutsideBuildHeight(cell)
                || !level.getWorldBorder().isWithinBounds(Sable.HELPER.projectOutOfSubLevel(level, cell.getCenter()))
                || CustomBearings.at(level, cell) != null) return InteractionResult.FAIL;
        if (level instanceof ServerLevel server) {
            if (!server.mayInteract(player, support) || !player.mayUseItemAt(cell, context.getClickedFace(), context.getItemInHand())
                    || !CustomBearings.attach(server, support, context.getClickedFace())) return InteractionResult.FAIL;
            if (!player.getAbilities().instabuild) context.getItemInHand().shrink(1);
            var soundPos = Sable.HELPER.projectOutOfSubLevel(level, cell.getCenter());
            server.playSound(null, soundPos.x, soundPos.y, soundPos.z,
                    SoundType.METAL.getPlaceSound(), SoundSource.BLOCKS, 1, .8f);
            server.gameEvent(player, GameEvent.BLOCK_PLACE, cell);
        }
        return InteractionResult.sidedSuccess(level.isClientSide);
    }
}
