package dev.banksmp.spawnbuilder;

import org.bukkit.Bukkit;
import org.bukkit.Location;
import org.bukkit.World;
import org.bukkit.block.Block;
import org.bukkit.block.data.BlockData;
import org.bukkit.command.Command;
import org.bukkit.command.CommandSender;
import org.bukkit.command.TabExecutor;
import org.bukkit.entity.Player;
import org.bukkit.plugin.java.JavaPlugin;
import org.bukkit.scheduler.BukkitRunnable;

import java.io.BufferedInputStream;
import java.io.DataInputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.IOException;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;
import java.util.zip.GZIPInputStream;

/**
 * SpawnBuilder: paste .schem files (the WorldEdit / Sponge format) without WorldEdit.
 * Put files in plugins/SpawnBuilder/schematics/
 */
public class SpawnBuilder extends JavaPlugin implements TabExecutor {

    // blocks placed per tick; keeps a free host from lagging out
    private static final int PER_TICK = 4000;
    private static final int MAX_BLOCKS = 3_000_000;

    private File schemDir;
    private final Map<UUID, List<Saved>> undo = new HashMap<>();
    private boolean busy = false;

    @Override
    public void onEnable() {
        schemDir = new File(getDataFolder(), "schematics");
        if (!schemDir.exists()) {
            schemDir.mkdirs();
        }
        getCommand("spawnbuild").setExecutor(this);
        getLogger().info("SpawnBuilder ready. Put .schem files in " + schemDir.getPath());
    }

    // ---------------------------------------------------------------- commands

    @Override
    public boolean onCommand(CommandSender sender, Command cmd, String label, String[] args) {
        if (!sender.hasPermission("spawnbuilder.admin")) {
            sender.sendMessage("You can't use this.");
            return true;
        }
        if (args.length == 0 || args[0].equalsIgnoreCase("help")) {
            help(sender);
            return true;
        }

        switch (args[0].toLowerCase(Locale.ROOT)) {
            case "list" -> list(sender);
            case "paste" -> paste(sender, args);
            case "undo" -> undo(sender);
            case "setspawn" -> setSpawn(sender);
            default -> help(sender);
        }
        return true;
    }

    private void help(CommandSender s) {
        s.sendMessage("SpawnBuilder commands:");
        s.sendMessage("/spawnbuild list - show schematics you uploaded");
        s.sendMessage("/spawnbuild paste <file> [spawn] [noair] [y-3] - paste it (centered on you, or on world spawn)");
        s.sendMessage("/spawnbuild undo - put back what your last paste replaced");
        s.sendMessage("/spawnbuild setspawn - set the world spawn where you stand");
        s.sendMessage("Upload .schem files to plugins/SpawnBuilder/schematics/");
    }

    private void list(CommandSender s) {
        List<String> names = schematicNames();
        if (names.isEmpty()) {
            s.sendMessage("No schematics yet. Upload .schem files to plugins/SpawnBuilder/schematics/");
            return;
        }
        s.sendMessage("Schematics (" + names.size() + "): " + String.join(", ", names));
    }

    private void setSpawn(CommandSender s) {
        if (!(s instanceof Player p)) {
            s.sendMessage("Only players can do that.");
            return;
        }
        Location l = p.getLocation();
        l.getWorld().setSpawnLocation(l);
        p.sendMessage("World spawn set to " + l.getBlockX() + " " + l.getBlockY() + " " + l.getBlockZ());
    }

    private void paste(CommandSender s, String[] args) {
        if (!(s instanceof Player p)) {
            s.sendMessage("Only players can paste (it uses your position).");
            return;
        }
        if (args.length < 2) {
            p.sendMessage("Usage: /spawnbuild paste <file> [spawn] [noair] [y-3]");
            return;
        }
        if (busy) {
            p.sendMessage("A paste is already running, wait for it to finish.");
            return;
        }

        String name = args[1];
        if (name.contains("/") || name.contains("\\") || name.contains("..")) {
            p.sendMessage("Bad file name.");
            return;
        }
        if (!name.toLowerCase(Locale.ROOT).endsWith(".schem")) {
            name = name + ".schem";
        }
        File file = new File(schemDir, name);
        if (!file.isFile()) {
            p.sendMessage("Can't find " + name + ". Use /spawnbuild list");
            return;
        }

        boolean atSpawn = false;
        boolean noAir = false;
        int dy = 0;
        for (int i = 2; i < args.length; i++) {
            String a = args[i].toLowerCase(Locale.ROOT);
            if (a.equals("spawn")) {
                atSpawn = true;
            } else if (a.equals("noair")) {
                noAir = true;
            } else if (a.matches("y-?\\d+")) {
                dy = Integer.parseInt(a.substring(1));
            }
        }

        final Schem schem;
        try {
            schem = Schem.load(file);
        } catch (Exception e) {
            p.sendMessage("Couldn't read that file: " + e.getMessage());
            getLogger().warning("Failed to load " + name + ": " + e);
            return;
        }

        long total = (long) schem.w * schem.h * schem.l;
        if (total > MAX_BLOCKS) {
            p.sendMessage("That schematic is too big (" + total + " blocks, limit " + MAX_BLOCKS + ").");
            return;
        }

        World world = p.getWorld();
        Location base = atSpawn ? world.getSpawnLocation() : p.getLocation();
        final int x0 = base.getBlockX() - schem.w / 2;
        final int z0 = base.getBlockZ() - schem.l / 2;
        final int y0 = base.getBlockY() + dy;

        p.sendMessage("Pasting " + name + " (" + schem.w + "x" + schem.h + "x" + schem.l + ")...");
        if (schem.missing > 0) {
            p.sendMessage(schem.missing + " block types aren't in 1.21.11 and will be skipped.");
        }

        busy = true;
        final boolean skipAir = noAir;
        final UUID id = p.getUniqueId();
        final List<Saved> saved = new ArrayList<>();
        final int total32 = (int) total;
        final int w = schem.w;
        final int l = schem.l;

        new BukkitRunnable() {
            int i = 0;

            @Override
            public void run() {
                try {
                    int end = Math.min(total32, i + PER_TICK);
                    for (; i < end; i++) {
                        BlockData data = schem.palette[schem.index[i]];
                        if (data == null) {
                            continue;
                        }
                        if (skipAir && data.getMaterial().isAir()) {
                            continue;
                        }
                        int x = i % w;
                        int z = (i / w) % l;
                        int y = i / (w * l);
                        int wy = y0 + y;
                        if (wy < world.getMinHeight() || wy >= world.getMaxHeight()) {
                            continue;
                        }
                        Block b = world.getBlockAt(x0 + x, wy, z0 + z);
                        BlockData old = b.getBlockData();
                        if (old.equals(data)) {
                            continue;
                        }
                        saved.add(new Saved(x0 + x, wy, z0 + z, old));
                        b.setBlockData(data, false);
                    }
                    if (i >= total32) {
                        finish(true);
                    }
                } catch (Exception e) {
                    getLogger().warning("Paste failed: " + e);
                    finish(false);
                }
            }

            private void finish(boolean ok) {
                cancel();
                busy = false;
                undo.put(id, saved);
                Player pl = Bukkit.getPlayer(id);
                if (pl != null) {
                    pl.sendMessage(ok ? "Done. Use /spawnbuild undo if it's in the wrong spot."
                            : "Paste stopped because of an error, check the console.");
                }
            }
        }.runTaskTimer(this, 1L, 1L);
    }

    private void undo(CommandSender s) {
        if (!(s instanceof Player p)) {
            s.sendMessage("Only players can undo.");
            return;
        }
        if (busy) {
            p.sendMessage("Wait for the current paste to finish first.");
            return;
        }
        List<Saved> saved = undo.remove(p.getUniqueId());
        if (saved == null || saved.isEmpty()) {
            p.sendMessage("Nothing to undo.");
            return;
        }
        World world = p.getWorld();
        busy = true;
        p.sendMessage("Undoing " + saved.size() + " blocks...");

        new BukkitRunnable() {
            int i = saved.size() - 1;

            @Override
            public void run() {
                int count = 0;
                while (i >= 0 && count < PER_TICK) {
                    Saved sv = saved.get(i--);
                    world.getBlockAt(sv.x, sv.y, sv.z).setBlockData(sv.data, false);
                    count++;
                }
                if (i < 0) {
                    cancel();
                    busy = false;
                    p.sendMessage("Undo done.");
                }
            }
        }.runTaskTimer(this, 1L, 1L);
    }

    @Override
    public List<String> onTabComplete(CommandSender sender, Command cmd, String label, String[] args) {
        List<String> out = new ArrayList<>();
        if (!sender.hasPermission("spawnbuilder.admin")) {
            return out;
        }
        if (args.length == 1) {
            for (String s : List.of("help", "list", "paste", "undo", "setspawn")) {
                if (s.startsWith(args[0].toLowerCase(Locale.ROOT))) {
                    out.add(s);
                }
            }
        } else if (args.length == 2 && args[0].equalsIgnoreCase("paste")) {
            for (String n : schematicNames()) {
                if (n.toLowerCase(Locale.ROOT).startsWith(args[1].toLowerCase(Locale.ROOT))) {
                    out.add(n);
                }
            }
        } else if (args.length >= 3 && args[0].equalsIgnoreCase("paste")) {
            for (String s : List.of("spawn", "noair")) {
                if (s.startsWith(args[args.length - 1].toLowerCase(Locale.ROOT))) {
                    out.add(s);
                }
            }
        }
        return out;
    }

    private List<String> schematicNames() {
        List<String> names = new ArrayList<>();
        File[] files = schemDir.listFiles();
        if (files != null) {
            for (File f : files) {
                if (f.isFile() && f.getName().toLowerCase(Locale.ROOT).endsWith(".schem")) {
                    names.add(f.getName());
                }
            }
        }
        java.util.Collections.sort(names);
        return names;
    }

    // ---------------------------------------------------------------- data

    private record Saved(int x, int y, int z, BlockData data) {
    }

    /** A loaded Sponge schematic (v2 or v3, which is what WorldEdit's .schem files are). */
    private static final class Schem {
        int w;
        int h;
        int l;
        int[] index;
        BlockData[] palette;
        int missing = 0;

        @SuppressWarnings("unchecked")
        static Schem load(File f) throws IOException {
            Map<String, Object> root;
            try (DataInputStream in = new DataInputStream(
                    new BufferedInputStream(new GZIPInputStream(new FileInputStream(f))))) {
                byte type = in.readByte();
                if (type != 10) {
                    throw new IOException("not a schematic file");
                }
                in.readUTF();
                root = readCompound(in);
            }

            Map<String, Object> sc = root.containsKey("Schematic") ? (Map<String, Object>) root.get("Schematic") : root;

            Map<String, Object> pal;
            byte[] data;
            if (sc.get("Blocks") instanceof Map) {
                Map<String, Object> blocks = (Map<String, Object>) sc.get("Blocks");
                pal = (Map<String, Object>) blocks.get("Palette");
                data = (byte[]) blocks.get("Data");
            } else {
                pal = (Map<String, Object>) sc.get("Palette");
                data = (byte[]) sc.get("BlockData");
            }
            if (pal == null || data == null || !(sc.get("Width") instanceof Number)) {
                throw new IOException("unsupported format (save it as a Sponge .schem)");
            }

            Schem s = new Schem();
            s.w = ((Number) sc.get("Width")).intValue() & 0xFFFF;
            s.h = ((Number) sc.get("Height")).intValue() & 0xFFFF;
            s.l = ((Number) sc.get("Length")).intValue() & 0xFFFF;

            long total = (long) s.w * s.h * s.l;
            if (total > MAX_BLOCKS) {
                // let the caller report the size
                s.index = new int[0];
                s.palette = new BlockData[0];
                return s;
            }

            int max = 0;
            for (Object v : pal.values()) {
                max = Math.max(max, ((Number) v).intValue());
            }
            s.palette = new BlockData[max + 1];
            for (Map.Entry<String, Object> e : pal.entrySet()) {
                try {
                    s.palette[((Number) e.getValue()).intValue()] = Bukkit.createBlockData(e.getKey());
                } catch (IllegalArgumentException ex) {
                    s.missing++;
                }
            }

            s.index = new int[(int) total];
            int pos = 0;
            for (int i = 0; i < s.index.length; i++) {
                int value = 0;
                int shift = 0;
                byte b;
                do {
                    if (pos >= data.length) {
                        throw new IOException("block data is cut off");
                    }
                    b = data[pos++];
                    value |= (b & 0x7F) << shift;
                    shift += 7;
                } while ((b & 0x80) != 0);
                if (value >= s.palette.length) {
                    throw new IOException("bad palette index");
                }
                s.index[i] = value;
            }
            return s;
        }

        // minimal NBT reader, just enough for schematics
        private static Map<String, Object> readCompound(DataInputStream in) throws IOException {
            Map<String, Object> m = new HashMap<>();
            while (true) {
                byte t = in.readByte();
                if (t == 0) {
                    break;
                }
                String name = in.readUTF();
                m.put(name, readTag(in, t));
            }
            return m;
        }

        private static Object readTag(DataInputStream in, byte type) throws IOException {
            switch (type) {
                case 1:
                    return in.readByte();
                case 2:
                    return in.readShort();
                case 3:
                    return in.readInt();
                case 4:
                    return in.readLong();
                case 5:
                    return in.readFloat();
                case 6:
                    return in.readDouble();
                case 7: {
                    int n = in.readInt();
                    byte[] b = new byte[n];
                    in.readFully(b);
                    return b;
                }
                case 8:
                    return in.readUTF();
                case 9: {
                    byte t = in.readByte();
                    int n = in.readInt();
                    List<Object> list = new ArrayList<>();
                    for (int i = 0; i < n; i++) {
                        list.add(readTag(in, t));
                    }
                    return list;
                }
                case 10:
                    return readCompound(in);
                case 11: {
                    int n = in.readInt();
                    int[] a = new int[n];
                    for (int i = 0; i < n; i++) {
                        a[i] = in.readInt();
                    }
                    return a;
                }
                case 12: {
                    int n = in.readInt();
                    long[] a = new long[n];
                    for (int i = 0; i < n; i++) {
                        a[i] = in.readLong();
                    }
                    return a;
                }
                default:
                    throw new IOException("unknown tag " + type);
            }
        }
    }
}
