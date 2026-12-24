package com.civilization;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Random;
import java.util.Set;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.tags.BlockTags;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.LanternBlock;
import net.minecraft.world.level.block.LeavesBlock;
import net.minecraft.world.level.block.Rotation;
import net.minecraft.world.level.block.StairBlock;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.levelgen.Heightmap;

/**
 * O acabamento de uma cidade de NPC nova (0.47.0), feito uma vez, quando ela é fundada: tira as árvores do caminho, nivela
 * o terreno em volta das construções, faz as ruas e a praça do traçado (CityLayout) com a mistura de materiais do bioma,
 * põe degraus, pontes e postes de luz, e preenche os espaços vazios com enfeites (data/civilization/decoracao).
 *
 * Só mexe em chão natural: casa de vila antiga, plantação e coisas feitas por jogadores ficam como estão. Os enfeites não
 * seguram o lugar: quando a cidade precisa do terreno para uma construção, eles saem (clear).
 */
final class CityStreets {
    // metade da largura das ruas
    static final int HALF = 2;
    // até onde o terreno em volta das construções e das ruas é acertado
    private static final int GRADE = 6;
    // maior corte ou aterro que uma rua faz; mais que isso ela termina ali
    private static final int DIG = 6;
    private static final int FLAGS = 2 | 16;
    private static final List<String> DECOR = List.of("horta", "canteiro", "poco", "arvore", "carroca", "lenha", "pergola", "lago", "feno", "fogueira",
        "pomar", "varal", "colmeias", "barraca", "estatua");

    private final ServerLevel level;
    private final VillageData.Village village;
    private final CityLayout.Grid grid;
    private final Random random;
    private final String style;
    // terrenos das construções e dos enfeites, com a altura do chão deles
    private final List<Lot> lots = new ArrayList<>();
    // altura do chão de cada coluna (MIN = não mexer)
    private final Map<Long, Integer> heights = new HashMap<>();
    private final Map<Long, Integer> water = new HashMap<>();
    // colunas das ruas e da praça -> altura pronta
    private final Map<Long, Integer> street = new HashMap<>();
    // colunas em que a rua sobe -> para que lado
    private final Map<Long, Direction> steps = new HashMap<>();
    private final List<BlockPos> lamps = new ArrayList<>();
    private final List<Direction> lampSides = new ArrayList<>();
    // moitas e flores na beirada das ruas
    private final List<BlockPos> hedges = new ArrayList<>();
    private static final int NO = Integer.MIN_VALUE;

    private record Lot(Footprints.Rect rect, int y) {
        boolean in(int x, int z) {
            return x >= this.rect.x0() && x <= this.rect.x1() && z >= this.rect.z0() && z <= this.rect.z1();
        }
    }

    private record Decor(Blueprint plan, BlockPos origin) {
    }

    // Uma rua do traçado: começa em from (medido do meio da praça ou da rua principal) e vai até to. second = a rua de cima
    record Arm(boolean main, boolean second, int sign, int from, int to) {
        // ponto da rua: i ao longo dela, w para o lado
        BlockPos at(CityLayout.Grid g, int i, int w) {
            Direction side = g.main().getClockWise();
            int f = this.main ? i : (this.second ? CityLayout.SECOND : 0) + w;
            int s = this.main ? w : this.sign * i;
            return new BlockPos(g.x() + g.main().getStepX() * f + side.getStepX() * s, 0, g.z() + g.main().getStepZ() * f + side.getStepZ() * s);
        }

        Direction along(CityLayout.Grid g) {
            return this.main ? g.main() : (this.sign > 0 ? g.main().getClockWise() : g.main().getCounterClockWise());
        }

        // lado para onde w cresce
        Direction across(CityLayout.Grid g) {
            return this.main ? g.main().getClockWise() : g.main();
        }
    }

    private CityStreets(ServerLevel level, VillageData.Village village, CityLayout.Grid grid, String style) {
        this.level = level;
        this.village = village;
        this.grid = grid;
        this.style = style;
        this.random = new Random(level.getSeed() ^ village.center.asLong());
    }

    static void dress(ServerLevel level, VillageData.Village v, List<CityLayout.Placed> placed) {
        CityLayout.Placed hall = placed.stream().filter(p -> p.block().equals(Levels.HALL)).findFirst().orElse(null);
        if (hall == null) {
            return;
        }

        CityStreets c = new CityStreets(level, v, CityLayout.grid(level.getServer(), hall), v.style);
        placed.forEach(p -> c.lots.add(new Lot(Footprints.Rect.of(p.origin(), p.sizeX(), p.sizeZ()), p.ground())));
        c.run(placed);
    }

    // as ruas que a cidade usa: cada uma vai só até a última construção dela
    static List<Arm> arms(CityLayout.Grid g, List<CityLayout.Placed> placed) {
        Direction side = g.main().getClockWise();
        int near = CityLayout.FRONT + 9;
        int main = 0;
        int[] cross = new int[2];
        int[] second = new int[2];
        for (CityLayout.Placed p : placed) {
            if (p.block().equals(Levels.HALL) || p.block().equals(CityLayout.SQUARE)) {
                continue;
            }

            Footprints.Rect r = Footprints.Rect.of(p.origin(), p.sizeX(), p.sizeZ());
            int fa = (r.x0() - g.x()) * g.main().getStepX() + (r.z0() - g.z()) * g.main().getStepZ();
            int fb = (r.x1() - g.x()) * g.main().getStepX() + (r.z1() - g.z()) * g.main().getStepZ();
            int sa = (r.x0() - g.x()) * side.getStepX() + (r.z0() - g.z()) * side.getStepZ();
            int sb = (r.x1() - g.x()) * side.getStepX() + (r.z1() - g.z()) * side.getStepZ();
            int f0 = Math.min(fa, fb);
            int f1 = Math.max(fa, fb);
            int s0 = Math.min(sa, sb);
            int s1 = Math.max(sa, sb);
            boolean gate = p.block().equals(Job.PORTEIRO.blockId);
            // distância da construção até o meio de cada rua (0 = em cima dela)
            int toMain = s0 > 0 ? s0 : Math.max(0, -s1);
            int toCross = f0 > 0 ? f0 : Math.max(0, -f1);
            int toSecond = f0 > CityLayout.SECOND ? f0 - CityLayout.SECOND : Math.max(0, CityLayout.SECOND - f1);
            if (toMain <= near && f1 > CityLayout.PLAZA && toMain <= Math.min(toCross, toSecond) + 1) {
                main = Math.max(main, f1 + (gate ? 7 : 1));
            } else if (toCross <= near && toCross <= toSecond) {
                int i = s0 + s1 > 0 ? 0 : 1;
                cross[i] = Math.max(cross[i], (i == 0 ? s1 : -s0) + (gate ? 7 : 1));
            } else if (toSecond <= near) {
                int i = s0 + s1 > 0 ? 0 : 1;
                second[i] = Math.max(second[i], (i == 0 ? s1 : -s0) + 1);
            }
        }

        if (second[0] + second[1] > 0) {
            main = Math.max(main, CityLayout.SECOND + HALF);
        }

        List<Arm> out = new ArrayList<>();
        out.add(new Arm(true, false, 1, CityLayout.PLAZA + 1, Math.max(main, CityLayout.PLAZA + 8)));
        for (int i = 0; i < 2; i++) {
            int sign = i == 0 ? 1 : -1;
            out.add(new Arm(false, false, sign, CityLayout.PLAZA + 1, Math.max(cross[i], CityLayout.PLAZA + 6)));
            if (second[i] > 0) {
                out.add(new Arm(false, true, sign, HALF + 1, second[i]));
            }
        }

        return out;
    }

    // montar

    private void run(List<CityLayout.Placed> placed) {
        List<Arm> arms = arms(this.grid, placed);
        this.plaza(placed);
        Map<Integer, Integer> spine = new HashMap<>();
        for (Arm arm : arms) {
            Integer start = arm.second ? spine.get(CityLayout.SECOND) : this.street.get(key(arm.at(this.grid, CityLayout.PLAZA, 0)));
            if (!arm.second || start != null) {
                this.arm(arm, start, arm.main ? spine : null);
            }
        }

        List<Decor> decor = new ArrayList<>();
        this.walls(placed, decor);
        this.fill(arms, decor);
        Set<Long> near = this.fell();
        this.grade(near);
        this.pave();
        for (Decor d : decor) {
            CityPlans.paste(this.level, d.plan, d.origin, null);
            this.village.decor.add(BoxArea.of(d.origin, d.plan));
        }

        this.face(near);
        this.light();
        this.hedge();
    }

    // barranco de terra de dois blocos ou mais, junto das ruas e construções, vira muro de pedra
    private void face(Set<Long> near) {
        for (long c : near) {
            int x = kx(c);
            int z = kz(c);
            int y = this.top(x, z);
            if (y == NO) {
                continue;
            }

            for (Direction d : Direction.Plane.HORIZONTAL) {
                int nx = x + d.getStepX();
                int nz = z + d.getStepZ();
                int up = this.top(nx, nz);
                if (up == NO || up - y < 2 || !near.contains(ChunkPos.asLong(nx, nz)) && this.lot(nx, nz) == null) {
                    continue;
                }

                for (int h = y + 1; h < up; h++) {
                    BlockPos p = new BlockPos(nx, h, nz);
                    if (this.level.getBlockState(p).is(BlockTags.DIRT)) {
                        this.level.setBlock(p, CityPlans.wall(this.style.equals("desert"), p).defaultBlockState(), FLAGS);
                    }
                }
            }
        }
    }

    // altura pronta do chão da coluna, ou NO
    private int top(int x, int z) {
        Lot l = this.lot(x, z);
        Integer s = this.street.get(ChunkPos.asLong(x, z));
        return l != null ? l.y : s != null ? s : this.ground(x, z);
    }

    private static long key(BlockPos p) {
        return ChunkPos.asLong(p.getX(), p.getZ());
    }

    private static int kx(long k) {
        return ChunkPos.getX(k);
    }

    private static int kz(long k) {
        return ChunkPos.getZ(k);
    }

    private Lot lot(int x, int z) {
        for (Lot l : this.lots) {
            if (l.in(x, z)) {
                return l;
            }
        }

        return null;
    }

    // altura do chão natural (bloco de cima), ou NO se não for para mexer (água, casa, plantação...)
    private int ground(int x, int z) {
        return this.heights.computeIfAbsent(ChunkPos.asLong(x, z), k -> this.measure(x, z));
    }

    private int measure(int x, int z) {
        if (!Cities.ready(this.level, x, z, x, z)) {
            return NO;
        }

        int y = this.level.getHeight(Heightmap.Types.MOTION_BLOCKING_NO_LEAVES, x, z) - 1;
        BlockPos.MutableBlockPos p = new BlockPos.MutableBlockPos(x, y, z);
        for (int i = 0; i < 32 && y > this.level.getMinBuildHeight(); i++) {
            BlockState s = this.level.getBlockState(p.setY(y));
            if (!s.getFluidState().isEmpty()) {
                if (s.is(Blocks.WATER)) {
                    this.water.put(ChunkPos.asLong(x, z), y);
                }

                return NO;
            } else if (!plant(s)) {
                break;
            }

            y--;
        }

        BlockState s = this.level.getBlockState(p.setY(y));
        if (!Roads.natural(s) && !s.is(BlockTags.BASE_STONE_OVERWORLD) && !s.is(BlockTags.TERRACOTTA) && !s.is(Blocks.CLAY) && !s.is(Blocks.SANDSTONE)) {
            if (!s.is(Blocks.ICE) && !s.is(Blocks.PACKED_ICE)) {
                return NO;
            }

            // lago congelado: vale como água
            this.water.put(ChunkPos.asLong(x, z), y);
            return NO;
        }

        // nada feito por alguém logo acima
        for (int d = 1; d <= 6; d++) {
            BlockState up = this.level.getBlockState(p.setY(y + d));
            if (!up.isAir() && !plant(up)) {
                return NO;
            }
        }

        return y;
    }

    private static boolean plant(BlockState s) {
        return s.isAir() || s.canBeReplaced() || s.is(BlockTags.LOGS) || s.is(BlockTags.LEAVES) || s.is(BlockTags.FLOWERS) || s.is(BlockTags.SAPLINGS)
            || s.is(Blocks.SNOW) || s.is(Blocks.BEE_NEST) || s.is(Blocks.CACTUS) || s.is(Blocks.SUGAR_CANE) || s.is(Blocks.PUMPKIN)
            || s.is(Blocks.BROWN_MUSHROOM) || s.is(Blocks.RED_MUSHROOM) || s.is(Blocks.SWEET_BERRY_BUSH) || s.is(Blocks.BAMBOO);
    }

    // A praça: o quadrado em volta da construção da praça, todo na altura dela. Morro ou água no meio: fica sem
    private void plaza(List<CityLayout.Placed> placed) {
        CityLayout.Placed square = placed.stream()
            .filter(p -> p.block().equals(CityLayout.SQUARE) && Footprints.Rect.of(p.origin(), p.sizeX(), p.sizeZ()).contains(new Footprints.Rect(this.grid.x(), this.grid.z(), this.grid.x(), this.grid.z())))
            .findFirst().orElse(null);
        int y = square != null ? square.ground() : this.grid.y();
        Footprints.Rect r = this.grid.plaza();
        List<Long> cells = new ArrayList<>();
        int bad = 0;
        for (int x = r.x0(); x <= r.x1(); x++) {
            for (int z = r.z0(); z <= r.z1(); z++) {
                if (this.lot(x, z) != null) {
                    continue;
                }

                int h = this.ground(x, z);
                if (h == NO || Math.abs(h - y) > DIG) {
                    bad++;
                } else {
                    cells.add(ChunkPos.asLong(x, z));
                }
            }
        }

        if (square == null && bad * 5 > cells.size()) {
            return;
        }

        for (long c : cells) {
            // sem a construção da praça, só a volta e as duas ruas que se cruzam
            if (square != null || this.grid.onStreet(kx(c), kz(c))) {
                this.street.put(c, y);
            }
        }

        int e = CityLayout.PLAZA - 1;
        for (int[] c : new int[][]{{e, e}, {e, -e}, {-e, e}, {-e, -e}}) {
            Footprints.Rect p = this.grid.rect(c[0], c[0], c[1], c[1]);
            this.lamps.add(new BlockPos(p.x0(), 0, p.z0()));
            this.lampSides.add(c[0] > 0 ? this.grid.main().getOpposite() : this.grid.main());
        }
    }

    // uma rua: acompanha o terreno com degraus de um bloco, passa por cima da água e para no que não dá para cortar
    private void arm(Arm arm, Integer start, Map<Integer, Integer> spine) {
        int n = arm.to - arm.from + 1;
        int[] raw = new int[n];
        boolean[] wet = new boolean[n];
        int len = 0;
        int lost = 0;
        for (int i = 0; i < n; i++) {
            List<Integer> h = new ArrayList<>();
            int blue = 0;
            for (int w = -HALF; w <= HALF; w++) {
                BlockPos p = arm.at(this.grid, arm.from + i, w);
                Lot l = this.lot(p.getX(), p.getZ());
                int g = l != null ? l.y : this.ground(p.getX(), p.getZ());
                if (g != NO) {
                    h.add(g);
                } else if (this.water.containsKey(key(p))) {
                    blue++;
                    h.add(this.water.get(key(p)));
                }
            }

            if (h.size() < 3) {
                if (++lost > 2) {
                    break;
                }

                raw[i] = i == 0 ? (start == null ? this.grid.y() : start) : raw[i - 1];
                continue;
            }

            lost = 0;
            // a rua fica de preferência na altura dos terrenos que dão para ela
            for (int w : new int[]{CityLayout.FRONT + 1, -CityLayout.FRONT - 1}) {
                BlockPos p = arm.at(this.grid, arm.from + i, w);
                Lot l = this.lot(p.getX(), p.getZ());
                if (l != null && blue == 0) {
                    h.addAll(List.of(l.y, l.y, l.y));
                }
            }

            Collections.sort(h);
            raw[i] = h.get(h.size() / 2);
            wet[i] = blue >= 3;
            len = i + 1;
        }

        // média dos vizinhos e depois no máximo um degrau a cada dois blocos
        int[] y = new int[len];
        int last = start == null ? (len == 0 ? 0 : raw[0]) : start;
        int since = 2;
        for (int i = 0; i < len; i++) {
            int sum = 0;
            int c = 0;
            int floor = NO;
            for (int k = Math.max(0, i - 5); k <= Math.min(len - 1, i + 7); k++) {
                sum += raw[k];
                c++;
                floor = wet[k] ? Math.max(floor, raw[k]) : floor;
            }

            // só sobe ou desce quando o terreno muda mesmo, para a rua não virar uma escadinha
            float mean = sum / (float)c;
            int want = Math.max(Math.abs(mean - last) < 0.75F ? last : Math.round(mean), floor);
            boolean corner = arm.main && Math.abs(arm.from + i - CityLayout.SECOND) <= HALF;
            if (want != last && since >= 2 && !corner) {
                last += Integer.signum(want - last);
                since = 0;
            }

            since++;
            y[i] = last;
            if (Math.abs(last - raw[i]) > DIG || wet[i] && last < raw[i]) {
                len = i;
                break;
            }
        }

        // não termina no meio da água
        while (len > 0 && wet[len - 1]) {
            len--;
        }

        Direction along = arm.along(this.grid);
        for (int i = 0; i < len; i++) {
            if (spine != null) {
                spine.put(arm.from + i, y[i]);
            }

            int before = i == 0 ? (start == null ? y[0] : start) : y[i - 1];
            for (int w = -HALF; w <= HALF; w++) {
                BlockPos p = arm.at(this.grid, arm.from + i, w);
                long k = key(p);
                if (this.lot(p.getX(), p.getZ()) != null || this.ground(p.getX(), p.getZ()) == NO && !this.water.containsKey(k)) {
                    continue;
                }

                this.street.putIfAbsent(k, y[i]);
                if (Math.abs(w) < HALF && y[i] > before) {
                    this.steps.put(k, along);
                }
            }

            if (i + 1 < len && y[i + 1] < y[i]) {
                for (int w = -HALF + 1; w < HALF; w++) {
                    this.steps.put(key(arm.at(this.grid, arm.from + i, w)), along.getOpposite());
                }
            }

            for (int sign : new int[]{1, -1}) {
                if (this.random.nextInt(5) == 0) {
                    this.hedges.add(arm.at(this.grid, arm.from + i, sign * (HALF + 1)));
                }
            }

            if (i % 9 == 4) {
                int sign = i / 9 % 2 == 0 ? 1 : -1;
                this.lamps.add(arm.at(this.grid, arm.from + i, sign * (HALF + 1)));
                this.lampSides.add(sign > 0 ? arm.across(this.grid).getOpposite() : arm.across(this.grid));
            }
        }
    }

    // enfeites

    private static Rotation facing(Direction to) {
        for (Rotation r : Rotation.values()) {
            if (r.rotate(Direction.SOUTH) == to) {
                return r;
            }
        }

        return Rotation.NONE;
    }

    // altura do chão para um enfeite ali, ou null
    private Integer fits(Footprints.Rect r, int gap, int slope) {
        Footprints.Rect wide = new Footprints.Rect(r.x0() - gap, r.z0() - gap, r.x1() + gap, r.z1() + gap);
        if (this.lots.stream().anyMatch(l -> l.rect.overlaps(wide))) {
            return null;
        }

        List<Integer> all = new ArrayList<>();
        for (int x = r.x0(); x <= r.x1(); x++) {
            for (int z = r.z0(); z <= r.z1(); z++) {
                int h = this.ground(x, z);
                if (h == NO || this.street.containsKey(ChunkPos.asLong(x, z))) {
                    return null;
                }

                all.add(h);
            }
        }

        Collections.sort(all);
        return all.get(all.size() - 1) - all.get(0) > slope ? null : all.get(all.size() / 2);
    }

    private boolean put(String name, Direction front, int x0, int z0, int gap, int slope, Integer level, List<Decor> out) {
        Blueprint plan = CityPlans.decor(this.level.getServer(), name, this.style, facing(front));
        if (plan == null) {
            return false;
        }

        Footprints.Rect r = new Footprints.Rect(x0, z0, x0 + plan.sizeX() - 1, z0 + plan.sizeZ() - 1);
        Integer y = this.fits(r, gap, slope);
        if (y == null || level != null && Math.abs(y - level) > 3) {
            return false;
        }

        this.lots.add(new Lot(r, y));
        out.add(new Decor(plan, new BlockPos(x0, y - 1, z0)));
        return true;
    }

    // pedaços de muralha dos dois lados do portão, descendo e subindo com o terreno
    private void walls(List<CityLayout.Placed> placed, List<Decor> out) {
        for (CityLayout.Placed gate : placed) {
            if (!gate.block().equals(Job.PORTEIRO.blockId)) {
                continue;
            }

            Footprints.Rect r = Footprints.Rect.of(gate.origin(), gate.sizeX(), gate.sizeZ());
            boolean wideX = gate.sizeX() > gate.sizeZ();
            int mx = (r.x0() + r.x1()) / 2;
            int mz = (r.z0() + r.z1()) / 2;
            Direction front = wideX ? (mz > this.grid.z() ? Direction.SOUTH : Direction.NORTH) : (mx > this.grid.x() ? Direction.EAST : Direction.WEST);
            for (int sign : new int[]{1, -1}) {
                int y = gate.ground();
                for (int k = 0; k < 4; k++) {
                    int x0 = wideX ? (sign > 0 ? r.x1() + 1 + 5 * k : r.x0() - 5 * (k + 1)) : mx - 1;
                    int z0 = wideX ? mz - 1 : (sign > 0 ? r.z1() + 1 + 5 * k : r.z0() - 5 * (k + 1));
                    if (!this.put("muralha", front, x0, z0, 0, 5, y, out)) {
                        break;
                    }

                    y = this.lots.get(this.lots.size() - 1).y;
                }
            }
        }
    }

    // enfeites nos espaços vazios das beiradas das ruas, de frente para elas
    private void fill(List<Arm> arms, List<Decor> out) {
        List<String> bag = new ArrayList<>();
        int max = out.size() + 19 + this.random.nextInt(8);
        for (int turn = 0; turn < 3; turn++) {
            for (Arm arm : arms) {
                for (int sign : new int[]{1, -1}) {
                    int i = arm.from + (arm.second ? 1 : 0) + this.random.nextInt(4);
                    while (i < arm.to + 4 && out.size() < max) {
                        if (bag.isEmpty()) {
                            bag.addAll(DECOR);
                            Collections.shuffle(bag, this.random);
                        }

                        int used = 0;
                        for (String name : new ArrayList<>(bag)) {
                            Direction front = sign > 0 ? arm.across(this.grid).getOpposite() : arm.across(this.grid);
                            Blueprint plan = CityPlans.decor(this.level.getServer(), name, this.style, facing(front));
                            if (plan == null) {
                                continue;
                            }

                            boolean x = front.getAxis() == Direction.Axis.X;
                            int wide = x ? plan.sizeZ() : plan.sizeX();
                            int deep = x ? plan.sizeX() : plan.sizeZ();
                            // na segunda volta, também atrás da primeira fileira
                            int near = CityLayout.FRONT + turn * 3;
                            BlockPos a = arm.at(this.grid, i, sign * near);
                            BlockPos b = arm.at(this.grid, i + wide - 1, sign * (near + deep - 1));
                            if (this.put(name, front, Math.min(a.getX(), b.getX()), Math.min(a.getZ(), b.getZ()), 1, 3, null, out)) {
                                bag.remove(name);
                                used = wide + 2 + this.random.nextInt(6);
                                break;
                            }
                        }

                        i += used > 0 ? used : 3;
                    }
                }
            }
        }
    }

    // tira os enfeites que estão no lugar de uma construção nova; o chão deles volta a ser grama
    static void clear(ServerLevel level, VillageData.Village v, BoxArea room) {
        if (v.decor.isEmpty()) {
            return;
        }

        Footprints.Rect r = Footprints.Rect.of(room);
        v.decor.removeIf(d -> {
            if (!Footprints.Rect.of(d).overlaps(r)) {
                return false;
            }

            BlockState top = "desert".equals(v.style) ? Blocks.SAND.defaultBlockState() : Blocks.GRASS_BLOCK.defaultBlockState();
            for (int y = d.max().getY(); y > d.min().getY(); y--) {
                for (int x = d.min().getX(); x <= d.max().getX(); x++) {
                    for (int z = d.min().getZ(); z <= d.max().getZ(); z++) {
                        BlockPos p = new BlockPos(x, y, z);
                        boolean floor = y == d.min().getY() + 1;
                        if (floor ? !level.getBlockState(p).is(Blocks.DIRT_PATH) || !v.paved.contains(p.asLong()) : !level.getBlockState(p).isAir()) {
                            level.setBlock(p, floor ? top : Blocks.AIR.defaultBlockState(), 2);
                        }
                    }
                }
            }

            return true;
        });
    }

    // árvores e terreno

    /**
     * Derruba as árvores que estão nas ruas, encostadas nas construções ou cortadas ao meio por elas, com a copa inteira.
     * Devolve as colunas perto das ruas e construções, que são as que o nivelamento pode mexer.
     */
    private Set<Long> fell() {
        Set<Long> seeds = new HashSet<>(this.street.keySet());
        for (Lot l : this.lots) {
            for (int x = l.rect.x0(); x <= l.rect.x1(); x++) {
                for (int z = l.rect.z0(); z <= l.rect.z1(); z++) {
                    if (x == l.rect.x0() || x == l.rect.x1() || z == l.rect.z0() || z == l.rect.z1()) {
                        seeds.add(ChunkPos.asLong(x, z));
                    }
                }
            }
        }

        Set<Long> close = grow(seeds, 3);
        Set<Long> near = grow(close, GRADE - 3);
        Set<Long> leafy = grow(near, 3);
        Set<Long> wide = grow(leafy, 6);
        Set<BlockPos> logs = new HashSet<>();
        Set<BlockPos> leaves = new HashSet<>();
        BlockPos.MutableBlockPos p = new BlockPos.MutableBlockPos();
        for (long c : wide) {
            int x = kx(c);
            int z = kz(c);
            if (this.building(x, z) || !Cities.ready(this.level, x, z, x, z)) {
                continue;
            }

            int top = this.level.getHeight(Heightmap.Types.MOTION_BLOCKING, x, z);
            for (int y = top; y > top - 40; y--) {
                BlockState s = this.level.getBlockState(p.set(x, y, z));
                if (s.is(BlockTags.LOGS)) {
                    logs.add(p.immutable());
                } else if (s.getBlock() instanceof LeavesBlock) {
                    if (!s.getValue(LeavesBlock.PERSISTENT)) {
                        leaves.add(p.immutable());
                    }
                } else if (!plant(s)) {
                    break;
                }
            }
        }

        // cada tronco com as toras ligadas a ele; só conta como árvore se tiver folhas que nasceram com ela
        Set<BlockPos> gone = new HashSet<>();
        Set<BlockPos> seen = new HashSet<>();
        for (BlockPos log : logs) {
            if (!close.contains(key(log)) || !seen.add(log)) {
                continue;
            }

            List<BlockPos> tree = new ArrayList<>(List.of(log));
            boolean green = false;
            for (int i = 0; i < tree.size() && tree.size() < 260; i++) {
                for (BlockPos q : BlockPos.betweenClosed(tree.get(i).offset(-1, -1, -1), tree.get(i).offset(1, 1, 1))) {
                    green |= leaves.contains(q);
                    if (logs.contains(q) && seen.add(q.immutable())) {
                        tree.add(q.immutable());
                    }
                }
            }

            if (green || tree.size() <= 5) {
                gone.addAll(tree);
            }
        }

        logs.removeAll(gone);
        // folhas que ficaram sem tronco
        ArrayDeque<BlockPos> open = new ArrayDeque<>(logs);
        Map<BlockPos, Integer> dist = new HashMap<>();
        logs.forEach(l -> dist.put(l, 0));
        while (!open.isEmpty()) {
            BlockPos at = open.poll();
            int d = dist.get(at);
            for (Direction dir : Direction.values()) {
                BlockPos q = at.relative(dir);
                if (d < 6 && leaves.contains(q) && !dist.containsKey(q)) {
                    dist.put(q, d + 1);
                    open.add(q);
                }
            }
        }

        for (BlockPos l : leaves) {
            // perto da borda da área o tronco pode estar do lado de fora
            if (!dist.containsKey(l) && leafy.contains(key(l))) {
                gone.add(l);
            }
        }

        for (BlockPos g : gone) {
            this.level.setBlock(g, Blocks.AIR.defaultBlockState(), 2);
            for (Direction d : Direction.values()) {
                BlockState s = this.level.getBlockState(g.relative(d));
                if (s.is(Blocks.VINE) || s.is(Blocks.BEE_NEST) || s.is(Blocks.COCOA) || d == Direction.UP && s.is(Blocks.SNOW)) {
                    this.level.setBlock(g.relative(d), Blocks.AIR.defaultBlockState(), 2);
                }
            }
        }

        return near;
    }

    // dentro do terreno de uma construção de verdade (o enfeite ainda não foi posto)
    private boolean building(int x, int z) {
        for (int i = 0; i < this.village.buildings.size(); i++) {
            BoxArea b = this.village.buildings.get(i);
            if (x >= b.min().getX() && x <= b.max().getX() && z >= b.min().getZ() && z <= b.max().getZ()) {
                return true;
            }
        }

        return false;
    }

    private static Set<Long> grow(Set<Long> from, int by) {
        Set<Long> all = new HashSet<>(from);
        Set<Long> edge = from;
        for (int i = 0; i < by; i++) {
            Set<Long> next = new HashSet<>();
            for (long c : edge) {
                for (int dx = -1; dx <= 1; dx++) {
                    for (int dz = -1; dz <= 1; dz++) {
                        long n = ChunkPos.asLong(kx(c) + dx, kz(c) + dz);
                        if (all.add(n)) {
                            next.add(n);
                        }
                    }
                }
            }

            edge = next;
        }

        return all;
    }

    // terreno em rampa suave entre as construções, as ruas e o chão natural, no lugar de barrancos retos
    private void grade(Set<Long> near) {
        Map<Long, int[]> range = new HashMap<>();
        for (Lot l : this.lots) {
            for (int x = l.rect.x0(); x <= l.rect.x1(); x++) {
                for (int z = l.rect.z0(); z <= l.rect.z1(); z++) {
                    if (x == l.rect.x0() || x == l.rect.x1() || z == l.rect.z0() || z == l.rect.z1()) {
                        range.put(ChunkPos.asLong(x, z), new int[]{l.y, l.y});
                    }
                }
            }
        }

        this.street.forEach((k, y) -> range.put(k, new int[]{y, y}));
        Set<Long> edge = new HashSet<>(range.keySet());
        for (int d = 1; d <= GRADE; d++) {
            Map<Long, int[]> next = new HashMap<>();
            for (long c : edge) {
                int[] from = range.get(c);
                for (Direction dir : Direction.Plane.HORIZONTAL) {
                    long n = ChunkPos.asLong(kx(c) + dir.getStepX(), kz(c) + dir.getStepZ());
                    if (range.containsKey(n)) {
                        continue;
                    }

                    // lo, hi: o mais fundo e o mais alto que essa coluna pode ficar
                    int[] r = next.computeIfAbsent(n, k -> new int[]{NO, Integer.MAX_VALUE});
                    r[0] = Math.max(r[0], from[0] - 1);
                    r[1] = Math.min(r[1], from[1] + 1);
                }
            }

            next.forEach((k, r) -> {
                if (r[0] > r[1]) {
                    int m = (r[0] + r[1]) / 2;
                    r[0] = m;
                    r[1] = m;
                }
            });
            range.putAll(next);
            edge = next.keySet();
        }

        range.forEach((k, r) -> {
            int x = kx(k);
            int z = kz(k);
            if (this.lot(x, z) != null || this.street.containsKey(k) || !near.contains(k)) {
                return;
            }

            int h = this.ground(x, z);
            if (h == NO) {
                return;
            }

            int want = Math.max(r[0], Math.min(r[1], h));
            if (want != h && Math.abs(want - h) <= DIG + 3) {
                this.shape(x, z, h, want, null);
                this.heights.put(k, want);
            }
        });
    }

    // põe o chão da coluna na altura pedida, com o mesmo bloco de cima (ou top, se houver)
    private void shape(int x, int z, int from, int to, BlockState top) {
        BlockPos.MutableBlockPos p = new BlockPos.MutableBlockPos();
        BlockState skin = this.level.getBlockState(p.set(x, from, z));
        for (int y = Math.max(from, to) + 7; y > to; y--) {
            BlockState s = this.level.getBlockState(p.set(x, y, z));
            if (!s.isAir() && (y <= from || plant(s) && !s.is(BlockTags.LOGS) && !s.is(BlockTags.LEAVES))) {
                this.level.setBlock(p, Blocks.AIR.defaultBlockState(), FLAGS);
            }
        }

        if (skin.is(Blocks.GRASS_BLOCK)) {
            // sem a neve que estava em cima
            skin = Blocks.GRASS_BLOCK.defaultBlockState();
        }

        boolean sand = skin.is(BlockTags.SAND);
        for (int y = from; y < to; y++) {
            this.level.setBlock(p.set(x, y, z), sand ? Blocks.SANDSTONE.defaultBlockState() : Blocks.DIRT.defaultBlockState(), FLAGS);
        }

        this.level.setBlock(p.set(x, to, z), top != null ? top : skin, FLAGS);
        BlockState under = this.level.getBlockState(p.set(x, to - 1, z));
        if (under.isAir() || under.is(Blocks.GRASS_BLOCK) || under.is(BlockTags.SAND)) {
            this.level.setBlock(p, sand ? Blocks.SANDSTONE.defaultBlockState() : Blocks.DIRT.defaultBlockState(), FLAGS);
        }
    }

    // ruas

    private static int hash(int x, int z) {
        long h = (long)x << 32 ^ z & 0xffffffffL;
        h = (h ^ h >>> 30) * 0xbf58476d1ce4e5b9L;
        h = (h ^ h >>> 27) * 0x94d049bb133111ebL;
        return (int)Long.remainderUnsigned(h ^ h >>> 31, 100);
    }

    // mistura de blocos da rua em cada bioma, com a porcentagem de cada um
    private static BlockState cobble(String style, int x, int z, boolean plaza) {
        int h = hash(x, z);
        Object[] mix = switch (style) {
            case "desert" -> plaza ? new Object[]{38, Blocks.CUT_SANDSTONE, 66, Blocks.MUD_BRICKS, 100, Blocks.PACKED_MUD}
                : new Object[]{56, Blocks.PACKED_MUD, 74, Blocks.COARSE_DIRT, 86, Blocks.GRANITE, 100, Blocks.CUT_SANDSTONE};
            case "acacia" -> plaza ? new Object[]{40, Blocks.PACKED_MUD, 65, Blocks.MUD_BRICKS, 85, Blocks.DIRT_PATH, 100, Blocks.COARSE_DIRT}
                : new Object[]{58, Blocks.DIRT_PATH, 82, Blocks.PACKED_MUD, 100, Blocks.COARSE_DIRT};
            case "spruce" -> plaza ? new Object[]{40, Blocks.COBBLESTONE, 62, Blocks.GRAVEL, 80, Blocks.MOSSY_COBBLESTONE, 100, Blocks.ANDESITE}
                : new Object[]{46, Blocks.DIRT_PATH, 72, Blocks.GRAVEL, 88, Blocks.COARSE_DIRT, 100, Blocks.COBBLESTONE};
            default -> plaza ? new Object[]{42, Blocks.COBBLESTONE, 62, Blocks.DIRT_PATH, 80, Blocks.STONE_BRICKS, 92, Blocks.ANDESITE, 100, Blocks.MOSSY_COBBLESTONE}
                : new Object[]{66, Blocks.DIRT_PATH, 80, Blocks.GRAVEL, 90, Blocks.COARSE_DIRT, 100, Blocks.COBBLESTONE};
        };
        for (int i = 0; i < mix.length; i += 2) {
            if (h < (Integer)mix[i]) {
                return ((Block)mix[i + 1]).defaultBlockState();
            }
        }

        return Blocks.DIRT_PATH.defaultBlockState();
    }

    private static Block stairs(String style) {
        return switch (style) {
            case "desert" -> Blocks.SANDSTONE_STAIRS;
            case "acacia" -> Blocks.MUD_BRICK_STAIRS;
            default -> Blocks.COBBLESTONE_STAIRS;
        };
    }

    private void pave() {
        Footprints.Rect plaza = this.grid.plaza();
        this.street.forEach((k, y) -> {
            int x = kx(k);
            int z = kz(k);
            BlockPos at = new BlockPos(x, y, z);
            int h = this.ground(x, z);
            if (h == NO) {
                this.bridge(at);
                return;
            }

            boolean square = x >= plaza.x0() && x <= plaza.x1() && z >= plaza.z0() && z <= plaza.z1();
            // beirada irregular: onde o lado é grama, parte dela entra na rua
            int open = 0;
            for (Direction d : Direction.Plane.HORIZONTAL) {
                open += this.street.containsKey(ChunkPos.asLong(x + d.getStepX(), z + d.getStepZ())) || this.lot(x + d.getStepX(), z + d.getStepZ()) != null ? 0 : 1;
            }

            Direction up = this.steps.get(k);
            BlockState top = up != null ? stairs(this.style).defaultBlockState().setValue(StairBlock.FACING, up) : cobble(this.style, x, z, square);
            if (up == null && open > 0 && !square && hash(z, x) < 45) {
                this.shape(x, z, h, y, null);
                return;
            }

            this.shape(x, z, h, y, top);
            this.village.paved.add(at.asLong());
        });
    }

    // ponte de tábuas com corrimão e pilares
    private void bridge(BlockPos at) {
        BlockPos.MutableBlockPos p = new BlockPos.MutableBlockPos();
        for (int y = at.getY() + 4; y > at.getY(); y--) {
            if (!this.level.getBlockState(p.set(at.getX(), y, at.getZ())).isAir()) {
                this.level.setBlock(p, Blocks.AIR.defaultBlockState(), FLAGS);
            }
        }

        BlockState log = CityPlans.log(this.style).defaultBlockState();
        this.level.setBlock(at, wood(this.style, "_planks"), FLAGS);
        this.village.paved.add(at.asLong());
        boolean side = false;
        for (Direction d : Direction.Plane.HORIZONTAL) {
            long n = ChunkPos.asLong(at.getX() + d.getStepX(), at.getZ() + d.getStepZ());
            side |= !this.street.containsKey(n) && this.ground(at.getX() + d.getStepX(), at.getZ() + d.getStepZ()) == NO;
        }

        if (side) {
            this.level.setBlock(at.above(), wood(this.style, "_fence"), 3);
            if ((at.getX() + at.getZ()) % 4 == 0) {
                for (int d = 1; d < 12 && !this.level.getBlockState(at.below(d)).getFluidState().isEmpty(); d++) {
                    this.level.setBlock(at.below(d), log, FLAGS);
                }
            }
        }
    }

    private static BlockState wood(String style, String part) {
        return net.minecraft.core.registries.BuiltInRegistries.BLOCK.get(net.minecraft.resources.ResourceLocation.withDefaultNamespace(CityPlans.wood(style) + part)).defaultBlockState();
    }

    // moitas baixas e flores ao lado da rua, onde o chão é de grama
    private void hedge() {
        Block[] green = switch (this.style) {
            case "desert" -> new Block[]{Blocks.DEAD_BUSH};
            case "acacia" -> new Block[]{Blocks.ACACIA_LEAVES, Blocks.SHORT_GRASS, Blocks.ORANGE_TULIP, Blocks.DANDELION};
            case "spruce" -> new Block[]{Blocks.SPRUCE_LEAVES, Blocks.FERN, Blocks.CORNFLOWER, Blocks.AZURE_BLUET};
            default -> new Block[]{Blocks.OAK_LEAVES, Blocks.FLOWERING_AZALEA_LEAVES, Blocks.POPPY, Blocks.OXEYE_DAISY, Blocks.CORNFLOWER, Blocks.DANDELION};
        };
        for (BlockPos c : this.hedges) {
            int y = this.ground(c.getX(), c.getZ());
            BlockPos at = new BlockPos(c.getX(), y + 1, c.getZ());
            if (y == NO || this.street.containsKey(key(c)) || this.lot(c.getX(), c.getZ()) != null || !this.level.getBlockState(at).canBeReplaced()
                || this.village.entrances.values().stream().flatMap(List::stream).anyMatch(e -> Math.abs(e.getX() - at.getX()) + Math.abs(e.getZ() - at.getZ()) <= 4)) {
                continue;
            }

            BlockState s = green[this.random.nextInt(green.length)].defaultBlockState();
            s = s.hasProperty(LeavesBlock.PERSISTENT) ? s.setValue(LeavesBlock.PERSISTENT, true) : s;
            if (s.canSurvive(this.level, at) && this.level.getBlockState(at.below()).is(this.style.equals("desert") ? BlockTags.SAND : BlockTags.DIRT)) {
                this.level.setBlock(at, s, 3);
            }
        }
    }

    // postes de luz na beirada das ruas, com a lanterna para o lado da rua, longe das entradas
    private void light() {
        BlockState post = wood(this.style, "_fence");
        BlockState base = switch (this.style) {
            case "desert" -> Blocks.SANDSTONE_WALL.defaultBlockState();
            case "acacia" -> Blocks.MUD_BRICK_WALL.defaultBlockState();
            default -> Blocks.COBBLESTONE_WALL.defaultBlockState();
        };
        for (int i = 0; i < this.lamps.size(); i++) {
            BlockPos c = this.lamps.get(i);
            Integer paved = this.street.get(key(c));
            int y = paved != null ? paved : this.ground(c.getX(), c.getZ());
            if (y == NO || this.lot(c.getX(), c.getZ()) != null) {
                continue;
            }

            BlockPos at = new BlockPos(c.getX(), y + 1, c.getZ());
            boolean door = this.village.entrances.values().stream().flatMap(List::stream).anyMatch(e -> Math.abs(e.getX() - at.getX()) + Math.abs(e.getZ() - at.getZ()) <= 4);
            BlockPos arm = at.above(3).relative(this.lampSides.get(i));
            if (door || !this.level.getBlockState(at.below()).isFaceSturdy(this.level, at.below(), Direction.UP) && !this.level.getBlockState(at.below()).is(Blocks.DIRT_PATH)
                || !this.level.getBlockState(arm).isAir() || !this.level.getBlockState(arm.below()).isAir()) {
                continue;
            }

            this.village.paved.remove(at.below().asLong());
            this.level.setBlock(at, base, 3);
            this.level.setBlock(at.above(), post, 3);
            this.level.setBlock(at.above(2), post, 3);
            this.level.setBlock(at.above(3), post, 3);
            this.level.setBlock(arm, post, 3);
            this.level.setBlock(at.above(3), Block.updateFromNeighbourShapes(post, this.level, at.above(3)), 3);
            this.level.setBlock(arm, Block.updateFromNeighbourShapes(post, this.level, arm), 3);
            this.level.setBlock(arm.below(), Blocks.LANTERN.defaultBlockState().setValue(LanternBlock.HANGING, true), 3);
        }
    }
}
