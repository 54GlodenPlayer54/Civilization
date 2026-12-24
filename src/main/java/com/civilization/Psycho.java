package com.civilization;

import com.mojang.brigadier.context.CommandContext;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Random;
import net.minecraft.ChatFormatting;
import net.minecraft.commands.CommandSourceStack;
import net.minecraft.commands.Commands;
import net.minecraft.core.BlockPos;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.ListTag;
import net.minecraft.nbt.StringTag;
import net.minecraft.nbt.Tag;
import net.minecraft.network.chat.Component;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.EquipmentSlot;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.neoforged.bus.api.SubscribeEvent;
import net.neoforged.neoforge.event.RegisterCommandsEvent;
import net.neoforged.neoforge.event.tick.ServerTickEvent;

/**
 * O psicopata: super raro, só surge numa vila grande e no máximo um por vez. Finge a personalidade boa que já tinha
 * (nenhuma tela nem mensagem diz a verdade) e, a cada alguns dias, mata um morador que esteja sozinho.
 *
 * Só ataca se ninguém acordado estiver vendo a vítima. Jogador agachado ou invisível ele quase não percebe: é o jeito
 * de pegá-lo em flagrante. Se alguém vê o ataque (ou ele ao lado do corpo logo depois), é desmascarado e vai preso; sem
 * cela, os guardas o caçam e em um dia ele foge da cidade.
 */
final class Psycho {
    static final Psycho INSTANCE = new Psycho();
    private static final int STEP = 5;
    private static final long DAY = 24000L;
    private static final double REACH_SQR = 6.25;
    // tempo ao lado do corpo depois de matar, em que ainda pode ser flagrado
    private static final long GUILTY = 60L;

    // o que a vila guarda: dia do último sorteio, descanso até surgir outro e o boato do último crime
    static final class State {
        long day = -1L;
        long restUntil;
        String rumorVictim = "";
        final List<String> suspects = new ArrayList<>();
        long rumorUntil;

        CompoundTag save() {
            CompoundTag tag = new CompoundTag();
            tag.putLong("day", this.day);
            tag.putLong("rest", this.restUntil);
            tag.putString("victim", this.rumorVictim);
            tag.putLong("rumorUntil", this.rumorUntil);
            ListTag list = new ListTag();
            this.suspects.forEach(s -> list.add(StringTag.valueOf(s)));
            tag.put("suspects", list);
            return tag;
        }

        void load(CompoundTag tag) {
            this.day = tag.contains("day") ? tag.getLong("day") : -1L;
            this.restUntil = tag.getLong("rest");
            this.rumorVictim = tag.getString("victim");
            this.rumorUntil = tag.getLong("rumorUntil");
            for (Tag t : tag.getList("suspects", Tag.TAG_STRING)) {
                this.suspects.add(t.getAsString());
            }
        }
    }

    // quem está sendo morto agora pelo psicopata, para a mensagem da morte não o entregar
    private Entity dying;

    private Psycho() {
    }

    // está caçando, atacando, ao lado do corpo ou já foi desmascarado: não trabalha, não passeia e não conversa
    static boolean busy(VillageData.Resident res) {
        return res.prey != null || res.exposed || res.psycho && Life.now() < res.guiltyUntil;
    }

    // desmascarado e solto: os guardas podem atacar este corpo
    static boolean wanted(VillageData.Village village, Entity body) {
        for (int i = 0; i < village.residents.size(); i++) {
            VillageData.Resident r = village.residents.get(i);
            if (r.exposed && body.getUUID().equals(r.entityId)) {
                return !r.punished && !Prison.jailed(village, i);
            }
        }

        return false;
    }

    // mensagem no lugar de "fulano morreu", se a morte tem a ver com o psicopata; null nas outras
    static net.minecraft.network.chat.MutableComponent deathMessage(VillageData.Resident res, Entity body) {
        if (res.exposed) {
            return Lang.tr("msg.psycho_dead", res.fullName());
        }

        return body == INSTANCE.dying ? Lang.tr("msg.resident_murdered", res.fullName()) : null;
    }

    // tick

    @SubscribeEvent
    public void onTick(ServerTickEvent.Post event) {
        MinecraftServer server = event.getServer();
        if (server.getTickCount() % STEP != 0) {
            return;
        }

        VillageData data = VillageData.get(server);
        boolean second = server.getTickCount() % 20 == 0;
        for (VillageData.Village village : data.villages) {
            ServerLevel level = server.getLevel(village.dimension);
            if (level != null && level.isPositionEntityTicking(village.center)) {
                Civilization.guard("resident nature", () -> this.village(server, data, village, level, second));
            }
        }
    }

    private void village(MinecraftServer server, VillageData data, VillageData.Village village, ServerLevel level, boolean second) {
        long now = level.getGameTime();
        int index = find(village);
        if (index < 0) {
            if (second) {
                this.awaken(data, village, now, new Random(level.getRandom().nextLong()));
            }

            return;
        }

        VillageData.Resident res = village.residents.get(index);
        // enquanto ele existir (e uns dias depois) não surge outro
        village.psycho.restUntil = now + 10L * DAY;
        if (!(VillageManager.entity(level, res.entityId) instanceof ResidentEntity body) || !body.isAlive()) {
            return;
        }

        if (res.exposed) {
            if (second) {
                this.outlaw(server, data, village, level, index, res, body, now);
            }

            return;
        }

        if (now < res.guiltyUntil) {
            // ao lado do corpo, ainda com a arma na mão
            body.setDeltaMovement(0.0, body.getDeltaMovement().y, 0.0);
            this.caught(level, village, res, body, body, body);
            return;
        }

        if (res.prey == null) {
            if (second) {
                this.choose(server, village, level, res, body, index, now);
            }
        } else {
            this.hunt(data, village, level, res, body, now, second);
        }
    }

    private static int find(VillageData.Village village) {
        for (int i = 0; i < village.residents.size(); i++) {
            if (village.residents.get(i).psycho) {
                return i;
            }
        }

        return -1;
    }

    // uma vez por dia de jogo, numa vila grande: chance pequena de um morador de personalidade boa ser um psicopata
    private void awaken(VillageData data, VillageData.Village village, long now, Random random) {
        long day = now / DAY;
        if (village.psycho.day == day) {
            return;
        }

        village.psycho.day = day;
        data.setDirty();
        if (Config.PSYCHOPATHS.get() && Config.RESIDENTS_CAN_DIE.get() && now >= village.psycho.restUntil
            && village.residents.size() >= Config.PSYCHOPATH_MIN_RESIDENTS.get() && random.nextDouble() * 100.0 < Config.PSYCHOPATH_CHANCE.get()) {
            this.turn(data, village, now, random);
        }
    }

    private VillageData.Resident turn(VillageData data, VillageData.Village village, long now, Random random) {
        List<VillageData.Resident> options = new ArrayList<>();
        for (int i = 0; i < village.residents.size(); i++) {
            VillageData.Resident r = village.residents.get(i);
            // o líder de uma cidade de NPC fica de fora: a cidade depende dele
            if (r.personality.nice && !r.child() && r.job != Job.GUARDA && !(village.auto && village.mayor == i)) {
                options.add(r);
            }
        }

        if (options.isEmpty()) {
            return null;
        }

        VillageData.Resident res = options.get(random.nextInt(options.size()));
        res.psycho = true;
        res.killAt = now + DAY + random.nextInt((int)DAY);
        data.setDirty();
        return res;
    }

    // caça

    // a vila nunca é exterminada: ele para quando ela encolhe até a metade do tamanho em que ele pode surgir
    private static int floor() {
        return Math.max(5, Config.PSYCHOPATH_MIN_RESIDENTS.get() / 2);
    }

    private static boolean calm(MinecraftServer server, VillageData.Village village, VillageData.Resident res, int index) {
        return !res.scared && !res.wounded && !Life.talking(res) && res.guardTarget == null && !Invasions.INSTANCE.active(village)
            && !ConstructionManager.INSTANCE.busy(server, village, index);
    }

    private static boolean suits(VillageData.Village village, int i) {
        VillageData.Resident r = village.residents.get(i);
        return !r.psycho && !r.child() && r.job != Job.GUARDA && !Life.talking(r) && !(village.auto && village.mayor == i) && !Prison.jailed(village, i);
    }

    private void choose(MinecraftServer server, VillageData.Village village, ServerLevel level, VillageData.Resident res, ResidentEntity body, int index, long now) {
        if (now < res.killAt || !Config.PSYCHOPATHS.get() || !Config.RESIDENTS_CAN_DIE.get() || village.residents.size() <= floor()
            || !calm(server, village, res, index)) {
            return;
        }

        VillageData.Resident best = null;
        double bestDist = 64.0 * 64.0;
        for (int i = 0; i < village.residents.size(); i++) {
            VillageData.Resident r = village.residents.get(i);
            if (!suits(village, i) || !(VillageManager.entity(level, r.entityId) instanceof ResidentEntity b) || !b.isAlive()) {
                continue;
            }

            double d = b.distanceToSqr(body);
            if (d < bestDist && !watched(level, village, b, body, b)) {
                best = r;
                bestDist = d;
            }
        }

        if (best != null) {
            Places.stand(body);
            res.prey = best.id;
            res.preyUntil = now + 20L * 60L;
            res.struck = false;
            res.zoneSpot = null;
        }
    }

    private void giveUp(VillageData.Resident res, ResidentEntity body, long now) {
        res.prey = null;
        res.struck = false;
        res.showing = 0L;
        // espera de um a três minutos por outra oportunidade
        res.killAt = now + 1200L + body.getRandom().nextInt(2400);
        Walking.stop(body);
    }

    private void hunt(VillageData data, VillageData.Village village, ServerLevel level, VillageData.Resident res, ResidentEntity body, long now, boolean second) {
        int target = -1;
        for (int i = 0; i < village.residents.size(); i++) {
            if (village.residents.get(i).id.equals(res.prey)) {
                target = i;
            }
        }

        VillageData.Resident prey = target < 0 ? null : village.residents.get(target);
        ResidentEntity victim = prey != null && VillageManager.entity(level, prey.entityId) instanceof ResidentEntity b && b.isAlive() ? b : null;
        if (victim == null || now >= res.preyUntil || !res.struck && (!suits(village, target) || !calm(level.getServer(), village, res, village.residents.indexOf(res)))) {
            if (victim != null) {
                victim.setSilent(false);
            }

            this.giveUp(res, body, now);
            return;
        }

        double dist = body.distanceToSqr(victim);
        if (res.struck && this.caught(level, village, res, body, victim, victim)) {
            victim.setSilent(false);
            return;
        }

        if (!res.struck && dist < 144.0 && (watched(level, village, victim, body, victim) || watched(level, village, body, body, victim))) {
            // alguém pode ver: disfarça e vai embora
            this.giveUp(res, body, now);
            return;
        }

        if (dist > REACH_SQR || !body.hasLineOfSight(victim)) {
            if (second) {
                Walking.go(body, victim.blockPosition(), null);
            }

            return;
        }

        Walking.stop(body);
        body.getLookControl().setLookAt(victim, 60.0F, 60.0F);
        if (!res.struck) {
            // primeiro golpe: a vítima não tem tempo de gritar
            res.struck = true;
            res.strikeAt = now + 15L;
            res.showing = now + 200L;
            body.setItemSlot(EquipmentSlot.MAINHAND, new ItemStack(Items.IRON_SWORD));
            victim.setSilent(true);
            prey.chatWith = -1;
            this.stab(level, body, victim, victim.getMaxHealth() * 0.4F);
        } else if (now >= res.strikeAt) {
            this.kill(data, village, level, res, prey, body, victim, now);
        }
    }

    private void stab(ServerLevel level, ResidentEntity body, ResidentEntity victim, float damage) {
        body.swing(InteractionHand.MAIN_HAND);
        victim.invulnerableTime = 0;
        // dano sem autor: o registro do jogo escreve quem matou, e isso entregaria o segredo
        victim.hurt(level.damageSources().generic(), damage);
    }

    private void kill(VillageData data, VillageData.Village village, ServerLevel level, VillageData.Resident res, VillageData.Resident prey, ResidentEntity body,
        ResidentEntity victim, long now) {
        this.rumor(village, res, prey, level, victim, now);
        this.dying = victim;
        try {
            this.stab(level, body, victim, 1000.0F);
        } finally {
            this.dying = null;
        }

        if (victim.isAlive()) {
            // outro mod salvou a vítima
            victim.setSilent(false);
            village.psycho.rumorUntil = 0L;
            this.giveUp(res, body, now);
            return;
        }

        res.prey = null;
        res.struck = false;
        res.guiltyUntil = now + GUILTY;
        res.showing = res.guiltyUntil;
        int days = Config.PSYCHOPATH_KILL_DAYS.get();
        res.killAt = now + days * DAY / 2 + (long)(body.getRandom().nextDouble() * days * DAY);
        data.setDirty();
    }

    // o boato que os fofoqueiros contam: três nomes, um deles o verdadeiro
    private void rumor(VillageData.Village village, VillageData.Resident res, VillageData.Resident prey, ServerLevel level, Entity victim, long now) {
        List<VillageData.Resident> others = new ArrayList<>();
        for (VillageData.Resident r : village.residents) {
            if (r != res && r != prey && !r.child() && r.job != Job.GUARDA && VillageManager.entity(level, r.entityId) != null) {
                others.add(r);
            }
        }

        others.sort(java.util.Comparator.comparingDouble(r -> VillageManager.entity(level, r.entityId).distanceToSqr(victim)));
        List<String> names = new ArrayList<>(List.of(res.fullName()));
        for (int i = 0; i < 2 && i < others.size(); i++) {
            names.add(others.get(i).fullName());
        }

        Collections.shuffle(names, new Random(level.getRandom().nextLong()));
        village.psycho.rumorVictim = prey.fullName();
        village.psycho.suspects.clear();
        village.psycho.suspects.addAll(names);
        village.psycho.rumorUntil = now + 3L * DAY;
    }

    // o que o fofoqueiro sabe sobre o último crime; null se não há boato
    static Component gossip(VillageData.Village village, VillageData.Resident teller) {
        State s = village.psycho;
        if (Life.now() >= s.rumorUntil || s.suspects.size() < 3 || s.suspects.contains(teller.fullName())) {
            return null;
        }

        return Lang.tr("say.rumor", s.rumorVictim, s.suspects.get(0), s.suspects.get(1), s.suspects.get(2));
    }

    // testemunhas

    private static boolean awake(LivingEntity e) {
        return e.isAlive() && !Sleep.asleep(e);
    }

    // o psicopata acha que alguém pode ver este ponto? Jogador agachado ou invisível ele só nota de perto
    private static boolean watched(ServerLevel level, VillageData.Village village, LivingEntity at, Entity killer, Entity victim) {
        if (neighbor(level, village, at, killer, victim, 20.0) != null) {
            return true;
        }

        for (ServerPlayer p : level.players()) {
            double range = p.isInvisible() ? 3.0 : (p.isShiftKeyDown() ? 8.0 : 40.0);
            if (!p.isSpectator() && awake(p) && p.distanceToSqr(at) < range * range && p.hasLineOfSight(at)) {
                return true;
            }
        }

        return false;
    }

    private static VillageData.Resident neighbor(ServerLevel level, VillageData.Village village, LivingEntity at, Entity killer, Entity victim, double range) {
        List<VillageData.Resident> people = new ArrayList<>(village.residents);
        village.guests.forEach(g -> people.add(g.who));
        for (VillageData.Resident r : people) {
            if (VillageManager.entity(level, r.entityId) instanceof ResidentEntity b && b != killer && b != victim && awake(b)
                && b.distanceToSqr(at) < range * range && b.hasLineOfSight(at)) {
                return r;
            }
        }

        return null;
    }

    // Alguém viu mesmo? O jogador precisa estar olhando para a cena. Se sim, ele é desmascarado
    private boolean caught(ServerLevel level, VillageData.Village village, VillageData.Resident res, ResidentEntity body, LivingEntity at, Entity victim) {
        for (ServerPlayer p : level.players()) {
            if (!p.isSpectator() && awake(p) && p.distanceToSqr(at) < 1600.0 && p.hasLineOfSight(at)
                && at.getEyePosition().subtract(p.getEyePosition()).normalize().dot(p.getViewVector(1.0F)) > 0.5) {
                this.expose(level, village, res, body, p.getDisplayName());
                return true;
            }
        }

        VillageData.Resident witness = neighbor(level, village, at, body, victim, 16.0);
        if (witness != null) {
            this.expose(level, village, res, body, Names.show(witness.fullName()));
            return true;
        }

        return false;
    }

    private void expose(ServerLevel level, VillageData.Village village, VillageData.Resident res, ResidentEntity body, Component witness) {
        long now = level.getGameTime();
        res.exposed = true;
        res.exposedUntil = now + DAY;
        res.prey = null;
        res.struck = false;
        res.guiltyUntil = 0L;
        village.psycho.rumorUntil = 0L;
        Walking.stop(body);
        VillageData.get(level.getServer()).setDirty();
        VillageManager.tellAll(level.getServer(), village, Lang.tr("msg.psycho_exposed", witness, res.fullName()), ChatFormatting.DARK_RED);
    }

    // desmascarado

    // uma vez por segundo depois de desmascarado: vai preso, ou corre dos guardas até conseguir fugir da cidade
    private void outlaw(MinecraftServer server, VillageData data, VillageData.Village village, ServerLevel level, int index, VillageData.Resident res,
        ResidentEntity body, long now) {
        if (Prison.jailed(village, index)) {
            res.punished = true;
            return;
        }

        if (res.punished || now >= res.exposedUntil) {
            // cumpriu a pena ou escapou: vai embora de vez
            VillageManager.pokemon(level, res);

            Walking.stop(body);
            VillageManager.removeResident(server, data, village, index);
            body.discard();
            VillageManager.tellAll(server, village, Lang.tr(res.punished ? "msg.psycho_left" : "msg.psycho_fled", res.fullName(), village.name), ChatFormatting.GOLD);
            return;
        }

        if (guarded(level, village, body) && Prison.jail(level, village, index, Lang.tr("crime.murder"))) {
            res.punished = true;
            data.setDirty();
            return;
        }

        GuardWork.INSTANCE.callHelp(level, village, body, body, false);
        if (!Walking.walking(body)) {
            Random random = new Random(level.getRandom().nextLong());
            double a = random.nextDouble() * Math.PI * 2;
            BlockPos far = village.center.offset((int)(Math.cos(a) * 40), 0, (int)(Math.sin(a) * 40));
            BlockPos spot = Spots.find(level, village, far, 1, 8, random, false);
            if (spot != null) {
                Walking.go(body, spot, null);
            }
        }
    }

    // um guarda o alcançou (é ele quem leva para a cela)
    private static boolean guarded(ServerLevel level, VillageData.Village village, Entity body) {
        for (VillageData.Resident r : village.residents) {
            if (r.job == Job.GUARDA && VillageManager.entity(level, r.entityId) instanceof ResidentEntity guard && guard.isAlive() && guard.distanceToSqr(body) < 25.0) {
                return true;
            }
        }

        return false;
    }

    // comandos de admin

    @SubscribeEvent
    public void onCommands(RegisterCommandsEvent event) {
        event.getDispatcher().register(Commands.literal("civilization").then(Commands.literal("psychopath").requires(s -> s.hasPermission(2))
            .then(Commands.literal("create").executes(c -> this.command(c, "criar")))
            .then(Commands.literal("now").executes(c -> this.command(c, "agora")))
            .then(Commands.literal("info").executes(c -> this.command(c, "info")))));
    }

    private int command(CommandContext<CommandSourceStack> c, String action) {
        CommandSourceStack source = c.getSource();
        ServerLevel level = source.getLevel();
        VillageData data = VillageData.get(source.getServer());
        VillageData.Village village = data.near(level, BlockPos.containing(source.getPosition()), Config.CITY_RADIUS.get());
        if (village == null) {
            source.sendFailure(Lang.tr("msg.psycho_no_village"));
            return 0;
        }

        long now = level.getGameTime();
        int index = find(village);
        if (action.equals("criar") && index < 0) {
            boolean done = this.turn(data, village, now, new Random(level.getRandom().nextLong())) != null;
            source.sendSuccess(() -> Lang.tr(done ? "msg.psycho_made" : "msg.psycho_nobody", village.name), false);
            return done ? 1 : 0;
        }

        if (index < 0) {
            source.sendSuccess(() -> Lang.tr("msg.psycho_none", village.name), false);
            return 0;
        }

        VillageData.Resident res = village.residents.get(index);
        if (action.equals("info")) {
            source.sendSuccess(() -> Lang.tr("msg.psycho_info", res.fullName(), String.format(java.util.Locale.ROOT, "%.1f", Math.max(0L, res.killAt - now) / (double)DAY)), false);
        } else if (action.equals("agora")) {
            res.killAt = now;
            data.setDirty();
            source.sendSuccess(() -> Lang.tr("msg.psycho_now", floor()), false);
        } else {
            source.sendSuccess(() -> Lang.tr("msg.psycho_already", village.name), false);
        }

        return 1;
    }
}
