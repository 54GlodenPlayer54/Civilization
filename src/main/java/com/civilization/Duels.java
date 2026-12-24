package com.civilization;

import com.cobblemon.mod.common.CobblemonEntities;
import com.cobblemon.mod.common.CobblemonSounds;
import com.cobblemon.mod.common.api.Priority;
import com.cobblemon.mod.common.api.battles.interpreter.BattleMessage;
import com.cobblemon.mod.common.api.battles.model.PokemonBattle;
import com.cobblemon.mod.common.api.battles.model.actor.AIBattleActor;
import com.cobblemon.mod.common.api.battles.model.actor.ActorType;
import com.cobblemon.mod.common.api.battles.model.actor.EntityBackedBattleActor;
import com.cobblemon.mod.common.api.battles.model.ai.BattleAI;
import com.cobblemon.mod.common.api.drop.DropTable;
import com.cobblemon.mod.common.api.events.CobblemonEvents;
import com.cobblemon.mod.common.api.events.pokeball.PokeBallCaptureCalculatedEvent;
import com.cobblemon.mod.common.api.moves.MoveTemplate;
import com.cobblemon.mod.common.api.moves.Moves;
import com.cobblemon.mod.common.api.net.NetworkPacket;
import com.cobblemon.mod.common.api.pokeball.PokeBalls;
import com.cobblemon.mod.common.api.pokeball.catching.CaptureContext;
import com.cobblemon.mod.common.battles.BattleFormat;
import com.cobblemon.mod.common.battles.BattleRegistry;
import com.cobblemon.mod.common.battles.BattleSide;
import com.cobblemon.mod.common.battles.ForcePassActionResponse;
import com.cobblemon.mod.common.battles.SuccessfulBattleStart;
import com.cobblemon.mod.common.battles.actor.PokemonBattleActor;
import com.cobblemon.mod.common.battles.ai.RandomBattleAI;
import com.cobblemon.mod.common.battles.ai.StrongBattleAI;
import com.cobblemon.mod.common.battles.pokemon.BattlePokemon;
import com.cobblemon.mod.common.entity.pokeball.EmptyPokeBallEntity;
import com.cobblemon.mod.common.entity.pokemon.PokemonEntity;
import com.cobblemon.mod.common.net.messages.client.battle.BattleApplyPassResponsePacket;
import com.cobblemon.mod.common.net.messages.client.battle.BattleInitializePacket;
import com.cobblemon.mod.common.net.messages.client.battle.BattleMessagePacket;
import com.cobblemon.mod.common.net.messages.client.battle.BattleMusicPacket;
import com.cobblemon.mod.common.pokemon.Pokemon;
import com.cobblemon.mod.common.pokemon.properties.UncatchableProperty;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Random;
import java.util.Set;
import java.util.UUID;
import kotlin.Unit;
import net.minecraft.core.BlockPos;
import net.minecraft.core.particles.ParticleTypes;
import net.minecraft.network.chat.Component;
import net.minecraft.network.chat.MutableComponent;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.sounds.SoundSource;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.level.ClipContext;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.HitResult;
import net.minecraft.world.phys.Vec3;

/**
 * Batalhas dos moradores (só com Cobblemon), com o mesmo motor de batalha dos jogadores: um morador contra outro ou contra
 * um Pokémon selvagem, que ele tenta capturar jogando Poké Bolas de verdade. Os outros moradores vêm assistir, e o jogador
 * também pode: é só clicar em quem está lutando (ou usar /civilization watch).
 */
final class Duels {
    private static final String TAG = "civilization_duelo";
    private static final int MOST_VILLAGE = 2;
    private static final int MOST = 4;
    private static final int CROWD = 6;
    private static final int BALLS = 5;
    private static final Set<String> BANNED = Set.of("legendary", "mythical", "ultra_beast", "paradox", "restricted", "sub_legendary");
    private static final List<Duel> DUELS = new ArrayList<>();

    private enum Phase {
        WALK,
        FIGHT,
        END
    }

    /** Um Pokémon na batalha: {@code mate} nulo = o parceiro principal. */
    private record Fighter(VillageData.Mate mate, Pokemon pokemon) {
    }

    private static final class Side {
        final VillageData.Resident res;
        final List<Fighter> team = new ArrayList<>();
        BlockPos spot;
        Trainer actor;
        boolean won;

        Side(VillageData.Resident res) {
            this.res = res;
        }
    }

    private static final class Duel {
        final ServerLevel level;
        final VillageData.Village village;
        final Side a;
        // nulo = contra um Pokémon selvagem
        final Side b;
        final PokemonEntity wild;
        final boolean capture;
        final int size;
        Phase phase = Phase.WALK;
        long since;
        PokemonBattle battle;
        EmptyPokeBallEntity ball;
        long thrownAt;
        long caughtAt;
        int thrown;
        boolean caught;
        final Set<UUID> watchers = new HashSet<>();
        final Set<UUID> fainted = new HashSet<>();
        final Map<UUID, BattleMessage> said = new HashMap<>();
        final Map<VillageData.Resident, BlockPos> crowd = new HashMap<>();

        Duel(ServerLevel level, VillageData.Village village, Side a, Side b, PokemonEntity wild, boolean capture, int size) {
            this.level = level;
            this.village = village;
            this.a = a;
            this.b = b;
            this.wild = wild;
            this.capture = capture;
            this.size = size;
            this.since = level.getGameTime();
        }

        List<Side> sides() {
            return this.b == null ? List.of(this.a) : List.of(this.a, this.b);
        }

        Vec3 middle() {
            Vec3 one = Vec3.atBottomCenterOf(this.a.spot);
            Vec3 two = this.b != null ? Vec3.atBottomCenterOf(this.b.spot) : this.wild.position();
            return one.add(two).scale(0.5);
        }
    }

    // o morador como treinador numa batalha do Cobblemon
    private static final class Trainer extends AIBattleActor implements EntityBackedBattleActor<ResidentEntity> {
        private final Duel duel;
        private final Side side;
        private final ResidentEntity body;
        private final Vec3 at;
        long decideAt;

        Trainer(Duel duel, Side side, ResidentEntity body, List<BattlePokemon> team, BattleAI ai) {
            super(body.getUUID(), team, ai);
            this.duel = duel;
            this.side = side;
            this.body = body;
            this.at = body.position();
        }

        @Override
        public ResidentEntity getEntity() {
            return this.body;
        }

        @Override
        public Vec3 getInitialPos() {
            return this.at;
        }

        @Override
        public MutableComponent getName() {
            return Names.show(this.side.res.fullName());
        }

        @Override
        public MutableComponent nameOwned(String name) {
            return Component.translatable("cobblemon.battle.owned_pokemon", this.getName(), name);
        }

        @Override
        public ActorType getType() {
            return ActorType.NPC;
        }

        // na vez dele: com o selvagem cansado, joga uma Poké Bola em vez de atacar
        @Override
        public void onChoiceRequested() {
            if (this.duel.capture && this.duel.ball == null && this.duel.thrown < BALLS && this.canFitForcedAction() && ready(this.duel)) {
                this.duel.thrownAt = this.duel.level.getGameTime() + 14L;
                return;
            }

            // o Cobblemon trava se um lado responde antes de o outro receber a vez: pensa um pouco e escolhe depois (ver command)
            this.decideAt = this.duel.level.getGameTime() + 10L + this.duel.level.getRandom().nextInt(14);
        }

        void attack() {
            this.decideAt = 0L;
            if (this.getMustChoose() && this.getRequest() != null) {
                super.onChoiceRequested();
            }
        }

        @Override
        public void sendUpdate(NetworkPacket<?> packet) {
            super.sendUpdate(packet);
            if (packet instanceof BattleApplyPassResponsePacket) {
                // a bola acertou: a vez dele já foi usada
                this.setActionResponses(List.of(new ForcePassActionResponse()));
            }
        }

        @Override
        public void awardExperience(BattlePokemon pokemon, int experience) {
            if (experience > 0 && pokemon.getEffectedPokemon().getLevel() < Config.POKEMON_LEVEL_CAP.get()) {
                pokemon.getEffectedPokemon().addExperience(Partner.SOURCE, experience);
            }
        }
    }

    private Duels() {
    }

    static void init() {
        CobblemonEvents.POKE_BALL_CAPTURE_CALCULATED.subscribe(Priority.NORMAL, Duels::onCapture);
    }

    // chance das bolas dos moradores: melhora a cada tentativa, pra batalha não durar para sempre
    private static void onCapture(PokeBallCaptureCalculatedEvent event) {
        for (Duel d : DUELS) {
            if (d.ball == event.getPokeBallEntity()) {
                int chance = 35 + 20 * d.thrown;
                boolean ok = d.level.getRandom().nextInt(100) < chance;
                event.setCaptureResult(ok ? new CaptureContext(4, true, false) : new CaptureContext(d.level.getRandom().nextInt(3), false, false));
            }
        }
    }

    // consultas

    static boolean fighting(VillageData.Resident res) {
        return find(res) != null;
    }

    private static Duel find(VillageData.Resident res) {
        for (Duel d : DUELS) {
            if (d.a.res == res || d.b != null && d.b.res == res) {
                return d;
            }
        }

        return null;
    }

    static int count(VillageData.Village village) {
        return (int)DUELS.stream().filter(d -> d.village == village).count();
    }

    static boolean room(VillageData.Village village) {
        return DUELS.size() < MOST && count(village) < MOST_VILLAGE;
    }

    // Pokémon mandado pra uma batalha: marca enquanto ela dura e não deixa voltar do disco depois
    static boolean allowed(Entity entity) {
        if (!(entity instanceof PokemonEntity pk) || entity.getPersistentData().contains("civilization_morador")) {
            return true;
        }

        boolean mine = false;
        for (Duel d : DUELS) {
            for (Side s : d.sides()) {
                mine |= s.team.stream().anyMatch(f -> f.pokemon == pk.getPokemon() || f.pokemon.getUuid().equals(pk.getPokemon().getUuid()));
            }
        }

        if (mine) {
            pk.getPersistentData().putBoolean(TAG, true);
            pk.setPersistenceRequired();
            pk.setCountsTowardsSpawnCap(false);
            pk.setDrops(new DropTable());
            return true;
        }

        return !pk.getPersistentData().contains(TAG);
    }

    // começo

    /** Dois moradores batalham. {@code size} = quantos Pokémon cada um usa, no máximo. */
    static boolean challenge(ServerLevel level, VillageData.Village village, VillageData.Resident one, VillageData.Resident two, int size) {
        if (!(VillageManager.entity(level, one.entityId) instanceof ResidentEntity a) || !(VillageManager.entity(level, two.entityId) instanceof ResidentEntity b)
            || fighting(one) || fighting(two)) {
            return false;
        }

        BlockPos[] arena = arena(level, village, a, b);
        if (arena == null) {
            return false;
        }

        Duel d = new Duel(level, village, new Side(one), new Side(two), null, false, size);
        d.a.spot = arena[0];
        d.b.spot = arena[1];
        begin(d);
        Speech.around(a, Lang.tr("say.challenge_" + (1 + level.getRandom().nextInt(3)), Names.first(two.first)), "swords", Speech.Style.SHOUT, 0);
        level.getServer().tell(new net.minecraft.server.TickTask(level.getServer().getTickCount() + 40, () -> Speech.shout(b, Lang.tr("say.accept_" + (1 + level.getRandom().nextInt(3)), Names.first(one.first)))));
        for (ServerPlayer p : level.players()) {
            if (p.distanceToSqr(a) < 40.0 * 40.0) {
                p.displayClientMessage(Lang.tr("msg.duel_starts", one.fullName(), two.fullName()), true);
            }
        }

        return true;
    }

    /** Um morador enfrenta um Pokémon selvagem; com {@code capture}, tenta ficar com ele. */
    static boolean hunt(ServerLevel level, VillageData.Village village, VillageData.Resident res, PokemonEntity wild, boolean capture) {
        if (!(VillageManager.entity(level, res.entityId) instanceof ResidentEntity body) || fighting(res) || DUELS.stream().anyMatch(d -> d.wild == wild)) {
            return false;
        }

        Duel d = new Duel(level, village, new Side(res), null, wild, capture, 3);
        BlockPos spot = facing(level, body, wild);
        if (spot == null) {
            return false;
        }

        d.a.spot = spot;
        begin(d);
        Speech.around(body, Lang.tr(capture ? "say.spotted_" + (1 + level.getRandom().nextInt(3)) : "say.train", Mates.name(Bonding.species(wild))),
            capture ? "bang" : "swords", Speech.Style.SHOUT, 0);
        return true;
    }

    private static void begin(Duel d) {
        DUELS.add(d);
        for (Side s : d.sides()) {
            ResidentEntity body = body(d, s);
            s.res.busyUntil = d.since + 40L;
            s.res.pkTask = null;
            Walking.stop(body);
            Mates.recall(d.level, s.res, body, false);
        }
    }

    private static ResidentEntity body(Duel d, Side s) {
        return VillageManager.entity(d.level, s.res.entityId) instanceof ResidentEntity body && body.isAlive() ? body : null;
    }

    private static boolean clear(ServerLevel level, Entity who, Vec3 a, Vec3 b) {
        return level.clip(new ClipContext(a.add(0.0, 1.5, 0.0), b.add(0.0, 1.5, 0.0), ClipContext.Block.COLLIDER, ClipContext.Fluid.NONE, who)).getType() == HitResult.Type.MISS;
    }

    // dois lugares frente a frente, a uns 9 blocos, ao ar livre e sem nada no meio
    private static BlockPos[] arena(ServerLevel level, VillageData.Village village, ResidentEntity a, ResidentEntity b) {
        BlockPos middle = BlockPos.containing(a.position().add(b.position()).scale(0.5));
        Random random = new Random(level.getRandom().nextLong());
        for (int tries = 0; tries < 60; tries++) {
            int reach = 2 + tries / 4;
            BlockPos center = Playtime.ground(level, middle.offset(random.nextInt(2 * reach + 1) - reach, 0, random.nextInt(2 * reach + 1) - reach));
            if (center == null || !level.canSeeSky(center)) {
                continue;
            }

            double turn = random.nextDouble() * Math.PI * 2.0;
            Vec3 half = new Vec3(Math.cos(turn) * 4.6, 0.0, Math.sin(turn) * 4.6);
            BlockPos one = Playtime.ground(level, BlockPos.containing(Vec3.atBottomCenterOf(center).add(half)));
            BlockPos two = Playtime.ground(level, BlockPos.containing(Vec3.atBottomCenterOf(center).subtract(half)));
            if (one != null && two != null && Math.abs(one.getY() - two.getY()) <= 1 && !Spots.inside(level, village, one) && !Spots.inside(level, village, two)
                && clear(level, a, Vec3.atBottomCenterOf(one), Vec3.atBottomCenterOf(two))) {
                return a.distanceToSqr(Vec3.atCenterOf(one)) <= b.distanceToSqr(Vec3.atCenterOf(one)) ? new BlockPos[]{one, two} : new BlockPos[]{two, one};
            }
        }

        return null;
    }

    // lugar a uns 6 blocos do selvagem, do lado em que o morador já está
    private static BlockPos facing(ServerLevel level, ResidentEntity body, PokemonEntity wild) {
        Vec3 away = body.position().subtract(wild.position()).multiply(1.0, 0.0, 1.0);
        away = away.lengthSqr() < 0.01 ? new Vec3(1.0, 0.0, 0.0) : away.normalize();
        for (int i = 0; i < 12; i++) {
            double turn = (i + 1) / 2 * 0.35 * (i % 2 == 0 ? 1 : -1);
            BlockPos spot = Playtime.ground(level, BlockPos.containing(wild.position().add(away.yRot((float)turn).scale(6.5 + wild.getBbWidth() / 2.0))));
            if (spot != null && clear(level, body, Vec3.atBottomCenterOf(spot), wild.position())) {
                return spot;
            }
        }

        return null;
    }

    // o selvagem mais perto que o morador aceita: livre, comum e não muito mais forte que o time dele
    static PokemonEntity wild(ServerLevel level, VillageData.Resident res, ResidentEntity body, double range) {
        PokemonEntity best = null;
        double near = range * range;
        int limit = res.pkLevel + 8;
        for (VillageData.Mate m : res.team) {
            limit = Math.max(limit, m.level + 8);
        }

        for (PokemonEntity pk : level.getEntitiesOfClass(PokemonEntity.class, new AABB(body.blockPosition()).inflate(range, 10.0, range))) {
            if (pk.distanceToSqr(body) < near && free(pk) && pk.getPokemon().getLevel() <= limit && tame(pk)) {
                near = pk.distanceToSqr(body);
                best = pk;
            }
        }

        return best;
    }

    private static boolean free(PokemonEntity pk) {
        Pokemon p = pk.getPokemon();
        return pk.isAlive() && p.isWild() && pk.getOwnerUUID() == null && !pk.isBattling() && !pk.isBusy() && !pk.isEvolving() && pk.getBeamMode() == 0 && !pk.hasCustomName()
            && !pk.isVehicle() && !pk.isLeashed() && !pk.getPersistentData().contains("civilization_morador") && !pk.getPersistentData().contains(TAG)
            && UncatchableProperty.INSTANCE.isCatchable(pk) && !p.getShiny() && p.getSpecies().getLabels().stream().noneMatch(BANNED::contains);
    }

    // anda na terra ou voa, e cabe na vila
    private static boolean tame(PokemonEntity pk) {
        var moving = pk.getPokemon().getForm().getBehaviour().getMoving();
        return !pk.isInWater() && (moving.getWalk().getCanWalk() && !moving.getWalk().getAvoidsLand() || moving.getFly().getCanFly()) && pk.getBbWidth() < 2.6F && pk.getBbHeight() < 3.6F;
    }

    // cada tick

    static void tick(MinecraftServer server) {
        // mundo trocado sem fechar o jogo
        DUELS.removeIf(d -> d.level.getServer() != server);
        for (Duel d : List.copyOf(DUELS)) {
            boolean go;
            try {
                go = step(d, d.level.getGameTime());
            } catch (RuntimeException e) {
                Civilization.LOG.error("Civilization: a residents' battle failed and was closed", e);
                go = false;
            }

            if (!go) {
                DUELS.remove(d);
                release(d);
            }
        }
    }

    private static boolean trouble(Duel d, Side s) {
        VillageData.Resident r = s.res;
        return !d.village.residents.contains(r) || body(d, s) == null || r.scared || r.wounded || r.guardTarget != null || Invasions.INSTANCE.active(d.village) || Prison.jailed(d.village, r);
    }

    private static boolean step(Duel d, long now) {
        for (Side s : d.sides()) {
            s.res.busyUntil = now + 40L;
            if (d.phase != Phase.END && trouble(d, s)) {
                if (d.battle != null && !d.battle.getEnded()) {
                    d.battle.stop();
                }

                finish(d);
                return false;
            }
        }

        return switch (d.phase) {
            case WALK -> walk(d, now);
            case FIGHT -> fight(d, now);
            case END -> end(d, now);
        };
    }

    private static boolean walk(Duel d, long now) {
        if (d.wild != null) {
            if (!free(d.wild)) {
                return false;
            }

            // o selvagem para e encara
            d.wild.getNavigation().stop();
            d.wild.setDeltaMovement(0.0, d.wild.getDeltaMovement().y, 0.0);
            d.wild.getLookControl().setLookAt(body(d, d.a), 30.0F, 30.0F);
        }

        boolean ready = true;
        for (Side s : d.sides()) {
            ResidentEntity body = body(d, s);
            Walking.calm(body, 0.32);
            if (body.blockPosition().distManhattan(s.spot) > 1) {
                ready = false;
                if (now % 10 == 0) {
                    Walking.go(body, s.spot, null);
                }
            } else {
                Walking.stop(body);
                Entity rival = d.b == null ? d.wild : body(d, s == d.a ? d.b : d.a);
                body.attend(rival);
            }
        }

        if (!ready) {
            return now - d.since < 20L * 25L;
        }

        if (now - d.since < 60L) {
            return true;
        }

        return start(d, now);
    }

    // monta os times (o parceiro primeiro) e começa a batalha do Cobblemon
    private static boolean start(Duel d, long now) {
        for (Side s : d.sides()) {
            ResidentEntity body = body(d, s);
            PokemonEntity lead = Mates.lead(d.level, s.res);
            if (lead != null) {
                Partner.save(d.level, s.res, lead);
                Mates.beam(lead, body);
            }

            if (s.res.pokemon != null && now >= s.res.leadRest) {
                add(d, s, null, Mates.load(d.level, s.res.pokemon));
            }

            for (VillageData.Mate m : s.res.team) {
                if (s.team.size() < d.size && now >= m.restUntil) {
                    add(d, s, m, Mates.load(d.level, m.pokemon));
                }
            }

            if (s.team.isEmpty()) {
                return false;
            }
        }

        // os dois lados com o mesmo número de Pokémon
        if (d.b != null) {
            int n = Math.min(d.a.team.size(), d.b.team.size());
            for (Side s : d.sides()) {
                s.team.subList(n, s.team.size()).clear();
            }
        }

        for (Side s : d.sides()) {
            List<BattlePokemon> team = new ArrayList<>();
            s.team.forEach(f -> team.add(BattlePokemon.Companion.playerOwned(f.pokemon)));
            s.actor = new Trainer(d, s, body(d, s), team, d.capture ? new RandomBattleAI() : new StrongBattleAI(2 + d.level.getRandom().nextInt(3)));
        }

        BattleSide other;
        if (d.b != null) {
            other = new BattleSide(d.b.actor);
        } else {
            other = new BattleSide(new PokemonBattleActor(d.wild.getPokemon().getUuid(), new BattlePokemon(d.wild.getPokemon(), d.wild.getPokemon(), e -> Unit.INSTANCE), -1.0F, new RandomBattleAI()));
        }

        if (!(BattleRegistry.startBattle(BattleFormat.Companion.getGEN_9_SINGLES(), new BattleSide(d.a.actor), other, true) instanceof SuccessfulBattleStart ok)) {
            return false;
        }

        d.battle = ok.getBattle();
        d.battle.setMute(true);
        if (d.wild != null) {
            d.wild.setBattleId(d.battle.getBattleId());
            d.wild.setDrops(new DropTable());
        }

        d.phase = Phase.FIGHT;
        d.since = now;
        for (Side s : d.sides()) {
            ResidentEntity body = body(d, s);
            body.swing(InteractionHand.MAIN_HAND, true);
            d.level.playSound(null, body.blockPosition(), CobblemonSounds.POKE_BALL_THROW, SoundSource.NEUTRAL, 0.6F, 1.0F);
            Speech.around(body, Lang.tr("say.go_" + (1 + d.level.getRandom().nextInt(3)), Mates.name(name(s.team.get(0).pokemon))), "item:cobblemon:poke_ball", Speech.Style.SHOUT, 0);
        }

        return true;
    }

    private static void add(Duel d, Side s, VillageData.Mate mate, Pokemon pokemon) {
        if (pokemon.getCurrentHealth() * 10 >= pokemon.getMaxHealth() * 3) {
            s.team.add(new Fighter(mate, pokemon));
        }
    }

    static String name(Pokemon p) {
        return p.getSpecies().getResourceIdentifier().getPath();
    }

    // o selvagem já está cansado (ou é bem mais fraco e cairia num golpe só)
    private static boolean ready(Duel d) {
        Pokemon wild = d.wild.getPokemon();
        int level = d.a.team.stream().mapToInt(f -> f.pokemon.getLevel()).max().orElse(1);
        return d.battle.getStarted() && (wild.getCurrentHealth() * 100 <= wild.getMaxHealth() * 60 || d.battle.getTurn() >= 4 || level >= wild.getLevel() + 6);
    }

    private static boolean fight(Duel d, long now) {
        if (now - d.since > 20L * 60L * 8L && !d.battle.getEnded()) {
            d.battle.stop();
        }

        if (!d.watchers.isEmpty() && d.battle.getStarted()) {
            for (UUID id : d.watchers) {
                ServerPlayer p = d.level.getServer().getPlayerList().getPlayer(id);
                if (p != null) {
                    show(d, p);
                }
            }

            d.watchers.clear();
        }

        for (Side s : d.sides()) {
            ResidentEntity body = body(d, s);
            Life.hold(body);
            Entity rival = d.b == null ? (d.wild.isAlive() ? d.wild : null) : body(d, s == d.a ? d.b : d.a);
            if (rival != null) {
                body.attend(rival);
            }

            command(d, s, body, now);
        }

        if (d.capture) {
            throwing(d, now);
        }

        crowd(d, now);
        if (d.battle.getEnded()) {
            result(d, now);
        }

        return true;
    }

    // o que o treinador diz e faz: manda o golpe, sofre quando o Pokémon dele cai
    private static void command(Duel d, Side s, ResidentEntity body, long now) {
        if (s.actor.decideAt > 0L && now >= s.actor.decideAt && !d.battle.getEnded()) {
            s.actor.attack();
        }

        for (Fighter f : s.team) {
            UUID id = f.pokemon.getUuid();
            BattleMessage last = d.battle.getMajorBattleActions().get(id);
            if (last != null && last != d.said.put(id, last) && last.getRawMessage().startsWith("|move|")) {
                String move = last.argumentAt(1);
                MoveTemplate template = move == null ? null : Moves.getByName(move.toLowerCase(java.util.Locale.ROOT).replaceAll("[^a-z0-9]", ""));
                Life.pose(s.res, ResidentEntity.POINTING, 26, f.pokemon.getEntity());
                if (template != null) {
                    Speech.around(body, Lang.tr("say.use_move_" + (1 + d.level.getRandom().nextInt(2)), Mates.name(name(f.pokemon)), template.getDisplayName()), "", Speech.Style.SHOUT, 50);
                }
            }

            if (f.pokemon.getCurrentHealth() <= 0 && d.fainted.add(id)) {
                Speech.draw(body, "sad");
                if (d.b != null) {
                    Speech.draw(body(d, s == d.a ? d.b : d.a), "star");
                }

                react(d, now, true);
            }
        }
    }

    // captura

    private static void throwing(Duel d, long now) {
        ResidentEntity body = body(d, d.a);
        if (d.ball == null) {
            if (d.thrownAt > 0L && now >= d.thrownAt) {
                d.thrownAt = 0L;
                if (d.battle.getEnded() || !d.wild.isAlive() || !d.a.actor.canFitForcedAction()) {
                    d.a.actor.attack();
                    return;
                }

                // mesmo arremesso do jogador, mirando no meio do corpo
                EmptyPokeBallEntity ball = new EmptyPokeBallEntity(PokeBalls.getPokeBall(), d.level, body, CobblemonEntities.EMPTY_POKEBALL);
                Vec3 from = new Vec3(body.getX(), body.getEyeY() - 0.1, body.getZ());
                Vec3 to = d.wild.position().add(0.0, d.wild.getBbHeight() * 0.55, 0.0).subtract(from);
                double flat = Math.sqrt(to.x * to.x + to.z * to.z);
                ball.setPos(from.add(to.normalize().scale(0.4)));
                ball.shoot(to.x, to.y + flat * 0.12, to.z, 1.15F, 0.0F);
                d.ball = ball;
                d.thrown++;
                d.level.addFreshEntity(ball);
                body.swing(InteractionHand.MAIN_HAND, true);
                d.level.playSound(null, body.blockPosition(), CobblemonSounds.POKE_BALL_THROW, SoundSource.NEUTRAL, 0.7F, 1.0F);
                Speech.around(body, Lang.tr("say.throw_ball"), "item:cobblemon:poke_ball", Speech.Style.SHOUT, 45);
                d.caughtAt = 0L;
            }

            return;
        }

        EmptyPokeBallEntity.CaptureState state = d.ball.getCaptureState();
        if (state == EmptyPokeBallEntity.CaptureState.CAPTURED) {
            // o Cobblemon só termina a captura quando quem jogou é um jogador: aqui a bola vai pro time do morador
            if (d.caughtAt == 0L) {
                d.caughtAt = now;
            } else if (now - d.caughtAt >= 20L) {
                keep(d, body);
            }
        } else if (!d.ball.isAlive()) {
            boolean hit = d.ball.getCapturingPokemon() != null;
            d.ball = null;
            if (hit) {
                Speech.draw(body, d.thrown >= 3 ? "anger" : "sweat");
            } else {
                // errou: usa a vez pra atacar
                d.a.actor.attack();
            }
        }
    }

    private static void keep(Duel d, ResidentEntity body) {
        Pokemon pokemon = d.wild.getPokemon();
        Vec3 at = d.ball.position();
        d.wild.discard();
        d.ball.getCaptureFuture().complete(true);
        d.ball.discard();
        d.ball = null;
        d.caught = true;
        pokemon.setCaughtBall(PokeBalls.getPokeBall());
        com.cobblemon.mod.common.api.pokemon.PokemonProperties.Companion.parse("uncatchable=true").apply(pokemon);
        pokemon.setFriendship(Math.max(70, pokemon.getFriendship()), true);
        pokemon.setCurrentHealth(Math.max(pokemon.getMaxHealth() / 3, pokemon.getCurrentHealth()));
        VillageData.Mate mate = new VillageData.Mate();
        Mates.save(d.level, mate, pokemon);
        d.a.res.team.add(mate);
        VillageData.get(d.level.getServer()).setDirty();
        Fx.particle(d.level, "confetti", at.add(0.0, 0.4, 0.0));
        d.level.sendParticles(ParticleTypes.FIREWORK, at.x, at.y + 0.3, at.z, 14, 0.1, 0.1, 0.1, 0.08);
        Speech.around(body, Lang.tr("say.caught_" + (1 + d.level.getRandom().nextInt(3)), Mates.name(mate.species)), "star", Speech.Style.SHOUT, 90);
        d.a.res.news = "caught";
        d.a.res.newsUntil = d.level.getGameTime() + 12000L;
        for (ServerPlayer p : d.level.players()) {
            if (p.distanceToSqr(body) < 32.0 * 32.0) {
                p.displayClientMessage(Lang.tr("msg.resident_caught", d.a.res.fullName(), Mates.name(mate.species), d.a.res.team.size() + 1), true);
            }
        }
    }

    // plateia

    private static void crowd(Duel d, long now) {
        if (now % 40 == 0 && d.crowd.size() < (d.b == null ? CROWD / 2 : CROWD) && now - d.since < 20L * 120L) {
            Vec3 middle = d.middle();
            for (int i = 0; i < d.village.residents.size(); i++) {
                VillageData.Resident r = d.village.residents.get(i);
                if (!d.crowd.containsKey(r) && VillageManager.entity(d.level, r.entityId) instanceof ResidentEntity body && body.distanceToSqr(middle) < 28.0 * 28.0
                    && CobblemonCompanion.can(d.level, d.village, i, r, body)) {
                    BlockPos seat = seat(d, middle, d.crowd.size());
                    if (seat != null) {
                        d.crowd.put(r, seat);
                        break;
                    }
                }
            }
        }

        d.crowd.entrySet().removeIf(entry -> {
            VillageData.Resident r = entry.getKey();
            if (!(VillageManager.entity(d.level, r.entityId) instanceof ResidentEntity body) || r.scared || r.wounded || r.guardTarget != null || Life.talking(r) || r.scene != null) {
                r.busyUntil = 0L;
                return true;
            }

            r.busyUntil = now + 40L;
            if (body.blockPosition().distManhattan(entry.getValue()) > 1) {
                if (now % 10 == 0) {
                    Walking.go(body, entry.getValue(), null);
                }
            } else {
                Walking.stop(body);
                Vec3 middle = d.middle();
                body.attend(new Vec3(middle.x, middle.y + 1.0, middle.z));
            }

            return false;
        });
        if (now % 90 == 0) {
            react(d, now, false);
        }
    }

    // lugares da plateia dos dois lados da linha entre os treinadores
    private static BlockPos seat(Duel d, Vec3 middle, int n) {
        Vec3 line = Vec3.atBottomCenterOf(d.a.spot).subtract(middle).multiply(1.0, 0.0, 1.0);
        if (line.lengthSqr() < 0.01) {
            return null;
        }

        line = line.normalize();
        Vec3 side = new Vec3(-line.z, 0.0, line.x).scale(n % 2 == 0 ? 6.0 : -6.0);
        return Playtime.ground(d.level, BlockPos.containing(middle.add(side).add(line.scale((n / 2 - 1) * 1.8))));
    }

    private static final String[] CHEERS = {"star", "swords", "bang", "laugh", "smile", "heart"};

    private static void react(Duel d, long now, boolean all) {
        for (VillageData.Resident r : d.crowd.keySet()) {
            if (VillageManager.entity(d.level, r.entityId) instanceof ResidentEntity body && !Walking.walking(body) && (all || d.level.getRandom().nextInt(3) == 0)) {
                Life.pose(r, d.level.getRandom().nextBoolean() ? ResidentEntity.CLAPPING : ResidentEntity.CHEERING, 40, null);
                if (d.level.getRandom().nextInt(all ? 2 : 1) == 0) {
                    if (d.level.getRandom().nextInt(3) == 0) {
                        Speech.shout(body, Lang.tr("say.crowd_" + (1 + d.level.getRandom().nextInt(4)), Names.first((d.b != null && d.level.getRandom().nextBoolean() ? d.b : d.a).res.first)));
                    } else {
                        Speech.draw(body, CHEERS[d.level.getRandom().nextInt(CHEERS.length)]);
                    }
                }
            }
        }
    }

    // fim

    private static void result(Duel d, long now) {
        d.phase = Phase.END;
        d.since = now;
        for (Side s : d.sides()) {
            s.won = d.caught || d.battle.getWinners().contains(s.actor);
            ResidentEntity body = body(d, s);
            Life.pose(s.res, s.won ? ResidentEntity.CHEERING : ResidentEntity.IDLE, 60, null);
            if (!d.caught) {
                s.res.news = s.won ? "won" : "lost";
                s.res.newsUntil = now + 12000L;
                Speech.around(body, Lang.tr(s.won ? "say.won_" + (1 + d.level.getRandom().nextInt(3)) : "say.lost_" + (1 + d.level.getRandom().nextInt(3))), s.won ? "star" : "sad",
                    s.won ? Speech.Style.SHOUT : Speech.Style.SPEECH, 0);
            }

            for (Fighter f : s.team) {
                PokemonEntity pk = f.pokemon.getEntity();
                if (s.won && pk != null && pk.isAlive()) {
                    Fx.joy(pk);
                }
            }
        }

        react(d, now, true);
    }

    private static boolean end(Duel d, long now) {
        long t = now - d.since;
        for (Side s : d.sides()) {
            if (body(d, s) == null) {
                finish(d);
                return false;
            }
        }

        if (t == 50) {
            store(d, true);
        }

        if (t < 90) {
            return true;
        }

        for (Side s : d.sides()) {
            s.res.busyUntil = 0L;
            if (now >= s.res.leadRest && Mates.lead(d.level, s.res) == null) {
                Mates.sendLead(d.level, d.village, s.res, body(d, s));
            }
        }

        if (d.b != null) {
            int i = d.village.residents.indexOf(d.a.res);
            int j = d.village.residents.indexOf(d.b.res);
            if (i >= 0 && j >= 0) {
                Social.set(d.village, i, j, Social.bond(d.village, i, j) + 2);
                Talk.begin(d.level, d.village, d.a.won ? j : i, d.a.won ? i : j, "after1", ResidentEntity.SHAKING_HANDS);
            }
        }

        return false;
    }

    // interrompida (monstro, invasão, morte): guarda tudo na hora
    private static void finish(Duel d) {
        store(d, false);
    }

    // guarda a vida, o nível e a experiência de cada um e recolhe quem ainda está em pé
    private static void store(Duel d, boolean animated) {
        long now = d.level.getGameTime();
        for (Side s : d.sides()) {
            ResidentEntity body = body(d, s);
            for (Fighter f : s.team) {
                Pokemon p = f.pokemon;
                PokemonEntity pk = p.getEntity();
                boolean down = p.getCurrentHealth() <= 0;
                if (pk != null) {
                    if (animated && !down) {
                        Mates.beam(pk, body);
                    } else {
                        pk.discard();
                    }
                }

                if (down) {
                    p.setCurrentHealth(Math.max(1, p.getMaxHealth() * 35 / 100));
                }

                p.incrementFriendship(1, true);
                if (f.mate == null) {
                    s.res.pokemon = p.saveToNBT(d.level.registryAccess(), new net.minecraft.nbt.CompoundTag());
                    s.res.species = name(p);
                    s.res.pkHp = p.getCurrentHealth();
                    s.res.pkMax = Math.max(1, p.getMaxHealth());
                    s.res.pkLevel = p.getLevel();
                    s.res.leadRest = down ? now + Mates.REST / 2 : 0L;
                } else {
                    f.mate.restUntil = down ? now + Mates.REST : 0L;
                    Mates.save(d.level, f.mate, p);
                }
            }
        }

        VillageData.get(d.level.getServer()).setDirty();
    }

    private static void release(Duel d) {
        for (Side s : d.sides()) {
            s.res.busyUntil = 0L;
        }

        d.crowd.keySet().forEach(r -> r.busyUntil = 0L);
        if (d.ball != null && d.ball.isAlive()) {
            d.ball.discard();
        }

        if (d.wild != null && d.wild.isAlive()) {
            d.wild.setDrops(null);
        }

        if (d.battle != null && !d.battle.getEnded()) {
            d.battle.stop();
        }
    }

    // assistir

    // clique em quem está lutando: abre a batalha na tela, como a de outro jogador
    static boolean watch(ServerPlayer player, Entity target) {
        for (Duel d : DUELS) {
            boolean part = target == d.wild;
            for (Side s : d.sides()) {
                part |= target.getUUID().equals(s.res.entityId) || s.team.stream().anyMatch(f -> f.pokemon.getEntity() == target);
            }

            if (part) {
                join(d, player);
                return true;
            }
        }

        return false;
    }

    // a batalha mais perto do jogador
    static boolean watchNearest(ServerPlayer player) {
        Duel best = null;
        double near = 64.0 * 64.0;
        for (Duel d : DUELS) {
            if (d.level == player.level() && d.phase != Phase.END && player.position().distanceToSqr(d.middle()) < near) {
                near = player.position().distanceToSqr(d.middle());
                best = d;
            }
        }

        if (best != null) {
            join(best, player);
        }

        return best != null;
    }

    private static void join(Duel d, ServerPlayer player) {
        if (BattleRegistry.getBattleByParticipatingPlayer(player) != null) {
            player.displayClientMessage(Lang.tr("msg.watch_busy"), true);
        } else if (d.phase == Phase.END || d.battle != null && d.battle.getEnded()) {
            player.displayClientMessage(Lang.tr("msg.watch_over"), true);
        } else if (d.battle == null || !d.battle.getStarted()) {
            d.watchers.add(player.getUUID());
            player.displayClientMessage(Lang.tr("msg.watch_wait"), true);
        } else {
            show(d, player);
        }
    }

    private static void show(Duel d, ServerPlayer player) {
        // quem assiste já fica virado pra luta
        player.lookAt(net.minecraft.commands.arguments.EntityAnchorArgument.Anchor.EYES, d.middle().add(0.0, 0.5, 0.0));
        d.battle.getSpectators().add(player.getUUID());
        new BattleInitializePacket(d.battle, null).sendToPlayer(player);
        new BattleMessagePacket(new ArrayList<>(d.battle.getChatLog())).sendToPlayer(player);
        new BattleMusicPacket(Fx.id(d.b == null ? "battle.pvw.default" : "battle.pvn.default"), 1.0F, 1.0F, true).sendToPlayer(player);
    }
}
