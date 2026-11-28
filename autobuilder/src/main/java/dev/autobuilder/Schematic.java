package dev.autobuilder;

import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.ListTag;
import net.minecraft.nbt.NbtAccounter;
import net.minecraft.nbt.NbtIo;
import net.minecraft.world.level.block.Block;

import java.io.IOException;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.HashMap;
import java.util.Map;

/** A list of (relative position, block). Supports Litematica (.litematic) and Sponge (.schem v2/v3). */
public final class Schematic {
    public record Entry(int x, int y, int z, Block block) {}

    public final String name;
    public final List<Entry> blocks = new ArrayList<>();
    public int sizeX, sizeY, sizeZ;

    private Schematic(String name) {
        this.name = name;
    }

    public static Schematic load(Path path) throws IOException {
        String file = path.getFileName().toString();
        String lower = file.toLowerCase(Locale.ROOT);
        CompoundTag root = NbtIo.readCompressed(path, NbtAccounter.unlimitedHeap());
        Schematic s = new Schematic(file);
        if (lower.endsWith(".litematic")) s.readLitematic(root);
        else if (lower.endsWith(".schem")) s.readSponge(root);
        else throw new IOException("Unsupported file type (use .litematic or .schem)");
        s.normalize();
        return s;
    }

    // ------------------------------------------------------------------ helpers

    private static Map<String, Block> byName;

    private static Block blockFromName(String name) {
        int bracket = name.indexOf('[');
        if (bracket >= 0) name = name.substring(0, bracket);
        if (byName == null) { // built from the registry so we don't depend on Identifier/ResourceLocation
            byName = new HashMap<>();
            for (Block b : BuiltInRegistries.BLOCK) byName.put(BuiltInRegistries.BLOCK.getKey(b).toString(), b);
        }
        if (!name.contains(":")) name = "minecraft:" + name;
        return byName.get(name);
    }

    /** Shift everything so the minimum corner is (0,0,0) and compute the size. */
    private void normalize() {
        if (blocks.isEmpty()) return;
        int minX = Integer.MAX_VALUE, minY = Integer.MAX_VALUE, minZ = Integer.MAX_VALUE;
        int maxX = Integer.MIN_VALUE, maxY = Integer.MIN_VALUE, maxZ = Integer.MIN_VALUE;
        for (Entry e : blocks) {
            minX = Math.min(minX, e.x); minY = Math.min(minY, e.y); minZ = Math.min(minZ, e.z);
            maxX = Math.max(maxX, e.x); maxY = Math.max(maxY, e.y); maxZ = Math.max(maxZ, e.z);
        }
        List<Entry> shifted = new ArrayList<>(blocks.size());
        for (Entry e : blocks) shifted.add(new Entry(e.x - minX, e.y - minY, e.z - minZ, e.block));
        blocks.clear();
        blocks.addAll(shifted);
        sizeX = maxX - minX + 1;
        sizeY = maxY - minY + 1;
        sizeZ = maxZ - minZ + 1;
    }

    // ------------------------------------------------------------------ Litematica

    private void readLitematic(CompoundTag root) throws IOException {
        CompoundTag regions = root.getCompoundOrEmpty("Regions");
        if (regions.isEmpty()) throw new IOException("No regions in litematic");
        for (String key : regions.keySet()) {
            CompoundTag r = regions.getCompoundOrEmpty(key);
            CompoundTag pos = r.getCompoundOrEmpty("Position");
            CompoundTag size = r.getCompoundOrEmpty("Size");
            int px = pos.getIntOr("x", 0), py = pos.getIntOr("y", 0), pz = pos.getIntOr("z", 0);
            int sx = size.getIntOr("x", 0), sy = size.getIntOr("y", 0), sz = size.getIntOr("z", 0);
            int ax = Math.abs(sx), ay = Math.abs(sy), az = Math.abs(sz);
            // a negative size means the region extends in the negative direction from Position
            int ox = px + (sx < 0 ? sx + 1 : 0);
            int oy = py + (sy < 0 ? sy + 1 : 0);
            int oz = pz + (sz < 0 ? sz + 1 : 0);

            ListTag paletteTag = r.getListOrEmpty("BlockStatePalette");
            Block[] palette = new Block[paletteTag.size()];
            for (int i = 0; i < palette.length; i++) {
                Block b = blockFromName(paletteTag.getCompoundOrEmpty(i).getStringOr("Name", ""));
                palette[i] = (b == null || b.defaultBlockState().isAir()) ? null : b;
            }
            long[] data = r.getLongArray("BlockStates").orElse(new long[0]);
            int bits = Math.max(2, 32 - Integer.numberOfLeadingZeros(Math.max(1, palette.length - 1)));
            long mask = (1L << bits) - 1L;

            for (int y = 0; y < ay; y++) {
                for (int z = 0; z < az; z++) {
                    for (int x = 0; x < ax; x++) {
                        long index = ((long) y * az + z) * ax + x;
                        long bitIndex = index * bits;
                        int start = (int) (bitIndex >>> 6);
                        int off = (int) (bitIndex & 63L);
                        if (start >= data.length) continue;
                        long v;
                        if (off + bits <= 64) {
                            v = (data[start] >>> off) & mask;
                        } else {
                            long hi = start + 1 < data.length ? data[start + 1] : 0L;
                            v = ((data[start] >>> off) | (hi << (64 - off))) & mask;
                        }
                        if (v < 0 || v >= palette.length) continue;
                        Block b = palette[(int) v];
                        if (b != null) blocks.add(new Entry(ox + x, oy + y, oz + z, b));
                    }
                }
            }
        }
    }

    // ------------------------------------------------------------------ Sponge .schem

    private void readSponge(CompoundTag root) throws IOException {
        CompoundTag s = root.contains("Schematic") ? root.getCompoundOrEmpty("Schematic") : root;
        int w = s.getShortOr("Width", (short) 0) & 0xFFFF;
        int h = s.getShortOr("Height", (short) 0) & 0xFFFF;
        int l = s.getShortOr("Length", (short) 0) & 0xFFFF;

        CompoundTag paletteTag;
        byte[] data;
        if (s.contains("Blocks")) { // v3
            CompoundTag b = s.getCompoundOrEmpty("Blocks");
            paletteTag = b.getCompoundOrEmpty("Palette");
            data = b.getByteArray("Data").orElse(new byte[0]);
        } else { // v2
            paletteTag = s.getCompoundOrEmpty("Palette");
            data = s.getByteArray("BlockData").orElse(new byte[0]);
        }
        if (paletteTag.isEmpty() || data.length == 0) throw new IOException("Empty schematic");

        int max = 0;
        for (String k : paletteTag.keySet()) max = Math.max(max, paletteTag.getIntOr(k, 0));
        Block[] palette = new Block[max + 1];
        for (String k : paletteTag.keySet()) {
            Block b = blockFromName(k);
            palette[paletteTag.getIntOr(k, 0)] = (b == null || b.defaultBlockState().isAir()) ? null : b;
        }

        int p = 0;
        for (int i = 0; i < w * h * l && p < data.length; i++) {
            int value = 0, shift = 0;
            while (p < data.length) { // varint
                int by = data[p++];
                value |= (by & 0x7F) << shift;
                if ((by & 0x80) == 0) break;
                shift += 7;
            }
            if (value < 0 || value >= palette.length || palette[value] == null) continue;
            int x = i % w;
            int z = (i / w) % l;
            int y = i / (w * l);
            blocks.add(new Entry(x, y, z, palette[value]));
        }
    }
}
