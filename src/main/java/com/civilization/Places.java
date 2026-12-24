package com.civilization;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Random;
import java.util.UUID;
import net.minecraft.ChatFormatting;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.core.particles.ParticleTypes;
import net.minecraft.network.chat.MutableComponent;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.Mob;
import net.minecraft.world.level.block.StairBlock;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.block.state.properties.Half;

/**
 * Locais públicos (Praça, Mercado, Taverna, Biblioteca e Parque): na hora de lazer os moradores vão até lá, sentam
 * nos bancos e nas cadeiras, conversam mais e ficam mais felizes. Quem trabalha tem uma pausa no almoço ou no fim
 * da tarde; quem está sem emprego passeia o dia todo. À noite, na invasão ou com monstro perto ninguém fica na rua.
 */
final class Places {
    static final List<Job> ALL = List.of(Job.PRACA, Job.MERCADO, Job.TAVERNA, Job.BIBLIOTECA, Job.PARQUE);
    private static final long SCAN_EVERY = 20L * 30L;

    // bancos ja achados de cada construção (não salvo)
    private record Scan(BlockPos pivot, long at, List<BlockPos> seats) {
    }

    private static final Map<String, Scan> SEATS = new HashMap<>();

    private Places() {
    }

    static boolean ready(VillageData.Village village, Job job) {
        return village.works.containsKey(job) && village.built.contains(job.blockId);
    }

    static int count(VillageData.Village village) {
        int n = 0;
        for (Job job : ALL) {
            if (ready(village, job)) {
                n++;
            }
        }

        return n;
    }

    static boolean resting(VillageData.Resident res) {
        return res.leisure != null;
    }

    // bancos

    // degrau que serve de assento: de pé (não de cabeça pra baixo) e reto
    static boolean chair(BlockState state) {
        return state.getBlock() instanceof StairBlock && state.getValue(StairBlock.HALF) == Half.BOTTOM;
    }

    // para que lado olha quem senta (o encosto do degrau fica atrás)
    static Direction looks(BlockState state) {
        return state.getValue(StairBlock.FACING).getOpposite();
    }

    // bancos e cadeiras da construção: degraus com espaço em cima e chão livre na frente, que não são escada nem telhado
    static List<BlockPos> seats(ServerLevel level, VillageData.Village village, Job job) {
        BlockPos pivot = village.works.get(job);
        if (pivot == null) {
            return List.of();
        }

        String key = village.id + job.blockId;
        long now = level.getGameTime();
        Scan old = SEATS.get(key);
        if (old != null && old.pivot.equals(pivot) && now >= old.at && now - old.at < SCAN_EVERY) {
            return old.seats;
        }

        BoxArea box = null;
        for (BoxArea b : village.buildings) {
            if (b.contains(pivot)) {
                box = b;
            }
        }

        List<BlockPos> out = new ArrayList<>();
        BlockPos min = box == null ? pivot.offset(-10, -1, -10) : box.min();
        BlockPos max = box == null ? pivot.offset(10, 5, 10) : box.max();
        for (BlockPos p : BlockPos.betweenClosed(new BlockPos(min.getX(), pivot.getY() - 1, min.getZ()),
            new BlockPos(max.getX(), Math.min(max.getY(), pivot.getY() + 5), max.getZ()))) {
            if (level.isLoaded(p) && usable(level, p)) {
                out.add(p.immutable());
            }
        }

        SEATS.put(key, new Scan(pivot, now, List.copyOf(out)));
        return out;
    }

    private static boolean usable(ServerLevel level, BlockPos p) {
        BlockState s = level.getBlockState(p);
        if (!chair(s) || !level.getBlockState(p.above()).getCollisionShape(level, p.above()).isEmpty()) {
            return false;
        }

        if (approach(level, p, looks(s)) == null) {
            return false;
        }

        Pathfinder.Terrain terrain = Walking.terrain(level, null);
        // degrau de escada: atrás dele dá pra subir e continuar andando
        BlockPos back = p.relative(looks(s).getOpposite());
        return !Pathfinder.standable(terrain, back.getX(), back.getY() + 1, back.getZ());
    }

    // de onde se senta e para onde se levanta: na frente do assento ou, se houver uma mesa ali, do lado
    static BlockPos approach(ServerLevel level, BlockPos seat, Direction looks) {
        Pathfinder.Terrain terrain = Walking.terrain(level, null);
        for (Direction d : new Direction[]{looks, looks.getClockWise(), looks.getCounterClockWise(), looks.getOpposite()}) {
            BlockPos p = seat.relative(d);
            if (!terrain.stair(p.getX(), p.getY(), p.getZ()) && Pathfinder.standable(terrain, p.getX(), p.getY(), p.getZ())) {
                return p;
            }
        }

        return null;
    }

    private static boolean taken(ServerLevel level, VillageData.Village village, BlockPos seat, UUID who) {
        for (VillageData.Resident r : village.residents) {
            if (seat.equals(r.seat) && !r.id.equals(who)) {
                return true;
            }
        }

        for (Travelers.Guest g : village.guests) {
            if (seat.equals(g.seat) && !g.who.id.equals(who)) {
                return true;
            }
        }

        return false;
    }

    // um banco livre da construção, sorteado; null se estiver tudo ocupado
    static BlockPos freeSeat(ServerLevel level, VillageData.Village village, Job job, UUID who, Random random) {
        List<BlockPos> free = new ArrayList<>();
        for (BlockPos p : seats(level, village, job)) {
            if (!taken(level, village, p, who)) {
                free.add(p);
            }
        }

        return free.isEmpty() ? null : free.get(random.nextInt(free.size()));
    }

    // Vai até o banco e senta. Devolve false se o banco não serve mais
    static boolean sit(ServerLevel level, Mob body, BlockPos seat) {
        if (body.getVehicle() instanceof SeatEntity) {
            if (seat.equals(seated(body))) {
                return true;
            }

            stand(body);
        }

        BlockState s = level.getBlockState(seat);
        if (!chair(s)) {
            return false;
        }

        BlockPos front = approach(level, seat, looks(s));
        if (front == null) {
            return false;
        }

        if (body.blockPosition().distManhattan(front) > 1 && !body.blockPosition().equals(seat)) {
            Walking.go(body, front, null);
            return true;
        }

        // já tem alguém neste banco (de antes de o mundo ser recarregado)
        if (!level.getEntitiesOfClass(SeatEntity.class, new net.minecraft.world.phys.AABB(seat), e -> e.isVehicle()).isEmpty()) {
            return false;
        }

        Walking.stop(body);
        SeatEntity chair = Registry.SEAT.get().create(level);
        if (chair == null) {
            return false;
        }

        chair.place(seat, looks(s));
        level.addFreshEntity(chair);
        body.startRiding(chair, true);
        return true;
    }

    // o banco onde já está sentado (o mundo salva quem estava sentado); null se estiver em pé
    static BlockPos seated(Entity body) {
        return body.getVehicle() instanceof SeatEntity seat ? seat.blockPosition() : null;
    }

    // levanta do banco (não faz nada se estiver em pé)
    static void stand(Entity body) {
        if (body.getVehicle() instanceof SeatEntity seat) {
            body.stopRiding();
            seat.discard();
        }
    }

    // hora de lazer

    private static boolean serves(Job job) {
        return switch (job) {
            case GUARDA, CURANDEIRO, NURSE, MERCADO, TAVERNA -> true;
            default -> false;
        };
    }

    private static void end(VillageData.Resident res, Mob body, long now) {
        if (res.leisure != null) {
            res.leisure = null;
            res.seat = null;
            res.leisureSpot = null;
            res.leisureNext = now + 2400;
            stand(body);
        } else if (body.getVehicle() instanceof SeatEntity) {
            stand(body);
        }
    }

    // Uma vez por segundo. true = o morador está no lazer e quem cuida de onde ele fica é aqui
    static boolean leisure(ServerLevel level, VillageData.Village village, int index, ResidentEntity body, boolean busy) {
        VillageData.Resident res = village.residents.get(index);
        long now = level.getGameTime();
        long time = level.getDayTime() % 24000L;
        if (busy || Psycho.busy(res) || Romance.busy(res) || Life.busy(res) || time < 500L || time > 12600L || res.scared || res.wounded || res.guardTarget != null || res.escortOf != null
            || serves(res.job) || res.hunger <= 2 || Invasions.INSTANCE.active(village)
            || res.leisure != null && (now >= res.leisureUntil || !ready(village, res.leisure))) {
            end(res, body, now);
            return false;
        }

        Random random = new Random(level.getRandom().nextLong());
        if (res.leisure == null) {
            if (now < res.leisureNext && res.leisureNext - now < 24000L || !starts(res, time, random)) {
                end(res, body, now);
                return false;
            }

            Job place = pick(village, res, time, random);
            if (place == null) {
                return false;
            }

            res.leisure = place;
            res.leisureUntil = now + (900 + random.nextInt(900)) * (res.personality == Personality.LAZY ? 3 : 2) / 2;
            res.seat = random.nextInt(4) == 0 ? null : freeSeat(level, village, place, res.id, random);
            res.leisureSpot = null;
        }

        res.leisureLast = now;
        if (Life.still(res)) {
            return true;
        }

        if (res.seat != null) {
            if (!sit(level, body, res.seat)) {
                res.seat = null;
            }

            return true;
        }

        // em pé: circula pelo lugar, trocando de ponto de vez em quando
        if (res.leisureSpot == null || body.blockPosition().distManhattan(res.leisureSpot) <= 1 && random.nextInt(12) == 0) {
            BlockPos spot = Spots.find(level, village, village.works.get(res.leisure), 1, res.leisure == Job.PRACA || res.leisure == Job.PARQUE ? 8 : 5, random, true);
            if (spot == null) {
                end(res, body, now);
                return false;
            }

            res.leisureSpot = spot;
        }

        if (body.blockPosition().distManhattan(res.leisureSpot) > 1) {
            Walking.go(body, res.leisureSpot, null);
        }

        return true;
    }

    // hora de começar uma pausa? Quem trabalha para no almoço ou no fim da tarde; os outros, a qualquer hora do dia
    private static boolean starts(VillageData.Resident res, long time, Random random) {
        // o preguiçoso arruma pausa com mais facilidade; o trabalhador quase não para
        int odds = res.personality == Personality.LAZY ? 20 : (res.personality == Personality.DILIGENT ? 90 : 45);
        if (res.job == Job.NONE) {
            return random.nextInt(40) == 0;
        }

        return (time >= 5000L && time < 7500L || time >= 9800L && time < 12000L) && random.nextInt(odds) == 0;
    }

    private static Job pick(VillageData.Village village, VillageData.Resident res, long time, Random random) {
        boolean evening = time >= 9500L;
        int total = 0;
        int[] weights = new int[ALL.size()];
        for (int i = 0; i < ALL.size(); i++) {
            Job job = ALL.get(i);
            if (!ready(village, job)) {
                continue;
            }

            weights[i] = switch (job) {
                case PRACA -> 4;
                case PARQUE -> res.child() ? 8 : 2;
                case MERCADO -> evening ? 1 : 3;
                case TAVERNA -> res.child() ? 0 : (evening ? 6 : 1);
                case BIBLIOTECA -> Stats.get(res, Stats.INTELLIGENCE) >= 12 ? 3 : 2;
                default -> 0;
            };
            total += weights[i];
        }

        int roll = total == 0 ? -1 : random.nextInt(total);
        for (int i = 0; i < weights.length && roll >= 0; i++) {
            roll -= weights[i];
            if (roll < 0) {
                return ALL.get(i);
            }
        }

        return null;
    }

    // quem está na construção agora (pra mensagem de quem clica no bloco)
    static MutableComponent describe(ServerLevel level, VillageData.Village village, Job job) {
        int people = 0;
        for (VillageData.Resident r : village.residents) {
            if (r.leisure == job) {
                people++;
            }
        }

        return job == Job.PRACA
            ? Lang.tr("msg.plaza_now", people, village.guests.size(), Travelers.room(village), seats(level, village, job).size())
            : Lang.tr("msg.place_now", job.place(), people, seats(level, village, job).size());
    }

    // biblioteca

    // uma vez por dia de jogo o bibliotecário ensina um visitante: +1 no atributo mais fraco, até 10 + 2 por nível da Biblioteca
    static boolean teach(ServerLevel level, VillageData.Village village) {
        long day = level.getDayTime() / 24000L;
        if (village.taughtDay == day) {
            return false;
        }

        int cap = Math.min(Social.MAX_ATTR, 10 + 2 * Math.max(1, Levels.of(village, Job.BIBLIOTECA)));
        BlockPos at = village.works.get(Job.BIBLIOTECA);
        for (VillageData.Resident r : village.residents) {
            if (r.leisure != Job.BIBLIOTECA || !(VillageManager.entity(level, r.entityId) instanceof Mob body) || !body.blockPosition().closerThan(at, 14.0)) {
                continue;
            }

            int weak = 0;
            for (int i = 1; i < r.attrs.length; i++) {
                if (r.attrs[i] < r.attrs[weak]) {
                    weak = i;
                }
            }

            if (r.attrs[weak] >= cap) {
                continue;
            }

            r.attrs[weak]++;
            village.taughtDay = day;
            level.sendParticles(ParticleTypes.ENCHANT, body.getX(), body.getEyeY() + 0.6, body.getZ(), 20, 0.4, 0.3, 0.4, 0.2);
            VillageManager.tellAll(level.getServer(), village, Lang.tr("msg.library_taught", r.fullName(), Social.attrName(weak), r.attrs[weak]), ChatFormatting.AQUA);
            return true;
        }

        return false;
    }
}
