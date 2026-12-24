package com.civilization;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.util.RandomSource;
import net.minecraft.world.level.block.Rotation;

/**
 * O traçado de uma cidade (refeito na 0.35.0): escolhe onde fica cada construção.
 *
 * A City Hall olha pra uma praça. Da praça saem a rua principal, que vai até o Portão, e uma rua pra cada lado; uma
 * segunda rua cruza a principal mais adiante. As construções ficam alinhadas nas beiradas dessas ruas, de frente para
 * elas, por bairro: comércio e locais públicos em volta da praça, casas nas ruas, quartel e ferraria perto do portão, e
 * fazenda, madeireira e pedreira nas pontas. A praça e as ruas ficam sempre livres.
 *
 * Serve para a geração do mundo, pras cidades de NPC que crescem e para os pedidos do prefeito na vila do jogador.
 * O traçado não é salvo: sai da posição e do lado da City Hall.
 */
final class CityLayout {
    static final String SQUARE = "praca";
    static final String MARKET = "mercado";
    private static final String PARK = "parque";
    // metade do lado da praça, contando a rua em volta dela (a construção da praça tem até 25x25)
    static final int PLAZA = 15;
    // metade da largura reservada pras ruas
    private static final int STREET = 2;
    // da linha do meio da rua até a frente das construções
    static final int FRONT = 4;
    private static final int CROSS_END = 72;
    private static final int MAIN_END = 64;
    // onde a segunda rua cruza a principal, e até onde ela vai
    static final int SECOND = 46;
    private static final int SECOND_END = 58;
    private static final int GAP = 3;
    // o portão fica na beirada: pelo menos a essa distância do centro
    static final int GATE = 44;
    // diferença de altura aceita entre a City Hall e as outras construções
    private static final int STEP = 8;

    private CityLayout() {
    }

    // altura do chão (bloco de cima) se o terreno servir pra uma construção ali, ou null
    interface Ground {
        Integer fit(int x0, int z0, int sizeX, int sizeZ);
    }

    // variant = modelo da casa (CityPlans.HOUSES); 0 nas outras construções
    record Placed(String block, Rotation rotation, BlockPos origin, int sizeX, int sizeY, int sizeZ, int ground, int variant) {
        Placed as(int variant) {
            return new Placed(this.block, this.rotation, this.origin, this.sizeX, this.sizeY, this.sizeZ, this.ground, variant);
        }

        boolean overlaps(int x0, int z0, int sx, int sz, int gap) {
            return x0 - gap < this.origin.getX() + this.sizeX && x0 + sx + gap > this.origin.getX()
                && z0 - gap < this.origin.getZ() + this.sizeZ && z0 + sz + gap > this.origin.getZ();
        }

        Blueprint plan(MinecraftServer server, String style) {
            return CityPlans.get(server, this.block, this.variant, 1, style, this.rotation);
        }
    }

    // lugar pra uma construção: canto, tamanho já girado, altura do chão e se ficou alinhada a uma rua
    record Spot(int x0, int z0, int sizeX, int sizeZ, Rotation rotation, int ground, boolean aligned) {
    }

    // traçado

    // meio da praça, altura do chão da City Hall e para onde vai a rua principal (a frente da City Hall)
    record Grid(int x, int z, int y, Direction main) {
        // retângulo em medidas da cidade: f = pra frente (ao longo da rua principal), s = pro lado
        Footprints.Rect rect(int f0, int f1, int s0, int s1) {
            Direction side = this.main.getClockWise();
            int ax = this.x + this.main.getStepX() * f0 + side.getStepX() * s0;
            int az = this.z + this.main.getStepZ() * f0 + side.getStepZ() * s0;
            int bx = this.x + this.main.getStepX() * f1 + side.getStepX() * s1;
            int bz = this.z + this.main.getStepZ() * f1 + side.getStepZ() * s1;
            return new Footprints.Rect(Math.min(ax, bx), Math.min(az, bz), Math.max(ax, bx), Math.max(az, bz));
        }

        // Praça e ruas, com half blocos pra cada lado do meio da rua. A rua principal é a primeira
        List<Footprints.Rect> streets(int half) {
            return List.of(this.rect(PLAZA - 1, MAIN_END, -half, half), this.rect(-half, half, -CROSS_END, CROSS_END),
                this.rect(SECOND - half, SECOND + half, -SECOND_END, SECOND_END));
        }

        Footprints.Rect plaza() {
            return this.rect(-PLAZA, PLAZA, -PLAZA, PLAZA);
        }

        // esse ponto fica no meio de uma rua ou na volta da praça?
        boolean onStreet(int px, int pz) {
            int dx = px - this.x;
            int dz = pz - this.z;
            int f = dx * this.main.getStepX() + dz * this.main.getStepZ();
            Direction side = this.main.getClockWise();
            int s = Math.abs(dx * side.getStepX() + dz * side.getStepZ());
            int edge = Math.max(Math.abs(f), s);
            return edge <= PLAZA ? edge >= PLAZA - 2 || f == 0 || s == 0
                : s == 0 && f > 0 && f <= MAIN_END || f == 0 && s <= CROSS_END || f == SECOND && s <= SECOND_END;
        }
    }

    // traçado de uma cidade que já existe, a partir da City Hall dela
    static Grid grid(ServerLevel level, VillageData.Village v) {
        if (v.grid != null && v.center.equals(v.gridAt) && level.getGameTime() - v.gridTime < 1200L && level.getGameTime() >= v.gridTime) {
            return v.grid;
        }

        Footprints.Match match = Footprints.standingAt(level, v.center);
        Footprints.Rect hall = new Footprints.Rect(v.center.getX() - 12, v.center.getZ() - 12, v.center.getX() + 12, v.center.getZ() + 12);
        int y = v.center.getY() - 1;
        for (BoxArea box : v.buildings) {
            if (box.contains(v.center)) {
                hall = Footprints.Rect.of(box);
                if (match != null) {
                    y = box.min().getY() + match.entry().plan().ground();
                }

                break;
            }
        }

        Direction main = match == null ? Direction.SOUTH : match.rotation().rotate(front(match.entry().plan()));
        v.grid = beside(hall, y, main);
        v.gridAt = v.center;
        v.gridTime = level.getGameTime();
        return v.grid;
    }

    private static Grid beside(Footprints.Rect hall, int y, Direction main) {
        int cx = (hall.x0() + hall.x1()) / 2;
        int cz = (hall.z0() + hall.z1()) / 2;
        int far = PLAZA + 1 + (main.getAxis() == Direction.Axis.X ? hall.x1() - hall.x0() : hall.z1() - hall.z0()) / 2;
        return new Grid(cx + main.getStepX() * far, cz + main.getStepZ() * far, y, main);
    }

    // lado da frente de uma planta: o do bloco Entrada, ou o sul
    static Direction front(Blueprint plan) {
        for (Blueprint.Piece p : plan.pieces()) {
            if (Marker.of(p.state()) == Marker.ENTRANCE) {
                int[] left = {plan.sizeZ() - 1 - p.pos().getZ(), p.pos().getZ(), plan.sizeX() - 1 - p.pos().getX(), p.pos().getX()};
                Direction[] side = {Direction.SOUTH, Direction.NORTH, Direction.EAST, Direction.WEST};
                int best = 0;
                for (int i = 1; i < 4; i++) {
                    if (left[i] < left[best]) {
                        best = i;
                    }
                }

                return side[best];
            }
        }

        return Direction.SOUTH;
    }

    private static Rotation turn(Direction from, Direction to) {
        for (Rotation r : Rotation.values()) {
            if (r.rotate(from) == to) {
                return r;
            }
        }

        return Rotation.NONE;
    }

    // cidade nova

    // construções com que a cidade já nasce (as outras ela constrói sozinha depois)
    static List<String> starting(RandomSource random, int houses) {
        List<String> out = new ArrayList<>(List.of(SQUARE, Levels.HUT, "warehouse", MARKET));
        // a fazenda e a madeireira são as maiores: escolhem lugar antes do resto
        for (int i = 0; i < houses; i++) {
            if (i == 2) {
                out.add(Job.FAZENDEIRO.blockId);
                out.add(Job.LENHADOR.blockId);
            }

            out.add(Levels.HOUSE);
        }

        if (houses <= 2) {
            out.add(Job.FAZENDEIRO.blockId);
            out.add(Job.LENHADOR.blockId);
        }

        List<String> extra = new ArrayList<>(List.of(Job.GUARDA.blockId, Job.FERREIRO.blockId, Job.ESTALAJADEIRO.blockId, Job.ARTESAO.blockId,
            Job.CURANDEIRO.blockId, Job.MINERADOR.blockId));
        int n = 3 + random.nextInt(2);
        for (int i = 0; i < n; i++) {
            out.add(extra.remove(random.nextInt(extra.size())));
        }

        if (random.nextBoolean()) {
            out.add(PARK);
        }

        if (Compat.cobblemon()) {
            out.add(Job.NURSE.blockId);
        }

        out.add(Job.PORTEIRO.blockId);
        return out;
    }

    /**
     * Cidade inteira, com a City Hall primeiro, ou vazia se nem ela couber. Experimenta a praça em alguns pontos perto de
     * center e a rua principal nos quatro lados, e fica com o traçado em que mais coisas couberam.
     */
    static List<Placed> plan(MinecraftServer server, BlockPos center, Ground ground, RandomSource random, List<String> all, int reach) {
        List<String> wanted = all.stream().filter(k -> CityPlans.get(server, k, 1, "oak", Rotation.NONE) != null).toList();
        List<Placed> best = new ArrayList<>();
        int bestScore = 0;
        int tries = 0;
        int first = random.nextInt(4);
        for (int r = 0; r <= reach; r += 12) {
            int steps = r == 0 ? 1 : 6;
            double turn = random.nextDouble() * Math.PI * 2;
            for (int a = 0; a < steps; a++) {
                int cx = center.getX() + (int)Math.round(Math.cos(turn + 2 * Math.PI * a / steps) * r);
                int cz = center.getZ() + (int)Math.round(Math.sin(turn + 2 * Math.PI * a / steps) * r);
                for (int d = 0; d < 4; d++) {
                    Direction main = Direction.from2DDataValue(first + d);
                    Placed hall = hall(server, cx, cz, main, ground);
                    if (hall == null) {
                        continue;
                    }

                    List<Placed> out = new ArrayList<>();
                    out.add(hall);
                    int aligned = around(server, ground, random, wanted, out);
                    // vale mais o que ficou nas ruas e na altura da praça
                    int uneven = out.stream().mapToInt(p -> Math.abs(p.ground - hall.ground)).sum();
                    boolean square = out.stream().anyMatch(p -> p.block.equals(SQUARE) && p.overlaps(gridX(hall, main), gridZ(hall, main), 1, 1, 0));
                    int score = out.size() + 2 * aligned + (square ? 8 : 0) - uneven / 4 + (Cities.enough(out, false) ? 100 : 0);
                    if (score > bestScore) {
                        bestScore = score;
                        best = out;
                    }

                    if (aligned >= wanted.size() && uneven <= 2 * out.size() || ++tries >= 18 && bestScore > 100) {
                        return best;
                    }
                }
            }
        }

        return best;
    }

    private static int gridX(Placed hall, Direction main) {
        return beside(Footprints.Rect.of(hall.origin, hall.sizeX, hall.sizeZ), 0, main).x;
    }

    private static int gridZ(Placed hall, Direction main) {
        return beside(Footprints.Rect.of(hall.origin, hall.sizeX, hall.sizeZ), 0, main).z;
    }

    // desnível médio entre as construções e a City Hall
    static double uneven(List<Placed> placed) {
        return placed.isEmpty() ? 0 : placed.stream().mapToInt(p -> Math.abs(p.ground - placed.get(0).ground)).average().orElse(0);
    }

    // City Hall de costas pro fim da cidade, olhando pra uma praça com o meio em x, z
    private static Placed hall(MinecraftServer server, int x, int z, Direction main, Ground ground) {
        Blueprint base = CityPlans.get(server, Levels.HALL, 1, "oak", Rotation.NONE);
        if (base == null) {
            return null;
        }

        Rotation rotation = turn(front(base), main);
        Blueprint plan = CityPlans.get(server, Levels.HALL, 1, "oak", rotation);
        int wide = main.getAxis() == Direction.Axis.X ? plan.sizeZ() : plan.sizeX();
        int deep = main.getAxis() == Direction.Axis.X ? plan.sizeX() : plan.sizeZ();
        Footprints.Rect r = new Grid(x, z, 0, main).rect(-PLAZA - deep, -PLAZA - 1, -(wide / 2), wide - 1 - wide / 2);
        Integer g = ground.fit(r.x0(), r.z0(), plan.sizeX(), plan.sizeZ());
        return g == null ? null : new Placed(Levels.HALL, rotation, new BlockPos(r.x0(), g - plan.ground(), r.z0()), plan.sizeX(), plan.sizeY(), plan.sizeZ(), g, 0);
    }

    // Acrescenta em out as construções pedidas, no traçado da City Hall, que é a primeira de out. Devolve quantas ficaram nas ruas
    private static int around(MinecraftServer server, Ground ground, RandomSource random, List<String> wanted, List<Placed> out) {
        Placed hall = out.get(0);
        Grid grid = grid(server, hall);
        int aligned = 0;
        // cada casa de um modelo, para vizinhas não saírem iguais
        int model = random.nextInt(CityPlans.HOUSES);
        for (String block : wanted) {
            Blueprint base = CityPlans.get(server, block, 1, "oak", Rotation.NONE);
            Spot spot = find(grid, block, front(base), base.sizeX(), base.sizeZ(), free(out, ground), random);
            if (spot != null) {
                out.add(block.equals(Levels.HOUSE) ? placed(block, base, spot).as(model++ % CityPlans.HOUSES) : placed(block, base, spot));
                aligned += spot.aligned ? 1 : 0;
            }
        }

        return aligned;
    }

    static Grid grid(MinecraftServer server, Placed hall) {
        Blueprint base = CityPlans.get(server, Levels.HALL, 1, "oak", Rotation.NONE);
        return beside(Footprints.Rect.of(hall.origin, hall.sizeX, hall.sizeZ), hall.ground, hall.rotation.rotate(front(base)));
    }

    private static Ground free(List<Placed> out, Ground ground) {
        return (x0, z0, sx, sz) -> out.stream().anyMatch(o -> o.overlaps(x0, z0, sx, sz, GAP)) ? null : ground.fit(x0, z0, sx, sz);
    }

    private static Placed placed(String block, Blueprint base, Spot spot) {
        return new Placed(block, spot.rotation, new BlockPos(spot.x0, spot.ground - base.ground(), spot.z0), spot.sizeX, base.sizeY(), spot.sizeZ, spot.ground, 0);
    }

    // lugar para mais uma construção da Vila Clássica na cidade que está sendo montada em out, ou null
    static Placed add(MinecraftServer server, String block, Ground ground, RandomSource random, List<Placed> out) {
        return place(server, grid(server, out.get(0)), block, free(out, ground), random);
    }

    // lugar pra uma construção da Vila Clássica, ou null
    static Placed place(MinecraftServer server, Grid grid, String block, Ground ground, RandomSource random) {
        Blueprint base = CityPlans.get(server, block, 1, "oak", Rotation.NONE);
        Spot spot = base == null ? null : find(grid, block, front(base), base.sizeX(), base.sizeZ(), ground, random);
        return spot == null ? null : placed(block, base, spot);
    }

    // achar lugar

    // um lugar possível, com a nota dele (menor = melhor)
    private record Lot(Footprints.Rect rect, Direction front, double score) {
    }

    /**
     * Melhor lugar pra uma construção com a frente em front e tamanho sizeX por sizeZ: primeiro alinhado às ruas, no
     * bairro dela; se nada servir, em qualquer canto livre da cidade.
     */
    static Spot find(Grid grid, String key, Direction front, int sizeX, int sizeZ, Ground ground, RandomSource random) {
        boolean turned = front.getAxis() == Direction.Axis.X;
        int wide = turned ? sizeZ : sizeX;
        int deep = turned ? sizeX : sizeZ;
        boolean gate = key.equals(Job.PORTEIRO.blockId);
        List<Footprints.Rect> keep = new ArrayList<>(grid.streets(STREET));
        if (!key.equals(SQUARE)) {
            keep.add(grid.plaza());
        }

        if (gate) {
            // o portão fica em cima da rua
            keep.remove(1);
            keep.remove(0);
        } else if (key.equals(SQUARE)) {
            keep.clear();
        } else {
            // vaga do portão, no fim da rua principal
            keep.add(grid.rect(SECOND + FRONT + 1, MAIN_END + 10, -10, 10));
        }

        List<Lot> lots = lots(grid, key, wide, deep, random);
        lots.sort(Comparator.comparingDouble(Lot::score));
        Spot best = null;
        double bestScore = Double.MAX_VALUE;
        for (Lot lot : lots) {
            if (lot.score >= bestScore) {
                break;
            }

            Integer g = fit(lot.rect, keep, ground);
            if (g != null && Math.abs(g - grid.y) <= STEP) {
                double score = lot.score + 1.5 * Math.abs(g - grid.y);
                if (score < bestScore) {
                    bestScore = score;
                    best = new Spot(lot.rect.x0(), lot.rect.z0(), lot.rect.x1() - lot.rect.x0() + 1, lot.rect.z1() - lot.rect.z0() + 1, turn(front, lot.front), g, true);
                }
            }
        }

        if (best == null && key.equals(SQUARE)) {
            // o meio da cidade não serve (morro, água): a praça vai pra uma das ruas, como os outros locais públicos
            Spot other = find(grid, PARK, front, sizeX, sizeZ, ground, random);
            return other == null ? null : new Spot(other.x0, other.z0, other.sizeX, other.sizeZ, other.rotation, other.ground, false);
        }

        return best != null ? best : loose(grid, gate, front, wide, deep, keep, ground);
    }

    private static Integer fit(Footprints.Rect r, List<Footprints.Rect> keep, Ground ground) {
        return keep.stream().anyMatch(r::overlaps) ? null : ground.fit(r.x0(), r.z0(), r.x1() - r.x0() + 1, r.z1() - r.z0() + 1);
    }

    private static List<Lot> lots(Grid grid, String key, int wide, int deep, RandomSource random) {
        List<Lot> out = new ArrayList<>();
        Direction main = grid.main;
        Direction side = main.getClockWise();
        int a = wide / 2;
        int b = wide - 1 - a;
        if (key.equals(SQUARE)) {
            int d = deep / 2;
            // a frente da praça olha pra City Hall
            out.add(new Lot(grid.rect(-d, deep - 1 - d, -a, b), main.getOpposite(), 0));
            return out;
        }

        if (key.equals(Job.PORTEIRO.blockId)) {
            for (int i = 0; i <= 14; i += 2) {
                int f = SECOND + FRONT + 3 + i;
                out.add(new Lot(grid.rect(f, f + deep - 1, -a, b), main.getOpposite(), Math.abs(i - 8)));
                for (int sign : new int[]{1, -1}) {
                    int s = sign * (CROSS_END - 14 + i);
                    out.add(new Lot(grid.rect(-a, b, s, s + sign * (deep - 1)), sign > 0 ? side.getOpposite() : side, 60 + i));
                }
            }

            return out;
        }

        for (int back = 0; back <= 8; back += 2) {
            int near = FRONT + back;
            for (int sign : new int[]{1, -1}) {
                // rua principal: dos dois lados, de frente para ela
                for (int f = PLAZA + 1 + a; f + b <= MAIN_END; f += 2) {
                    Footprints.Rect r = grid.rect(f - a, f + b, sign * near, sign * (near + deep - 1));
                    out.add(new Lot(r, sign > 0 ? side.getOpposite() : side, score(key, f, near + deep / 2.0, false) + back * 2 + random.nextDouble() * 3));
                }

                // ruas de lado: a da praça e a segunda
                for (int along : new int[]{1, -1}) {
                    for (int s = PLAZA + 1 + a; s + b <= CROSS_END; s += 2) {
                        Footprints.Rect r = grid.rect(sign * near, sign * (near + deep - 1), along * s - a, along * s + b);
                        out.add(new Lot(r, sign > 0 ? main.getOpposite() : main, score(key, near + deep / 2.0, s, false) + back * 2 + random.nextDouble() * 3));
                    }

                    for (int s = STREET + 2 + a; s + b <= SECOND_END; s += 2) {
                        Footprints.Rect r = grid.rect(SECOND + sign * near, SECOND + sign * (near + deep - 1), along * s - a, along * s + b);
                        double f = SECOND + sign * (near + deep / 2.0);
                        out.add(new Lot(r, sign > 0 ? main.getOpposite() : main, score(key, f, s, true) + back * 2 + random.nextDouble() * 3));
                    }
                }
            }
        }

        return out;
    }

    // nota do bairro: f e s = distância até o meio da praça pra frente e para o lado
    private static double score(String key, double f, double s, boolean second) {
        double r = Math.sqrt(f * f + s * s);
        if (key.equals(Levels.HOUSE)) {
            // casas: nas ruas, deixando a volta da praça pro comércio
            return r + (r < 34 ? 25 : 0) - (second ? 8 : 0);
        } else if (key.equals(Job.FAZENDEIRO.blockId) || key.equals(Job.LENHADOR.blockId) || key.equals(Job.MINERADOR.blockId) || key.equals(Job.APRICORN.blockId)) {
            // terrenos grandes: nas pontas
            return Math.abs(r - 66) + (r < 45 ? 30 : 0);
        } else if (key.equals(Job.GUARDA.blockId) || key.equals(Job.FERREIRO.blockId)) {
            return Math.abs(r - 50) + (r < 34 ? 15 : 0) + (second ? 0 : 4);
        } else if (key.equals(Levels.HUT) || key.equals(PARK)) {
            return r + (r < 30 ? 8 : 0);
        }

        // armazém, estalagem, mercado, enfermaria, oficina e outros locais públicos: o mais perto da praça
        return r + (second ? 12 : 0);
    }

    // sem lugar nas ruas: em círculos, do mais perto pro mais longe, de frente para a praça
    private static Spot loose(Grid grid, boolean gate, Direction front, int wide, int deep, List<Footprints.Rect> keep, Ground ground) {
        for (int r = gate ? GATE : 24; r <= 78; r += 4) {
            int steps = Math.max(8, (int)(2 * Math.PI * r / 6));
            for (int a = 0; a < steps; a++) {
                double ang = 2 * Math.PI * a / steps;
                int dx = (int)Math.round(Math.cos(ang) * r);
                int dz = (int)Math.round(Math.sin(ang) * r);
                Direction to = Math.abs(dx) > Math.abs(dz) ? (dx > 0 ? Direction.WEST : Direction.EAST) : (dz > 0 ? Direction.NORTH : Direction.SOUTH);
                boolean turned = to.getAxis() == Direction.Axis.X;
                int sx = turned ? deep : wide;
                int sz = turned ? wide : deep;
                int x0 = grid.x + dx - sx / 2;
                int z0 = grid.z + dz - sz / 2;
                Integer g = fit(new Footprints.Rect(x0, z0, x0 + sx - 1, z0 + sz - 1), keep, ground);
                if (g != null && Math.abs(g - grid.y) <= STEP) {
                    return new Spot(x0, z0, sx, sz, turn(front, to), g, false);
                }
            }
        }

        return null;
    }
}
