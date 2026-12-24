package com.civilization;

import net.minecraft.core.HolderLookup.Provider;
import net.minecraft.network.chat.Component;
import net.minecraft.network.chat.MutableComponent;
import net.minecraft.network.chat.Component.Serializer;

final class Lang {
    static MutableComponent tr(String text, Object... values) {
        Object[] args = values;
        for (int i = 0; i < values.length; i++) {
            // nomes de moradores e de cidades de NPC aparecem no idioma de quem lê
            if (values[i] instanceof String name) {
                Component shown = Names.known(name);
                if (shown != null) {
                    args = args == values ? values.clone() : args;
                    args[i] = shown;
                }
            }
        }

        return Component.translatable("civilization." + text, args);
    }

    static String json(Component text, Provider registries) {
        return Serializer.toJson(text, registries);
    }

    static Component read(String text, Provider registries) {
        MutableComponent line = text.isEmpty() ? null : Serializer.fromJson(text, registries);
        return line == null ? Component.empty() : line;
    }
}
