package com.civilization;

import com.mojang.brigadier.suggestion.Suggestions;
import com.mojang.brigadier.suggestion.SuggestionsBuilder;
import com.mojang.brigadier.tree.CommandNode;
import com.mojang.brigadier.tree.LiteralCommandNode;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import net.minecraft.commands.CommandSourceStack;
import net.minecraft.commands.SharedSuggestionProvider;
import net.minecraft.server.TickTask;
import net.minecraft.server.level.ServerPlayer;
import net.neoforged.bus.api.EventPriority;
import net.neoforged.bus.api.SubscribeEvent;
import net.neoforged.neoforge.event.RegisterCommandsEvent;
import net.neoforged.neoforge.event.entity.player.ClientInformationUpdatedEvent;

/**
 * Comandos nos dois idiomas. O nome principal é o inglês, que funciona para todos; os nomes em português abaixo fazem o
 * mesmo e aparecem pra quem joga em português (e funcionam em blocos de comando e no console).
 */
final class CommandWords {
    static final CommandWords INSTANCE = new CommandWords();

    // caminho em inglês e a última palavra dele em português
    private static final String[][] ALIASES = {
        {"clan create", "criar"}, {"clan invite", "convidar"}, {"clan join", "entrar"}, {"clan leave", "sair"}, {"clan kick", "expulsar"},
        {"clan leader", "lider"}, {"clan promote", "promover"}, {"clan demote", "rebaixar"}, {"clan tag", "sigla"}, {"clan color", "cor"},
        {"clan list", "lista"}, {"clan disband", "desfazer"},
        {"city allow", "permitir"}, {"city remove", "remover"}, {"city escort", "escolta"}, {"city patrol", "ronda"},
        {"city reputation", "reputacao"}, {"city relations", "relacoes"}, {"city", "cidade"},
        {"civilization watch", "assistir"},
        {"civilization npc talk", "conversar"}, {"civilization npc hug", "abracar"}, {"civilization npc fight", "brigar"},
        {"civilization npc release", "soltar"}, {"civilization npc recall", "guardar"}, {"civilization npc catch", "capturar"},
        {"civilization npc battle", "batalhar"}, {"civilization npc pet", "carinho"}, {"civilization npc fetch", "buscar"},
        {"civilization npc run", "correr"}, {"civilization npc dance", "dancar"},
        {"civilization invasion stop", "parar"}, {"civilization invasion", "invasao"},
        {"civilization peddler", "mascate"}, {"civilization traveler", "viajante"}, {"civilization thieves", "ladroes"},
        {"civilization npc_city", "cidade_npc"},
        {"civilization caravan ambush", "assalto"}, {"civilization caravan", "caravana"},
        {"civilization psychopath create", "criar"}, {"civilization psychopath now", "agora"}, {"civilization psychopath", "psicopata"},
        {"civilization romance affair", "trair"}, {"civilization romance expose separate", "separar"},
        {"civilization romance expose fight", "brigar"}, {"civilization romance expose forgive", "perdoar"}, {"civilization romance expose", "flagrar"},
        {"civilization war attack", "atacar"}, {"civilization war stop", "parar"}, {"civilization war", "guerra"},
        {"civilization relations day", "dia"}, {"civilization relations bond", "laco"}, {"civilization relations battle", "batalha"},
        {"civilization relations", "relacoes"}, {"civilization reputation", "reputacao"}
    };

    // valores escritos nos comandos: português -> inglês
    private static final Map<String, String> VALUES = new HashMap<>();

    static {
        String[] pairs = {
            "desligado", "off", "fora", "outsiders", "todos", "all",
            "oficiais", "officers", "membros", "members", "permitidos", "allowed", "construir", "build", "usar", "use",
            "branco", "white", "cinza", "gray", "cinza_escuro", "dark_gray", "vermelho", "red", "vermelho_escuro", "dark_red", "dourado", "gold",
            "amarelo", "yellow", "verde", "green", "verde_escuro", "dark_green", "ciano", "aqua", "ciano_escuro", "dark_aqua", "azul", "blue",
            "azul_escuro", "dark_blue", "rosa", "light_purple", "roxo", "dark_purple",
            "incendiarios", "arsonists", "arqueiros", "archers", "catadores", "scavengers", "assaltantes", "robbers", "cacadores", "hunters",
            "piratas", "pirates", "coveiros", "gravediggers", "mentalistas", "mentalists"
        };
        for (int i = 0; i < pairs.length; i += 2) {
            VALUES.put(pairs[i], pairs[i + 1]);
        }
    }

    private CommandWords() {
    }

    // o valor em inglês, escrito em qualquer um dos dois idiomas
    static String en(String word) {
        return VALUES.getOrDefault(word, word);
    }

    private static boolean portuguese(CommandSourceStack source) {
        return source.getEntity() instanceof ServerPlayer player && Names.portuguese(player);
    }

    // o valor no idioma de quem usa o comando
    static String word(CommandSourceStack source, String en) {
        if (portuguese(source)) {
            for (Map.Entry<String, String> e : VALUES.entrySet()) {
                if (e.getValue().equals(en)) {
                    return e.getKey();
                }
            }
        }

        return en;
    }

    static CompletableFuture<Suggestions> suggest(CommandSourceStack source, SuggestionsBuilder builder, List<String> values) {
        return SharedSuggestionProvider.suggest(values.stream().map(v -> word(source, v)), builder);
    }

    // depois que todos os comandos do mod foram registrados
    // trocar o idioma no meio do jogo reenvia os comandos, pros nomes em português aparecerem ou sumirem na hora
    @SubscribeEvent
    public void onLanguage(ClientInformationUpdatedEvent event) {
        if (event.getOldInformation().language().equals(event.getUpdatedInformation().language())) {
            return;
        }

        // O jogador só passa a ter o idioma novo depois do evento, por isso o envio fica pra próxima tarefa do servidor.
        ServerPlayer player = event.getEntity();
        player.server.tell(new TickTask(player.server.getTickCount(), () -> {
            if (player.connection != null && !player.hasDisconnected()) {
                player.server.getCommands().sendCommands(player);
            }
        }));
    }

    @SubscribeEvent(priority = EventPriority.LOWEST)
    public void onCommands(RegisterCommandsEvent event) {
        for (String[] alias : ALIASES) {
            CommandNode<CommandSourceStack> parent = event.getDispatcher().getRoot();
            CommandNode<CommandSourceStack> node = null;
            for (String part : alias[0].split(" ")) {
                parent = node == null ? parent : node;
                node = parent.getChild(part);
                if (node == null) {
                    break;
                }
            }

            if (node == null) {
                Civilization.LOG.warn("Command /{} is missing, its translation was skipped", alias[0]);
                continue;
            }

            var original = node;
            var copy = new LiteralCommandNode<CommandSourceStack>(alias[1], node.getCommand(),
                s -> original.canUse(s) && (!(s.getEntity() instanceof ServerPlayer) || portuguese(s)), node.getRedirect(), node.getRedirectModifier(), node.isFork());
            node.getChildren().forEach(copy::addChild);
            parent.addChild(copy);
        }
    }
}
