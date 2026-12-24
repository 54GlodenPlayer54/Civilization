package com.civilization;

import java.util.ArrayList;
import java.util.Collections;
import java.util.Random;
import net.minecraft.core.BlockPos;
import net.minecraft.server.level.ServerLevel;

final class Spots {
    private static final int[] HEIGHTS = new int[]{0, -1, 1, -2, 2, -3, 3, -4, 4, -5, 5};

    static boolean inside(ServerLevel level, VillageData.Village village, BlockPos pos) {
        for (BoxArea boxArea : village.buildings) {
            if (boxArea.contains(pos)) {
                return true;
            }
        }

        return ConstructionManager.INSTANCE.inSite(level.getServer(), village.id, pos);
    }

    private static boolean outdoors(ServerLevel level, VillageData.Village village, BlockPos pos) {
        return level.canSeeSky(pos) && !inside(level, village, pos);
    }

    static Pathfinder.Goal wayOut(final ServerLevel level, final VillageData.Village village, final BlockPos pos) {
        return new Pathfinder.Goal() {
            @Override
            public boolean reached(Pathfinder.Node node) {
                return Math.abs(node.x() - pos.getX()) + Math.abs(node.z() - pos.getZ()) >= 8
                    && Spots.outdoors(level, village, new BlockPos(node.x(), node.y(), node.z()));
            }

            @Override
            public double estimate(Pathfinder.Node node) {
                return 0.0;
            }
        };
    }

    // lugar coberto (sem céu em cima) perto da casa, para se abrigar à noite ou fugir de monstros
    static BlockPos indoor(ServerLevel level, VillageData.Village village, BlockPos home, Random random) {
        Pathfinder.Terrain terrain = Walking.terrain(level, null);
        ArrayList<int[]> offsets = new ArrayList<>();
        for (int dx = -6; dx <= 6; dx++) {
            for (int dz = -6; dz <= 6; dz++) {
                offsets.add(new int[]{dx, dz});
            }
        }

        Collections.shuffle(offsets, random);
        offsets.sort(java.util.Comparator.comparingInt(o -> Math.abs(o[0]) + Math.abs(o[1])));
        int tries = 0;
        for (int[] o : offsets) {
            for (int dy : HEIGHTS) {
                int x = home.getX() + o[0];
                int y = home.getY() + dy;
                int z = home.getZ() + o[1];
                if (Pathfinder.standable(terrain, x, y, z)) {
                    BlockPos p = new BlockPos(x, y, z);
                    if (!level.canSeeSky(p) && !p.equals(home)) {
                        Pathfinder.Result r = Pathfinder.find(terrain, new Pathfinder.Node(x, y, z), wayOut(level, village, p), 500);
                        if (r.reached() || !r.exhausted()) {
                            return p;
                        }
                    }
                    break;
                }
            }

            if (++tries > 120) {
                break;
            }
        }

        return find(level, village, home, 1, 6, random, true);
    }

    static BlockPos find(ServerLevel level, VillageData.Village village, BlockPos pos, int n, int count, Random random, boolean ok) {
        Pathfinder.Terrain terrain = Walking.terrain(level, null);
        ArrayList<int[]> numberses = new ArrayList<>();

        for (int i = -count; i <= count; i++) {
            for (int j = -count; j <= count; j++) {
                if (Math.max(Math.abs(i), Math.abs(j)) >= n) {
                    numberses.add(new int[]{i, j});
                }
            }
        }

        Collections.shuffle(numberses, random);

        for (int i = ok ? 1 : 0; i < 2; i++) {
            int index = 0;

            for (int[] numbers : numberses) {
                for (int total : HEIGHTS) {
                    int size = pos.getX() + numbers[0];
                    int start = pos.getY() + total;
                    int rest = pos.getZ() + numbers[1];
                    if (Pathfinder.standable(terrain, size, start, rest)) {
                        BlockPos spot = new BlockPos(size, start, rest);
                        if (i != 0 || outdoors(level, village, spot)) {
                            Pathfinder.Result find = Pathfinder.find(terrain, new Pathfinder.Node(size, start, rest), wayOut(level, village, spot), 500);
                            if (find.reached() || !find.exhausted()) {
                                return spot;
                            }
                            break;
                        }
                    }
                }

                if (++index > 120) {
                    break;
                }
            }
        }

        return null;
    }
}
