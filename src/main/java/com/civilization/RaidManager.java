package com.civilization;

import com.cobblemon.mod.common.Cobblemon;
import com.cobblemon.mod.common.api.Priority;
import com.cobblemon.mod.common.api.drop.DropEntry;
import com.cobblemon.mod.common.api.drop.DropTable;
import com.cobblemon.mod.common.api.drop.ItemDropEntry;
import com.cobblemon.mod.common.api.events.CobblemonEvents;
import com.cobblemon.mod.common.api.events.battles.BattleFledEvent;
import com.cobblemon.mod.common.api.events.battles.BattleVictoryEvent;
import com.cobblemon.mod.common.api.npc.NPCClass;
import com.cobblemon.mod.common.api.npc.NPCClasses;
import com.cobblemon.mod.common.api.pokemon.PokemonProperties;
import com.cobblemon.mod.common.api.pokemon.PokemonSpecies;
import com.cobblemon.mod.common.api.storage.party.NPCPartyStore;
import com.cobblemon.mod.common.battles.BattleBuilder;
import com.cobblemon.mod.common.battles.BattleFormat;
import com.cobblemon.mod.common.battles.BattleRegistry;
import com.cobblemon.mod.common.battles.BattleStartResult;
import com.cobblemon.mod.common.battles.ErroredBattleStart;
import com.cobblemon.mod.common.battles.SuccessfulBattleStart;
import com.cobblemon.mod.common.entity.npc.NPCEntity;
import com.cobblemon.mod.common.pokemon.Pokemon;
import com.mojang.brigadier.arguments.StringArgumentType;
import com.mojang.brigadier.exceptions.CommandSyntaxException;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.Map.Entry;
import kotlin.ranges.IntRange;
import net.minecraft.ChatFormatting;
import net.minecraft.Util;
import net.minecraft.commands.CommandSourceStack;
import net.minecraft.commands.Commands;
import net.minecraft.commands.SharedSuggestionProvider;
import net.minecraft.core.BlockPos;
import net.minecraft.core.NonNullList;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.network.chat.MutableComponent;
import net.minecraft.network.protocol.game.ClientboundSetTitleTextPacket;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.TickTask;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.sounds.SoundEvents;
import net.minecraft.sounds.SoundSource;
import net.minecraft.util.RandomSource;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.InteractionResult;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.ItemLike;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.levelgen.Heightmap.Types;
import net.neoforged.bus.api.SubscribeEvent;
import net.neoforged.neoforge.event.RegisterCommandsEvent;
import net.neoforged.neoforge.event.entity.EntityJoinLevelEvent;
import net.neoforged.neoforge.event.entity.player.PlayerInteractEvent.EntityInteract;
import net.neoforged.neoforge.event.tick.ServerTickEvent.Post;
import net.neoforged.neoforge.items.ItemHandlerHelper;
import net.neoforged.neoforge.server.ServerLifecycleHooks;

public final class RaidManager {
    private static final String TAG = "civilization_raid";
    private static final int STEP = 10;
    private static final int RAIDER_GIVES_UP = 20 * 180;
    private static final int APPROACH_LIMIT = 400;

    RaidManager() {
        CobblemonEvents.BATTLE_VICTORY.subscribe(Priority.NORMAL, this::onVictory);
        CobblemonEvents.BATTLE_FLED.subscribe(Priority.NORMAL, this::onFled);
    }

    @SubscribeEvent
    public void onServerTick(Post event) {
        MinecraftServer server = event.getServer();
        if (server.getTickCount() % 10 == 0) {
            RaidData raidData = RaidData.get(server);

            for (ServerPlayer player : new ArrayList<>(server.getPlayerList().getPlayers())) {
                RaidData.Raid raid = raidData.raids.get(player.getUUID());
                if (raid == null) {
                    this.schedule(raidData, player);
                } else {
                    this.update(raidData, player, raid);
                    raidData.setDirty();
                }
            }
        }
    }

    private void schedule(RaidData raidData, ServerPlayer player) {
        if (Config.RAIDS_ENABLED.get() && !player.isCreative() && !player.isSpectator() && player.isAlive()) {
            if (player.serverLevel().dimension() == Level.OVERWORLD) {
                if (!party(player).isEmpty()) {
                    UUID uuid = player.getUUID();
                    Integer number = raidData.nextRaid.get(uuid);
                    if (number == null) {
                        number = minutes(Config.RAID_MIN_MINUTES.get()) / 2 + player.getRandom().nextInt(minutes(Config.RAID_MIN_MINUTES.get()) / 2);
                    }

                    number = number - 10;
                    if (number <= 0) {
                        RaidType[] values = RaidType.values();
                        this.start(raidData, player, values[player.getRandom().nextInt(values.length)]);
                    } else {
                        raidData.nextRaid.put(uuid, number);
                    }

                    raidData.setDirty();
                }
            }
        }
    }

    private void start(RaidData raidData, ServerPlayer player, RaidType raidType) {
        RaidData.Raid raid = new RaidData.Raid();
        raid.type = raidType;
        raid.timer = Config.WARNING_SECONDS.get() * 20;
        raid.dimension = player.serverLevel().dimension();
        raidData.raids.put(player.getUUID(), raid);
        raidData.nextRaid.remove(player.getUUID());
        raidData.setDirty();
        MutableComponent withStyle = Lang.tr("raid.title").withStyle(ChatFormatting.RED);
        player.connection.send(new ClientboundSetTitleTextPacket(withStyle));
        tell(player, Lang.tr("raid.approaching", raidType.title()), ChatFormatting.RED);
        player.playNotifySound(SoundEvents.RAID_HORN.value(), SoundSource.HOSTILE, 64.0F, 1.0F);
    }

    private void update(RaidData raidData, ServerPlayer player, RaidData.Raid raid) {
        boolean ok = player.serverLevel().dimension() == raid.dimension;
        switch (raid.state) {
            case WARNING:
                if (!player.isAlive() || !ok) {
                    this.cancel(raidData, player, raid);
                    return;
                }

                raid.timer -= 10;
                if (raid.timer <= 0) {
                    NPCEntity spawnRaider = this.spawnRaider(player.serverLevel(), player, raid, spawnPoint(player));
                    if (spawnRaider == null) {
                        this.cancel(raidData, player, raid);
                        return;
                    }

                    raid.state = RaidData.State.APPROACHING;
                    raid.timer = 0;
                }
                break;
            case APPROACHING:
                if (!player.isAlive() || !ok) {
                    this.cancel(raidData, player, raid);
                    return;
                }

                if (player.isSpectator()) {
                    return;
                }

                NPCEntity raider = findRaider(player.server, raid);
                raid.timer += 10;
                if (raider == null) {
                    if (raid.timer > 100) {
                        if (this.spawnRaider(player.serverLevel(), player, raid, spawnPoint(player)) == null) {
                            this.cancel(raidData, player, raid);
                        }

                        raid.timer = 0;
                    }

                    return;
                }

                if (raider.distanceToSqr(player) > 25.0) {
                    if (raid.timer >= RAIDER_GIVES_UP) {
                        // não conseguiu chegar até o jogador: vai embora
                        Walking.stop(raider);
                        this.cancel(raidData, player, raid);
                    } else if (raid.timer >= 200) {
                        // o caminho simples não bastou: abre porta, escala e nada
                        Walking.chase(player.serverLevel(), raider, player, 1.0);
                    } else {
                        raider.getNavigation().moveTo(player, 1.0);
                    }
                } else {
                    Walking.stop(raider);
                    raider.getNavigation().stop();
                    if (raid.cooldown > 0) {
                        raid.cooldown -= 10;
                    } else {
                        this.fight(raidData, player, raid, raider);
                    }
                }
                break;
            case BATTLING:
                if (raid.battleId == null) {
                    raid.state = raid.stolen.isEmpty() ? RaidData.State.APPROACHING : RaidData.State.CAMPING;
                    raid.timer = 0;
                } else if (BattleRegistry.getBattle(raid.battleId) == null) {
                    if (++raid.missingBattle >= 4) {
                        this.interrupted(raidData, player, raid);
                    }
                } else {
                    raid.missingBattle = 0;
                }
                break;
            case CAMPING:
                raid.rematchLeft -= 10;
                if (raid.rematchLeft <= 0) {
                    tell(player, Lang.tr("raid.left"), ChatFormatting.RED);
                    this.finish(raidData, player, raid);
                    return;
                }

                if (raid.rematchLeft == 1200) {
                    tell(player, Lang.tr("raid.one_minute"), ChatFormatting.GOLD);
                }

                if (findRaider(player.server, raid) != null) {
                    raid.timer = 0;
                } else if (ok && player.blockPosition().closerThan(raid.pos, 32.0) && player.serverLevel().isPositionEntityTicking(raid.pos)) {
                    raid.timer += 10;
                    if (raid.timer > 100) {
                        this.spawnRaider(player.serverLevel(), player, raid, raid.pos);
                        raid.timer = 0;
                    }
                }
        }
    }

    private void fight(RaidData raidData, ServerPlayer player, RaidData.Raid raid, NPCEntity npcEntity) {
        if (BattleRegistry.getBattleByParticipatingPlayer(player) == null) {
            boolean anyMatch = party(player).stream().anyMatch(pokemon -> !pokemon.isFainted());
            if (!anyMatch) {
                if (raid.state == RaidData.State.CAMPING) {
                    tell(player, Lang.tr("raid.heal_first"), ChatFormatting.GOLD);
                } else {
                    this.lose(raidData, player, raid);
                }
            } else {
                for (Pokemon pokemon : npcEntity.getParty()) {
                    pokemon.heal();
                }

                BattleStartResult battleStartResult = BattleBuilder.INSTANCE.pvn(player, npcEntity, null, BattleFormat.Companion.getGEN_9_SINGLES(), false, false);
                if (battleStartResult instanceof SuccessfulBattleStart successfulBattleStart) {
                    raid.battleId = successfulBattleStart.getBattle().getBattleId();
                    raid.missingBattle = 0;
                    raid.state = RaidData.State.BATTLING;
                    raidData.setDirty();
                } else if (battleStartResult instanceof ErroredBattleStart erroredBattleStart) {
                    Civilization.LOG.warn("The battle with the raider did not start: {}", erroredBattleStart.getErrors());
                    erroredBattleStart.sendTo(player, text -> (MutableComponent)text);
                    this.interrupted(raidData, player, raid);
                }
            }
        }
    }

    private void interrupted(RaidData raidData, ServerPlayer player, RaidData.Raid raid) {
        raid.battleId = null;
        raid.missingBattle = 0;
        if (raid.stolen.isEmpty() && ++raid.interruptions >= 3) {
            tell(player, Lang.tr("raid.gave_up"), ChatFormatting.GOLD);
            this.finish(raidData, player, raid);
        } else {
            raid.state = raid.stolen.isEmpty() ? RaidData.State.APPROACHING : RaidData.State.CAMPING;
            raid.timer = 0;
            raid.cooldown = 100;
            raidData.setDirty();
        }
    }

    private void onVictory(BattleVictoryEvent event) {
        UUID battleId = event.getBattle().getBattleId();
        var ids = event.getWinners().stream().map(battleActor -> battleActor.getUuid()).toList();
        this.resolve(battleId, (raidData, player, raid) -> {
            if (ids.contains(player.getUUID())) {
                this.win(raidData, player, raid);
            } else {
                this.lose(raidData, player, raid);
            }
        });
    }

    private void onFled(BattleFledEvent event) {
        this.resolve(event.getBattle().getBattleId(), this::lose);
    }

    private void resolve(UUID id, RaidManager.Outcome outcome) {
        MinecraftServer server = ServerLifecycleHooks.getCurrentServer();
        if (server != null) {
            server.tell(new TickTask(server.getTickCount(), () -> {
                RaidData raidData = RaidData.get(server);

                for (Entry entry : new ArrayList<>(raidData.raids.entrySet())) {
                    RaidData.Raid raid = (RaidData.Raid)entry.getValue();
                    if (raid.state == RaidData.State.BATTLING && id.equals(raid.battleId)) {
                        ServerPlayer player = server.getPlayerList().getPlayer((UUID)entry.getKey());
                        if (player != null) {
                            outcome.apply(raidData, player, raid);
                            raidData.setDirty();
                        }
                    }
                }
            }));
        }
    }

    private void win(RaidData raidData, ServerPlayer player, RaidData.Raid raid) {
        boolean ok = !raid.stolen.isEmpty();
        raid.stolen.forEach(stack -> give(player, stack));
        raid.stolen.clear();
        NPCEntity raider = findRaider(player.server, raid);
        if (raid.team.isEmpty() && raider != null) {
            for (Pokemon pokemon : raider.getParty()) {
                raid.team.add(pokemon.getSpecies().getResourceIdentifier().getPath() + " level=" + pokemon.getLevel());
            }
        }

        var numberByKey = loot(raid, player);
        ArrayList<ItemStack> stacks = new ArrayList<>();
        numberByKey.forEach((item, number) -> {
            int defaultMaxStackSize = item.getDefaultMaxStackSize();

            for (int i = number; i > 0; i -= defaultMaxStackSize) {
                stacks.add(new ItemStack(item, Math.min(defaultMaxStackSize, i)));
            }
        });
        tell(player, Lang.tr(ok ? "raid.won_recovered" : "raid.won"), ChatFormatting.GREEN);
        if (!numberByKey.isEmpty()) {
            MutableComponent withStyle = Lang.tr("raid.loot").withStyle(ChatFormatting.GREEN);
            boolean done = true;

            for (Entry<Item, Integer> entry : numberByKey.entrySet()) {
                if (!done) {
                    withStyle.append(", ");
                }

                done = false;
                withStyle.append(entry.getValue() + "x ").append(new ItemStack((ItemLike)entry.getKey()).getHoverName());
            }

            player.sendSystemMessage(withStyle);
        }

        stacks.forEach(stack -> give(player, stack));
        this.finish(raidData, player, raid);
    }

    private static Map<Item, Integer> loot(RaidData.Raid raid, ServerPlayer player) {
        LinkedHashMap<Item, Integer> numberByKey = new LinkedHashMap<>();

        for (String text : raid.team) {
            Pokemon pokemon = PokemonProperties.Companion.parse(text).create();
            DropTable drops = pokemon.getForm().getDrops();

            for (int i = 0; i < Config.RAID_DROP_ROLLS.get(); i++) {
                for (DropEntry dropEntry : drops.getDrops(drops.getAmount(), pokemon)) {
                    if (dropEntry instanceof ItemDropEntry itemDropEntry) {
                        Item item = BuiltInRegistries.ITEM.get(itemDropEntry.getItem());
                        if (item != Items.AIR) {
                            IntRange quantityRange = itemDropEntry.getQuantityRange();
                            int n = quantityRange == null
                                ? itemDropEntry.getQuantity()
                                : quantityRange.getFirst() + player.getRandom().nextInt(quantityRange.getLast() - quantityRange.getFirst() + 1);
                            if (n > 0) {
                                numberByKey.merge(item, n, Integer::sum);
                            }
                        }
                    }
                }
            }
        }

        return numberByKey;
    }

    private void lose(RaidData raidData, ServerPlayer player, RaidData.Raid raid) {
        raid.battleId = null;
        NPCEntity raider = findRaider(player.server, raid);
        if (raid.stolen.isEmpty()) {
            steal(player, raid);
            if (raid.stolen.isEmpty()) {
                tell(player, Lang.tr("raid.nothing_to_steal"), ChatFormatting.GOLD);
                this.finish(raidData, player, raid);
                return;
            }

            raid.rematchLeft = minutes(Config.REMATCH_MINUTES.get());
            raid.dimension = player.serverLevel().dimension();
            raid.pos = raider != null ? raider.blockPosition() : player.blockPosition();

            for (ItemStack stack : raid.stolen) {
                tell(player, Lang.tr("raid.stolen", stack.getCount(), stack.getHoverName()), ChatFormatting.RED);
            }
        }

        raid.state = RaidData.State.CAMPING;
        raid.timer = 0;
        raidData.setDirty();
        tell(player, Lang.tr("raid.camping", raid.pos.toShortString(), Math.max(1, raid.rematchLeft / 1200)), ChatFormatting.GOLD);
    }

    private static void steal(ServerPlayer player, RaidData.Raid raid) {
        NonNullList items = player.getInventory().items;
        ArrayList arrayList = new ArrayList();

        for (int i = 0; i < items.size(); i++) {
            if (!((ItemStack)items.get(i)).isEmpty()) {
                arrayList.add(i);
            }
        }

        Collections.shuffle(arrayList);

        for (int i = 0; i < Math.min(arrayList.size(), Config.STOLEN_STACKS.get()); i++) {
            int n = (Integer)arrayList.get(i);
            raid.stolen.add(((ItemStack)items.get(n)).copy());
            items.set(n, ItemStack.EMPTY);
        }

        player.getInventory().setChanged();
    }

    private static void give(ServerPlayer player, ItemStack stack) {
        ItemHandlerHelper.giveItemToPlayer(player, stack.copy());
    }

    private void cancel(RaidData raidData, ServerPlayer player, RaidData.Raid raid) {
        this.finish(raidData, player, raid);
    }

    private void finish(RaidData raidData, ServerPlayer player, RaidData.Raid raid) {
        NPCEntity raider = findRaider(player.server, raid);
        if (raider != null) {
            raider.discard();
        }

        raidData.raids.remove(player.getUUID());
        int n = Config.RAID_MIN_MINUTES.get();
        int count = Math.max(n, Config.RAID_MAX_MINUTES.get());
        raidData.nextRaid.put(player.getUUID(), minutes(n + player.getRandom().nextInt(count - n + 1)));
        raidData.setDirty();
    }

    private static NPCEntity findRaider(MinecraftServer server, RaidData.Raid raid) {
        ServerLevel level = server.getLevel(raid.dimension);
        if (level != null && raid.raiderId != null) {
            return level.getEntity(raid.raiderId) instanceof NPCEntity npcEntity && !npcEntity.isRemoved() ? npcEntity : null;
        } else {
            return null;
        }
    }

    private NPCEntity spawnRaider(ServerLevel level, ServerPlayer player, RaidData.Raid raid, BlockPos pos) {
        NPCClass byIdentifier = NPCClasses.getByIdentifier(ResourceLocation.fromNamespaceAndPath("civilization", "raider_" + raid.type.id));
        if (byIdentifier == null) {
            Civilization.LOG.error("The raider_{} NPC class was not loaded", raid.type.id);
            return null;
        } else {
            var numbers = party(player).stream().map(Pokemon::getLevel).toList();
            int n = numbers.isEmpty() ? 5 : (int)Math.round(numbers.stream().mapToInt(Integer::intValue).average().orElse(5.0));
            NPCEntity npcEntity = new NPCEntity(level);
            npcEntity.setNpc(byIdentifier);
            npcEntity.moveTo(pos.getX() + 0.5, pos.getY(), pos.getZ() + 0.5, player.getYRot() + 180.0F, 0.0F);
            npcEntity.initialize(n);
            npcEntity.getAppliedAspects().add(Looks.raiderAspect(npcEntity.getRandom(), raid.type));
            npcEntity.updateAspects();
            npcEntity.setCustomName(Lang.tr("raid.name." + raid.type.id).withStyle(ChatFormatting.RED));
            Walking.calm(npcEntity, 0.3);
            if (raid.team.isEmpty()) {
                raid.team.addAll(pickTeam(npcEntity.getRandom(), raid.type, n));
            }

            NPCPartyStore npcPartyStore = new NPCPartyStore(npcEntity);

            for (String text : raid.team) {
                npcPartyStore.add(PokemonProperties.Companion.parse(text).create());
            }

            npcEntity.setParty(npcPartyStore);
            npcEntity.setSkill(2);
            npcEntity.setInvulnerable(Boolean.TRUE);
            npcEntity.setPersistenceRequired();
            npcEntity.getPersistentData().putString("civilization_raid", raid.id.toString());
            raid.raiderId = npcEntity.getUUID();
            return !level.addFreshEntity(npcEntity) ? null : npcEntity;
        }
    }

    private static List<String> pickTeam(RandomSource random, RaidType raidType, int n) {
        int count = n < 15 ? 1 + random.nextInt(2) : (n < 30 ? 2 + random.nextInt(2) : (n < 50 ? 3 + random.nextInt(2) : 4 + random.nextInt(3)));
        ArrayList<List<RaidType.Stage>> stageses = new ArrayList<>(raidType.lines);
        Util.shuffle(stageses, random);
        if (raidType == RaidType.MENTALISTAS) {
            stageses.remove(raidType.lines.get(0));
            stageses.add(0, raidType.lines.get(0));
        }

        ArrayList arrayList = new ArrayList();

        for (int i = 0; i < count; i++) {
            List<RaidType.Stage> stages = stageses.get(i % stageses.size());
            int index = Math.max(3, Math.min(100, n - 3 + random.nextInt(5)));
            String species = ((RaidType.Stage)stages.get(0)).species();

            for (RaidType.Stage stage : stages) {
                if (index >= stage.fromLevel() && PokemonSpecies.getByName(stage.species()) != null) {
                    species = stage.species();
                }
            }

            String text = species.equals("abra") ? " moves=confusion" : "";
            arrayList.add(species + " level=" + index + text);
        }

        return arrayList;
    }

    private static BlockPos spawnPoint(ServerPlayer player) {
        ServerLevel level = player.serverLevel();

        for (int i = 0; i < 12; i++) {
            double amount = player.getRandom().nextDouble() * Math.PI * 2.0;
            int n = 14 + player.getRandom().nextInt(8);
            int count = (int)Math.floor(player.getX() + Math.cos(amount) * n);
            int index = (int)Math.floor(player.getZ() + Math.sin(amount) * n);
            if (level.hasChunk(count >> 4, index >> 4)) {
                int height = level.getHeight(Types.MOTION_BLOCKING_NO_LEAVES, count, index);
                if (Math.abs(height - player.getY()) <= 8.0) {
                    return new BlockPos(count, height, index);
                }
            }
        }

        return player.blockPosition();
    }

    private static List<Pokemon> party(ServerPlayer player) {
        ArrayList arrayList = new ArrayList();

        for (Pokemon pokemon : Cobblemon.INSTANCE.getStorage().getParty(player)) {
            arrayList.add(pokemon);
        }

        return arrayList;
    }

    @SubscribeEvent
    public void onInteract(EntityInteract entityInteract) {
        if (entityInteract.getEntity() instanceof ServerPlayer player && entityInteract.getTarget() instanceof NPCEntity npcEntity) {
            if (npcEntity.getPersistentData().contains("civilization_raid")) {
                entityInteract.setCanceled(true);
                entityInteract.setCancellationResult(InteractionResult.SUCCESS);
                if (entityInteract.getHand() == InteractionHand.MAIN_HAND) {
                    RaidData raidData = RaidData.get(player.server);
                    RaidData.Raid raid = raidData.raids.get(player.getUUID());
                    if (raid == null || !npcEntity.getUUID().equals(raid.raiderId)) {
                        tell(player, Lang.tr("raid.not_yours"), ChatFormatting.GRAY);
                    } else if (raid.state == RaidData.State.CAMPING) {
                        this.fight(raidData, player, raid, npcEntity);
                    }
                }
            }
        }
    }

    @SubscribeEvent
    public void onJoin(EntityJoinLevelEvent event) {
        if (!event.getLevel().isClientSide() && event.getEntity() instanceof NPCEntity npcEntity) {
            if (npcEntity.getPersistentData().contains("civilization_raid")) {
                MinecraftServer server = event.getLevel().getServer();
                boolean anyMatch = RaidData.get(server).raids.values().stream().anyMatch(raid -> npcEntity.getUUID().equals(raid.raiderId));
                if (!anyMatch) {
                    event.setCanceled(true);
                }
            }
        }
    }

    @SubscribeEvent
    public void onCommands(RegisterCommandsEvent event) {
        event.getDispatcher()
            .register(
                Commands.literal("civilization")
                    .then(
                        Commands.literal("invade")
                            .requires(source -> source.hasPermission(2))
                            .executes(context -> this.command(context.getSource(), null))
                            .then(
                                Commands.argument("type", StringArgumentType.word())
                                    .suggests((context, suggestionsBuilder) -> CommandWords.suggest(context.getSource(), suggestionsBuilder, Arrays.stream(RaidType.values()).map(raidType -> CommandWords.en(raidType.id)).toList()))
                                    .executes(context -> this.command(context.getSource(), StringArgumentType.getString(context, "type")))
                            )
                    )
            );
    }

    private int command(CommandSourceStack source, String text) throws CommandSyntaxException {
        ServerPlayer player = source.getPlayerOrException();
        RaidData raidData = RaidData.get(source.getServer());
        if (raidData.raids.containsKey(player.getUUID())) {
            source.sendFailure(Lang.tr("raid.already"));
            return 0;
        } else {
            RaidType raidType = text == null ? RaidType.values()[player.getRandom().nextInt(RaidType.values().length)] : RaidType.byId(text);
            if (raidType == null) {
                source.sendFailure(Lang.tr("raid.unknown_type", text));
                return 0;
            } else if (party(player).isEmpty()) {
                source.sendFailure(Lang.tr("raid.need_pokemon"));
                return 0;
            } else {
                this.start(raidData, player, raidType);
                return 1;
            }
        }
    }

    private static int minutes(int n) {
        return n * 60 * 20;
    }

    private static void tell(ServerPlayer player, MutableComponent text, ChatFormatting chatFormatting) {
        player.sendSystemMessage(text.withStyle(chatFormatting));
    }

    private interface Outcome {
        void apply(RaidData raidData, ServerPlayer player, RaidData.Raid raid);
    }
}
