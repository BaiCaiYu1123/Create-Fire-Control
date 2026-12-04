package com.hooya.stabilizedturret.content.bearing.custom;

import com.mojang.logging.LogUtils;
import dev.ryanhcode.sable.sublevel.storage.region.SubLevelStorageFile;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.IntArrayTag;
import net.minecraft.nbt.NbtAccounter;
import net.minecraft.nbt.NbtIo;
import net.minecraft.nbt.visitors.CollectFields;
import net.minecraft.nbt.visitors.FieldSelector;

import java.io.ByteArrayInputStream;
import java.io.DataInputStream;
import java.io.EOFException;
import java.io.IOException;
import java.io.InputStream;
import java.nio.ByteBuffer;
import java.nio.channels.FileChannel;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.util.UUID;

/** Old bearings saved a UUID without the occupied plot. Check disk before forgetting one. */
final class LegacyPhysicalAssembly {
    private static final int SECTOR_SIZE = 4096;
    private static final int RECORD_HEADER_SIZE = Integer.BYTES + 1;

    private LegacyPhysicalAssembly() {}

    static boolean isMissing(Path folder, UUID id) {
        try (var regions = Files.newDirectoryStream(folder, "*" + SubLevelStorageFile.FILE_EXTENSION)) {
            for (var path : regions) {
                if (contains(path, id)) return false;
            }
            return true;
        } catch (IOException | RuntimeException failure) {
            LogUtils.getLogger().debug("Could not verify the saved Sable assembly {}", id, failure);
            return false;
        }
    }

    private static boolean contains(Path path, UUID id) throws IOException {
        try (var file = FileChannel.open(path, StandardOpenOption.READ)) {
            var index = read(file, 0, SECTOR_SIZE).asIntBuffer();
            for (int slot = 0; index.hasRemaining(); slot++) {
                int span = index.get();
                if (span == 0) continue;
                long offset = (long) (span >>> 8) * SECTOR_SIZE;
                var header = read(file, offset, RECORD_HEADER_SIZE);
                int length = header.getInt() - 1;
                if ((header.get() & SubLevelStorageFile.EXTERNAL_MASK) != 0) {
                    String name = path.getFileName().toString();
                    String stem = name.substring(0, name.length() - SubLevelStorageFile.FILE_EXTENSION.length());
                    var external = path.resolveSibling(stem + ".s").resolve(slot + SubLevelStorageFile.SINGLE_FILE_EXTENSION);
                    try (var input = Files.newInputStream(external)) {
                        if (id.equals(readId(input))) return true;
                    }
                } else {
                    if (length <= 0 || length > (span & 255) * SECTOR_SIZE - RECORD_HEADER_SIZE) {
                        throw new IOException("Invalid Sable sub-level record length in " + path);
                    }
                    var record = read(file, offset + RECORD_HEADER_SIZE, length);
                    if (id.equals(readId(new ByteArrayInputStream(record.array())))) return true;
                }
            }
            return false;
        }
    }

    private static UUID readId(InputStream input) throws IOException {
        var fields = new CollectFields(new FieldSelector(IntArrayTag.TYPE, "uuid"));
        var limit = NbtAccounter.create(32 * 1024 * 1024);
        if (SubLevelStorageFile.COMPRESS_DATA) NbtIo.parseCompressed(input, fields, limit);
        else NbtIo.parse(new DataInputStream(input), fields, limit);
        if (fields.getResult() instanceof CompoundTag tag && tag.hasUUID("uuid")) return tag.getUUID("uuid");
        throw new IOException("Sable sub-level has no UUID");
    }

    private static ByteBuffer read(FileChannel file, long offset, int size) throws IOException {
        var bytes = ByteBuffer.allocate(size);
        while (bytes.hasRemaining()) {
            if (file.read(bytes, offset + bytes.position()) <= 0) throw new EOFException("Truncated Sable sub-level region");
        }
        return bytes.flip();
    }
}
