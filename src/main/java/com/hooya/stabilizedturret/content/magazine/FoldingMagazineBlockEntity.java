package com.hooya.stabilizedturret.content.magazine;

import com.hooya.stabilizedturret.content.magazine.FoldingMagazineGeometry.Dimensions;
import com.hooya.stabilizedturret.registry.ModBlockEntities;
import com.simibubi.create.content.decoration.copycat.CopycatBlockEntity;
import net.minecraft.core.BlockPos;
import net.minecraft.core.HolderLookup;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.state.BlockState;

public final class FoldingMagazineBlockEntity extends CopycatBlockEntity {
    private static final int FRAMES_PER_TICK = 2;
    private Dimensions dimensions = FoldingMagazineGeometry.DEFAULT_DIMENSIONS;
    private int textureRotation;
    private int startFrame;
    private long startTick = Long.MIN_VALUE;
    private boolean launchHeld;

    public FoldingMagazineBlockEntity(BlockPos pos, BlockState state) {
        super(ModBlockEntities.FOLDING_MAGAZINE.get(), pos, state);
    }

    @Override
    public void onLoad() {
        super.onLoad();
        if (level instanceof ServerLevel server) server.scheduleTick(worldPosition, getBlockState().getBlock(), 1);
    }

    public Dimensions dimensions() { return dimensions; }
    public int textureRotation() { return textureRotation; }

    @Override
    public boolean cycleMaterial() {
        if (level != null && !level.isClientSide) {
            textureRotation = (textureRotation + 1) & 3;
            changed();
        }
        return true;
    }

    @Override
    public void setMaterial(BlockState material) {
        if (!getMaterial().is(material.getBlock())) textureRotation = 0;
        super.setMaterial(material);
    }

    void setDimensions(Dimensions dimensions) {
        if (this.dimensions.equals(dimensions)) return;
        this.dimensions = dimensions;
        changed();
    }

    public double frame(long time, float partialTick, boolean open) {
        int end = open ? FoldingMagazineGeometry.DURATION : 0;
        if (startTick == Long.MIN_VALUE) return end;
        double elapsed = Math.max(0, time - startTick + (double) partialTick) * FRAMES_PER_TICK;
        return open ? Math.min(end, startFrame + elapsed) : Math.max(end, startFrame - elapsed);
    }

    boolean launchHeld() { return launchHeld; }

    void holdForLaunch(boolean hold) {
        if (!(level instanceof ServerLevel server)) return;
        if (launchHeld != hold) {
            launchHeld = hold;
            setChanged();
        }
        BlockState state = getBlockState();
        boolean wasOpen = state.getValue(FoldingMagazineBlock.OPEN);
        if (wasOpen == hold) return;
        long now = server.getGameTime();
        int frame = (int) frame(now, 0, wasOpen);
        server.setBlock(worldPosition, state.setValue(FoldingMagazineBlock.OPEN, hold), Block.UPDATE_CLIENTS);
        begin(frame, now);
    }

    boolean isFullyOpen(long now) {
        return getBlockState().getValue(FoldingMagazineBlock.OPEN) && frame(now, 0, true) >= FoldingMagazineGeometry.DURATION;
    }

    void begin(int frame, long time) {
        startFrame = frame;
        startTick = time;
        changed();
    }

    void copyMotion(FoldingMagazineBlockEntity source) {
        if (dimensions.equals(source.dimensions) && startFrame == source.startFrame && startTick == source.startTick) return;
        dimensions = source.dimensions;
        startFrame = source.startFrame;
        startTick = source.startTick;
        changed();
    }

    private void changed() {
        setChanged();
        sendData();
    }

    @Override
    protected void write(CompoundTag tag, HolderLookup.Provider registries, boolean clientPacket) {
        super.write(tag, registries, clientPacket);
        tag.putInt("Width", dimensions.width());
        tag.putInt("FixedWidthTenths", dimensions.fixedTenths());
        tag.putInt("TextureRotation", textureRotation);
        if (launchHeld) tag.putBoolean("LaunchHeld", true);
        if (startTick != Long.MIN_VALUE) {
            tag.putInt("FoldFrame", startFrame);
            tag.putLong("FoldStart", startTick);
        }
    }

    @Override
    public void writeSafe(CompoundTag tag, HolderLookup.Provider registries) {
        super.writeSafe(tag, registries);
        tag.putInt("Width", dimensions.width());
        tag.putInt("FixedWidthTenths", dimensions.fixedTenths());
        tag.putInt("TextureRotation", textureRotation);
    }

    @Override
    protected void read(CompoundTag tag, HolderLookup.Provider registries, boolean clientPacket) {
        super.read(tag, registries, clientPacket);
        int width = tag.contains("Width") ? Math.clamp(tag.getInt("Width"), FoldingMagazineGeometry.MIN_WIDTH,
                FoldingMagazineGeometry.MAX_WIDTH) : FoldingMagazineGeometry.DEFAULT_WIDTH;
        dimensions = tag.contains("FixedWidthTenths") ? new Dimensions(width, tag.getInt("FixedWidthTenths")) : Dimensions.uniform(width);
        textureRotation = tag.getInt("TextureRotation") & 3;
        launchHeld = tag.getBoolean("LaunchHeld");
        startFrame = Math.clamp(tag.getInt("FoldFrame"), 0, FoldingMagazineGeometry.DURATION);
        startTick = tag.contains("FoldStart") ? tag.getLong("FoldStart") : Long.MIN_VALUE;
    }
}
