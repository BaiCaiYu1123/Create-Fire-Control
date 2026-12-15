package com.hooya.stabilizedturret.content.controller;

import com.hooya.stabilizedturret.network.CountermeasureSalvoPayload;
import io.netty.buffer.Unpooled;
import net.minecraft.core.RegistryAccess;
import net.minecraft.network.RegistryFriendlyByteBuf;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.phys.Vec3;

import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

public final class CountermeasureSalvoChecks {
    public static void main(String[] args) {
        var dimension = ResourceLocation.parse("minecraft:overworld");
        List<CountermeasureSalvoPayload.State> states = new ArrayList<>();
        List<UUID> removed = new ArrayList<>();
        for (int i = 0; i < CountermeasureSalvoPayload.MAX_ROUNDS; i++) {
            states.add(new CountermeasureSalvoPayload.State(new UUID(0, i),
                    new Vec3(-2000 + i, 300, i * 10), new Vec3(0.4, -0.2, 0.7), i % 2 == 0));
            removed.add(new UUID(1, i));
        }
        var original = new CountermeasureSalvoPayload(dimension, 200, states, removed);
        var buffer = new RegistryFriendlyByteBuf(Unpooled.buffer(), RegistryAccess.EMPTY);
        CountermeasureSalvoPayload.STREAM_CODEC.encode(buffer, original);
        require(buffer.readableBytes() < 16384, "192 rounds and removals exceeded 16 KiB");
        require(original.equals(CountermeasureSalvoPayload.STREAM_CODEC.decode(buffer)), "salvo round trip failed");
        require(buffer.readableBytes() == 0, "trailing bytes");
        buffer.release();
        buffer = new RegistryFriendlyByteBuf(Unpooled.buffer(), RegistryAccess.EMPTY);
        buffer.writeResourceLocation(dimension);
        buffer.writeLong(0);
        buffer.writeVarInt(Integer.MAX_VALUE);
        boolean rejected = false;
        try { CountermeasureSalvoPayload.STREAM_CODEC.decode(buffer); }
        catch (IllegalArgumentException expected) { rejected = true; }
        finally { buffer.release(); }
        require(rejected, "unbounded incoming list was accepted");
        Vec3 target = new Vec3(0, 0, 100);
        require(MianbaoCountermeasureManager.radarSpeedEligible(Vec3.ZERO, target, new Vec3(20, 0, 1.49)),
                "lateral motion masked a valid chaff release");
        require(!MianbaoCountermeasureManager.radarSpeedEligible(Vec3.ZERO, target, new Vec3(0, 0, 1.5)),
                "the 30 m/s boundary must be excluded");
        require(!MianbaoCountermeasureManager.radarSpeedEligible(Vec3.ZERO, target, new Vec3(0, 0, -1.51)),
                "the threshold must use the absolute radial speed");
        System.out.println("PASS: 192 mixed flare/chaff states and removals, bounded decoding, radar radial-speed threshold");
    }

    private static void require(boolean condition, String message) { if (!condition) throw new AssertionError(message); }
    private CountermeasureSalvoChecks() {}
}
