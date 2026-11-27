package com.zwbd.agentnexus.sdui.orchestration.model;

/** A menu selection is a local UI event, separate from physical navigation buttons. */
public final class MenuInteraction {
    public static final String PREFIX = "menu.item.";

    private MenuInteraction() { }

    public static boolean isMenu(String interaction) {
        return interaction != null && interaction.startsWith(PREFIX);
    }

    public static int itemIndex(String interaction) {
        if (!isMenu(interaction)) return -1;
        try {
            int ordinal = Integer.parseInt(interaction.substring(PREFIX.length()));
            return ordinal >= 1 && ordinal <= 5 ? ordinal - 1 : -1;
        } catch (NumberFormatException error) {
            return -1;
        }
    }
}
