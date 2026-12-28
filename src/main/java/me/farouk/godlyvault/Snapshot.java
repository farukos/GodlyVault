package me.farouk.godlyvault;

import org.bukkit.Bukkit;
import org.bukkit.World;
import org.bukkit.block.data.BlockData;

import java.io.*;
import java.nio.file.*;
import java.util.*;
import java.util.zip.GZIPInputStream;
import java.util.zip.GZIPOutputStream;

/** Palette-compressed copy of the block states in the arena box. Saved to disk BEFORE anything is changed. */
public final class Snapshot {
    public final String world;
    public final int ox, oy, oz;
    private final BlockData[] palette;
    private final int[] blocks;

    private Snapshot(String world, int ox, int oy, int oz, BlockData[] palette, int[] blocks) {
        this.world = world; this.ox = ox; this.oy = oy; this.oz = oz; this.palette = palette; this.blocks = blocks;
    }

    public static int volume() { return Layout.SIZE_X * Layout.SIZE_Y * Layout.SIZE_Z; }
    public static int dx(int i) { return i % Layout.SIZE_X; }
    public static int dz(int i) { return (i / Layout.SIZE_X) % Layout.SIZE_Z; }
    public static int dy(int i) { return i / (Layout.SIZE_X * Layout.SIZE_Z); }
    public BlockData at(int i) { return palette[blocks[i]]; }

    public static Snapshot capture(World w, int ox, int oy, int oz) {
        Map<String, Integer> index = new HashMap<>();
        List<BlockData> palette = new ArrayList<>();
        int[] blocks = new int[volume()];
        for (int i = 0; i < blocks.length; i++) {
            BlockData data = w.getBlockAt(ox + dx(i), oy + dy(i), oz + dz(i)).getBlockData();
            blocks[i] = index.computeIfAbsent(data.getAsString(), k -> { palette.add(data); return palette.size() - 1; });
        }
        return new Snapshot(w.getName(), ox, oy, oz, palette.toArray(BlockData[]::new), blocks);
    }

    public void save(File file) throws IOException {
        File tmp = new File(file.getPath() + ".tmp");
        try (DataOutputStream out = new DataOutputStream(new GZIPOutputStream(new FileOutputStream(tmp)))) {
            out.writeUTF(world);
            out.writeInt(ox); out.writeInt(oy); out.writeInt(oz);
            out.writeInt(palette.length);
            for (BlockData d : palette) out.writeUTF(d.getAsString());
            out.writeInt(blocks.length);
            for (int b : blocks) out.writeInt(b);
        }
        Files.move(tmp.toPath(), file.toPath(), StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
    }

    public static Snapshot load(File file) throws IOException {
        try (DataInputStream in = new DataInputStream(new GZIPInputStream(new FileInputStream(file)))) {
            String world = in.readUTF();
            int ox = in.readInt(), oy = in.readInt(), oz = in.readInt();
            BlockData[] palette = new BlockData[in.readInt()];
            for (int i = 0; i < palette.length; i++) palette[i] = Bukkit.createBlockData(in.readUTF());
            int length = in.readInt();
            if (length != volume()) throw new IOException("Snapshot size does not match this plugin version");
            int[] blocks = new int[length];
            for (int i = 0; i < length; i++) blocks[i] = in.readInt();
            return new Snapshot(world, ox, oy, oz, palette, blocks);
        }
    }
}
