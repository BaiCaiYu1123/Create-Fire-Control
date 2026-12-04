package com.hooya.stabilizedturret.client.armor;

import com.hooya.stabilizedturret.content.armor.ArmorGroupMenu;
import com.hooya.stabilizedturret.content.armor.EditableArmorMesh;
import com.hooya.stabilizedturret.copypoly.api.PolyShape;
import com.hooya.stabilizedturret.copypoly.geometry.ShapeBounds;
import net.minecraft.core.BlockPos;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.NbtAccounter;
import net.minecraft.nbt.NbtIo;
import net.minecraft.nbt.Tag;

import java.io.IOException;
import java.nio.file.FileAlreadyExistsException;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;
import java.util.regex.Pattern;

final class ArmorBlueprintFiles {
    static final int MAX_NAME = 64;
    private static final String FORMAT = "create_fire_control:armor_blueprint";
    private static final long MAX_FILE_SIZE = 4 * 1024L * 1024L;
    private static final Pattern RESERVED = Pattern.compile("(?i)(CON|PRN|AUX|NUL|COM[1-9¹²³]|LPT[1-9¹²³])([.].*)?");
    private static final String EXTENSION = ".nbt";

    private final Path root;

    ArmorBlueprintFiles(Path root) {
        this.root = root.toAbsolutePath().normalize();
    }

    Path folder() throws IOException {
        return Files.createDirectories(root);
    }

    private List<Path> legacyFolders() {
        return List.of(root.resolve("single"), root.resolve("multi"));
    }

    List<Path> list() throws IOException {
        var entries = new ArrayList<Path>();
        collect(folder(), entries);
        for (var legacy : legacyFolders()) {
            if (Files.isDirectory(legacy, LinkOption.NOFOLLOW_LINKS)) collect(legacy, entries);
        }
        entries.sort(Comparator.comparing(ArmorBlueprintFiles::name, String.CASE_INSENSITIVE_ORDER)
            .thenComparing(ArmorBlueprintFiles::name).thenComparing(root::relativize));
        return List.copyOf(entries);
    }

    private static void collect(Path directory, List<Path> entries) throws IOException {
        try (var paths = Files.list(directory)) {
            paths.filter(path -> Files.isRegularFile(path, LinkOption.NOFOLLOW_LINKS) && hasExtension(path))
                .forEach(entries::add);
        }
    }

    String displayPath(Path path) {
        return root.relativize(path).toString();
    }

    static String name(Path path) {
        String file = path.getFileName().toString();
        return file.substring(0, file.length() - EXTENSION.length());
    }

    private static boolean hasExtension(Path path) {
        String file = path.getFileName().toString();
        return file.length() > EXTENSION.length() && file.toLowerCase(Locale.ROOT).endsWith(EXTENSION);
    }

    Path save(String name, ArmorBlueprint blueprint) throws IOException {
        String safeName = name.strip();
        if (safeName.isEmpty() || safeName.length() > MAX_NAME || safeName.endsWith(".")
                || RESERVED.matcher(safeName).matches()
                || safeName.codePoints().anyMatch(c -> Character.isISOControl(c) || "<>:\"/\\|?*".indexOf(c) >= 0))
            throw new IllegalArgumentException("name");
        Path target = folder().resolve(safeName + EXTENSION);
        if (list().stream().anyMatch(path -> name(path).equalsIgnoreCase(safeName)))
            throw new FileAlreadyExistsException(target.toString());
        var data = encode(blueprint);
        Path temporary = Files.createTempFile(root, ".blueprint-", ".tmp");
        try {
            NbtIo.writeCompressed(data, temporary);
            return Files.move(temporary, target);
        } finally {
            Files.deleteIfExists(temporary);
        }
    }

    ArmorBlueprint read(Path path) throws IOException {
        var tag = readTag(path);
        try {
            return decode(tag);
        } catch (RuntimeException malformed) {
            throw new IllegalArgumentException("file", malformed);
        }
    }

    ArmorBlueprint.Kind readKind(Path path) throws IOException {
        var tag = readTag(path);
        return tag.contains("Mesh", Tag.TAG_COMPOUND) || !readBounds(tag).multiBlock()
            ? ArmorBlueprint.Kind.SINGLE : ArmorBlueprint.Kind.MULTI;
    }

    private CompoundTag readTag(Path path) throws IOException {
        path = path.toAbsolutePath().normalize();
        Path parent = path.getParent();
        if ((!root.equals(parent) && (!legacyFolders().contains(parent)
                || !Files.isDirectory(parent, LinkOption.NOFOLLOW_LINKS))) || !hasExtension(path)
                || !Files.isRegularFile(path, LinkOption.NOFOLLOW_LINKS) || Files.size(path) > MAX_FILE_SIZE)
            throw new IllegalArgumentException("file");
        CompoundTag tag;
        try {
            tag = NbtIo.readCompressed(path, NbtAccounter.create(MAX_FILE_SIZE));
        } catch (RuntimeException malformed) {
            throw new IllegalArgumentException("file", malformed);
        }
        if (!FORMAT.equals(tag.getString("Format")) || tag.getInt("Version") != 1)
            throw new IllegalArgumentException("file");
        return tag;
    }

    private static CompoundTag encode(ArmorBlueprint blueprint) {
        var tag = new CompoundTag();
        tag.putString("Format", FORMAT);
        tag.putInt("Version", 1);
        if (blueprint instanceof ArmorBlueprint.Shape shape) {
            var bounds = shape.bounds();
            tag.putIntArray("Bounds", new int[]{bounds.x(), bounds.y(), bounds.z()});
            tag.putLongArray("Cells", shape.cells().stream().mapToLong(BlockPos::asLong).toArray());
            tag.putIntArray("Shape", shape.document().packed());
        } else if (blueprint instanceof ArmorBlueprint.Mesh mesh) {
            tag.put("Mesh", mesh.document().save());
        }
        return tag;
    }

    private static ArmorBlueprint decode(CompoundTag tag) {
        if (tag.contains("Mesh", Tag.TAG_COMPOUND))
            return new ArmorBlueprint.Mesh(EditableArmorMesh.load(tag.getCompound("Mesh")));
        var bounds = readBounds(tag);
        long[] cells = tag.getLongArray("Cells");
        if (cells.length == 0 || cells.length > ArmorGroupMenu.MAX_BLOCKS)
            throw new IllegalArgumentException("file");
        var layout = new ArrayList<BlockPos>(cells.length);
        for (long cell : cells) layout.add(BlockPos.of(cell));
        return new ArmorBlueprint.Shape(PolyShape.fromPacked(tag.getIntArray("Shape"), bounds), layout);
    }

    private static ShapeBounds readBounds(CompoundTag tag) {
        int[] size = tag.getIntArray("Bounds");
        if (size.length != 3) throw new IllegalArgumentException("file");
        return new ShapeBounds(size[0], size[1], size[2]);
    }
}
