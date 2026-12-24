package com.civilization;

import java.io.IOException;
import java.io.InputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.TreeMap;
import java.util.stream.Stream;
import net.minecraft.core.BlockPos;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.NbtAccounter;
import net.minecraft.nbt.NbtIo;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.MinecraftServer;
import net.minecraft.world.level.block.Block;
import net.neoforged.fml.loading.FMLPaths;

final class Library {
    static final String LEGACY = "My Projects";
    private static final Comparator<Library.Ref> ORDER = Comparator.<Library.Ref, String>comparing(ref -> ref.project().toLowerCase(Locale.ROOT))
        .thenComparingInt(ref -> isHall(ref.name()) ? 0 : 1)
        .thenComparing(ref -> ref.name().toLowerCase(Locale.ROOT));
    private static final Map<Library.Ref, Category> CATEGORIES = new HashMap<>();
    private static final Map<Block, Boolean> HOUSES = new HashMap<>();
    private static int housesAt;

    private static boolean isHall(String text) {
        String toLowerCase = text.toLowerCase(Locale.ROOT);
        return toLowerCase.startsWith("sede")
            || toLowerCase.startsWith("prefeitura")
            || toLowerCase.startsWith("cityhall")
            || toLowerCase.startsWith("city hall")
            || toLowerCase.startsWith("town hall");
    }

    static Path folder() {
        return FMLPaths.CONFIGDIR.get().resolve("civilization").resolve("plantas");
    }

    static String clean(String text) {
        String strip = text.replaceAll("[\\p{Cntrl}<>:\"/\\\\|?*§]", " ").replaceAll("\\s+", " ").strip();
        if (strip.length() > 40) {
            strip = strip.substring(0, 40).strip();
        }

        while (strip.startsWith(".") || strip.endsWith(".")) {
            strip = (strip.startsWith(".") ? strip.substring(1) : strip.substring(0, strip.length() - 1)).strip();
        }

        if (strip.matches("(?i)(con|prn|aux|nul|com\\d|lpt\\d)(\\..*)?")) {
            strip = "_" + strip;
        }

        return strip;
    }

    // índice das plantas que vêm dentro do mod: lido uma vez por carga de recursos (era relido a cada chamada e travava o jogo)
    private static Object bundledFor;
    private static final Map<Library.Ref, ResourceLocation> BUNDLED = new HashMap<>();
    private static final HashSet<String> SUBSTITUTES = new HashSet<>();
    // NBT e planta já lidos, por origem; vale enquanto o arquivo não mudar (data de modificação)
    private static final Map<Library.Source, Object[]> TAGS = new HashMap<>();
    private static final Map<Library.Source, Object[]> PLANS = new HashMap<>();

    private static synchronized void indexBundled(MinecraftServer server) {
        Object resourceManager = server.getResourceManager();
        if (resourceManager == bundledFor) {
            return;
        }

        bundledFor = resourceManager;
        BUNDLED.clear();
        SUBSTITUTES.clear();
        TAGS.clear();
        PLANS.clear();
        server.getResourceManager()
            .listResources("plantas", id -> id.getNamespace().equals("civilization") && id.getPath().endsWith(".nbt"))
            .forEach((id, resource) -> {
                try {
                    try (InputStream open = resource.open()) {
                        CompoundTag readCompressed = NbtIo.readCompressed(open, NbtAccounter.unlimitedHeap());
                        // plantas embutidas antigas (antes de o mod virar Civilization) guardam os dados em "cobblelonies"
                        CompoundTag tag = readCompressed.contains("civilization") ? readCompressed.getCompound("civilization") : readCompressed.getCompound("cobblelonies");
                        String project = clean(tag.getString("projeto"));
                        String name = clean(tag.getString("nome"));
                        if (!project.isEmpty() && !name.isEmpty()) {
                            BUNDLED.put(new Library.Ref(project, name), id);
                            SUBSTITUTES.add(tag.getString("substitui").toLowerCase(Locale.ROOT));
                            TAGS.put(new Library.Source(null, id), new Object[]{-1L, readCompressed});
                        }
                    }
                } catch (RuntimeException | IOException exception) {
                    Civilization.LOG.warn("Bundled plan {} has a problem", id, exception);
                }
            });
    }

    private static TreeMap<Library.Ref, Library.Source> scan(MinecraftServer server) {
        indexBundled(server);
        TreeMap<Library.Ref, Library.Source> sourceByKey = new TreeMap<>(ORDER);
        HashSet<String> texts = SUBSTITUTES;
        BUNDLED.forEach((ref, id) -> sourceByKey.put(ref, new Library.Source(null, id)));
        if (!Files.isDirectory(folder())) {
            return sourceByKey;
        } else {
            for (Path path : list(folder())) {
                String project = path.getFileName().toString();
                if (Files.isDirectory(path)) {
                    for (Path otherPath : list(path)) {
                        String toString = otherPath.getFileName().toString();
                        if (toString.endsWith(".nbt")) {
                            sourceByKey.put(new Library.Ref(project, toString.substring(0, toString.length() - 4)), new Library.Source(otherPath, null));
                        }
                    }
                } else if (project.endsWith(".nbt")) {
                    String name = project.substring(0, project.length() - 4);
                    if (!texts.contains(name.toLowerCase(Locale.ROOT))) {
                        sourceByKey.put(new Library.Ref("My Projects", name), new Library.Source(path, null));
                    }
                }
            }

            return sourceByKey;
        }
    }

    private static List<Path> list(Path path) {
        try {
            List list;
            try (Stream stream = Files.list(path)) {
                list = stream.toList();
            }

            return list;
        } catch (IOException exception) {
            Civilization.LOG.warn("Could not list {}", path, exception);
            return List.of();
        }
    }

    static List<Library.Ref> all(MinecraftServer server) {
        return new ArrayList<>(scan(server).keySet());
    }

    static List<String> projects(List<Library.Ref> refs) {
        ArrayList<String> texts = new ArrayList<>();

        for (Library.Ref ref : refs) {
            if (texts.stream().noneMatch(ref.project()::equalsIgnoreCase)) {
                texts.add(ref.project());
            }
        }

        return texts;
    }

    private static long stamp(Library.Source source) {
        if (source.file() == null) {
            return -1L;
        }

        try {
            return Files.getLastModifiedTime(source.file()).toMillis();
        } catch (IOException exception) {
            return -2L;
        }
    }

    private static CompoundTag read(MinecraftServer server, Library.Ref ref) throws IOException {
        Library.Source source = scan(server).get(ref);
        return source == null ? null : read(server, source);
    }

    private static synchronized CompoundTag read(MinecraftServer server, Library.Source source) throws IOException {
        long time = stamp(source);
        Object[] values = TAGS.get(source);
        if (values != null && (Long)values[0] == time) {
            return (CompoundTag)values[1];
        }

        CompoundTag tag;
        try (InputStream inputStream = source.file() != null
                ? Files.newInputStream(source.file())
                : server.getResourceManager().getResourceOrThrow(source.resource()).open()) {
            tag = NbtIo.readCompressed(inputStream, NbtAccounter.unlimitedHeap());
        }

        TAGS.put(source, new Object[]{time, tag});
        return tag;
    }

    static Blueprint load(MinecraftServer server, Library.Ref ref) {
        try {
            Library.Source source = scan(server).get(ref);
            if (source == null) {
                return null;
            }

            long time = stamp(source);
            synchronized (Library.class) {
                Object[] values = PLANS.get(source);
                if (values != null && (Long)values[0] == time && ref.name().equals(((Blueprint)values[1]).name())) {
                    return (Blueprint)values[1];
                }
            }

            CompoundTag tag = read(server, source);
            if (tag == null) {
                return null;
            } else {
                Blueprint read = Blueprint.read(ref.name(), tag, server.registryAccess());
                Blueprint blueprint = !read.tooBig() && !read.pieces().isEmpty() ? read : null;
                if (blueprint != null) {
                    synchronized (Library.class) {
                        PLANS.put(source, new Object[]{time, blueprint});
                    }
                }

                return blueprint;
            }
        } catch (RuntimeException | IOException exception) {
            Civilization.LOG.warn("Plan {} has a problem", ref, exception);
            return null;
        }
    }

    static Category category(MinecraftServer server, Library.Ref ref) {
        touch(server);
        Category category = CATEGORIES.get(ref);
        if (category != null) {
            return category;
        } else {
            Category otherCategory = Category.OTHER;

            try {
                CompoundTag tag = read(server, ref);
                if (tag != null) {
                    Category byKey = Category.byKey(tag.getCompound("civilization").getString("categoria"));
                    if (byKey != null) {
                        otherCategory = byKey;
                    } else {
                        Blueprint read = Blueprint.read(ref.name(), tag, server.registryAccess());
                        ArrayList arrayList = new ArrayList();
                        read.pieces().forEach(piece -> arrayList.add(piece.state().getBlock()));
                        otherCategory = Category.guess(arrayList);
                    }
                }
            } catch (RuntimeException | IOException exception) {
                Civilization.LOG.warn("Plan {} has a problem", ref, exception);
            }

            CATEGORIES.put(ref, otherCategory);
            return otherCategory;
        }
    }

    static List<Library.Ref> withBlock(MinecraftServer server, Block block) {
        return all(server).stream().filter(ref -> {
            Blueprint blueprint = load(server, ref);
            return blueprint != null && blueprint.pieces().stream().anyMatch(piece -> piece.state().is(block));
        }).toList();
    }

    // planta de uma construção, com o id do bloco dela e o lugar dele na planta
    record Entry(Library.Ref ref, Blueprint plan, String key, BlockPos pivot) {
    }

    private static List<Library.Entry> index;
    private static MinecraftServer indexFor;
    private static int indexAt;

    // todas as plantas que têm bloco de construção; relido a cada 5 segundos, no máximo
    static List<Library.Entry> index(MinecraftServer server) {
        if (index == null || indexFor != server || server.getTickCount() - indexAt > 100) {
            List<Library.Entry> out = new ArrayList<>();
            for (Library.Ref ref : all(server)) {
                Blueprint plan = load(server, ref);
                BlockPos pivot = plan == null ? null : Footprints.pivot(plan, BlockPos.ZERO);
                if (pivot != null) {
                    out.add(new Library.Entry(ref, plan, Levels.target(plan), pivot));
                }
            }

            index = out;
            indexFor = server;
            indexAt = server.getTickCount();
        }

        return index;
    }

    private static void touch(MinecraftServer server) {
        if (server.getTickCount() - housesAt > 200 || server.getTickCount() < housesAt) {
            HOUSES.clear();
            CATEGORIES.clear();
            housesAt = server.getTickCount();
        }
    }

    static boolean hasHouse(MinecraftServer server, Block block) {
        touch(server);
        return HOUSES.computeIfAbsent(block, kind -> !withBlock(server, kind).isEmpty());
    }

    static void save(Library.Ref ref, Blueprint blueprint, Category category) throws IOException {
        HOUSES.clear();
        CATEGORIES.clear();
        index = null;
        Path path = folder().resolve(ref.project());
        Files.createDirectories(path);
        CompoundTag write = blueprint.write();
        CompoundTag tag = new CompoundTag();
        tag.putString("projeto", ref.project());
        tag.putString("nome", ref.name());
        tag.putString("categoria", category.key());
        tag.putInt("nivel", blueprint.level());
        write.put("civilization", tag);
        NbtIo.writeCompressed(write, path.resolve(ref.name() + ".nbt"));
    }

    // Apaga uma planta salva na pasta config. 0 = apagada, 1 = não existe, 2 = vem dentro do mod (não dá pra apagar)
    static int delete(MinecraftServer server, Library.Ref ref) throws IOException {
        Library.Source source = scan(server).get(ref);
        if (source == null) {
            return 1;
        } else if (source.file() == null) {
            return 2;
        }

        Files.deleteIfExists(source.file());
        HOUSES.clear();
        CATEGORIES.clear();
        index = null;
        Path path = source.file().getParent();
        if (path != null && !path.equals(folder()) && list(path).isEmpty()) {
            Files.deleteIfExists(path);
        }

        return 0;
    }

    record Ref(String project, String name) {
    }

    private record Source(Path file, ResourceLocation resource) {
    }
}
