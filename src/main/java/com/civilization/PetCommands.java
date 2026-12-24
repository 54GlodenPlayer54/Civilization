package com.civilization;

import com.mojang.brigadier.context.CommandContext;
import com.mojang.brigadier.exceptions.CommandSyntaxException;
import net.minecraft.commands.CommandSourceStack;
import net.minecraft.commands.Commands;
import net.minecraft.core.BlockPos;
import net.minecraft.server.level.ServerLevel;
import net.neoforged.bus.api.SubscribeEvent;
import net.neoforged.neoforge.event.RegisterCommandsEvent;

/**
 * /civilization watch (para todos): entra na batalha de moradores mais perto.
 * /civilization npc ... (operadores): faz acontecer na hora, com os moradores mais perto, o que eles fazem sozinhos de vez em quando.
 */
final class PetCommands {
    static final PetCommands INSTANCE = new PetCommands();

    private PetCommands() {
    }

    @SubscribeEvent
    public void onCommands(RegisterCommandsEvent event) {
        var npc = Commands.literal("npc").requires(s -> s.hasPermission(2));
        for (String action : new String[]{"talk", "hug", "fight", "release", "recall", "catch", "battle", "pet", "fetch", "run", "dance"}) {
            npc.then(Commands.literal(action).executes(c -> this.act(c, action)));
        }

        event.getDispatcher().register(Commands.literal("civilization").then(npc)
            .then(Commands.literal("watch").executes(c -> {
                if (!Companion.get().watch(c.getSource().getPlayerOrException(), null)) {
                    c.getSource().sendFailure(Lang.tr("msg.watch_none"));
                    return 0;
                }

                return 1;
            })));
    }

    private int act(CommandContext<CommandSourceStack> c, String action) throws CommandSyntaxException {
        CommandSourceStack source = c.getSource();
        ServerLevel level = source.getLevel();
        VillageData.Village village = VillageData.get(source.getServer()).near(level, BlockPos.containing(source.getPosition()), Config.CITY_RADIUS.get());
        if (village == null) {
            source.sendFailure(Lang.tr("msg.psycho_no_village"));
            return 0;
        }

        // os mais perto de quem usou o comando primeiro
        java.util.List<Integer> near = new java.util.ArrayList<>();
        for (int i = 0; i < village.residents.size(); i++) {
            if (VillageManager.entity(level, village.residents.get(i).entityId) instanceof ResidentEntity body && !Life.busy(village.residents.get(i))
                && village.residents.get(i).scene == null && !Sleep.asleep(body)) {
                near.add(i);
            }
        }

        near.sort(java.util.Comparator.comparingDouble(i -> VillageManager.entity(level, village.residents.get(i).entityId).distanceToSqr(source.getPosition())));
        boolean done = switch (action) {
            case "talk", "hug", "fight" -> {
                if (near.size() < 2) {
                    yield false;
                }

                String topic = action.equals("hug") ? "friend1" : (action.equals("fight") ? "fight1" : null);
                Talk.begin(level, village, near.get(0), near.get(1), topic, action.equals("hug") ? ResidentEntity.HUGGING : -1);
                yield true;
            }
            default -> Companion.get().order(level, village, near, action);
        };
        if (!done) {
            source.sendFailure(Lang.tr("msg.npc_cannot"));
            return 0;
        }

        source.sendSuccess(() -> Lang.tr("msg.npc_done"), false);
        return 1;
    }
}
