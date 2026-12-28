package me.farouk.godlyvault;

public enum Tier {
    EASY("§aEasy"), MEDIUM("§6Medium"), HARD("§cHard");

    public final String label;
    Tier(String label) { this.label = label; }
    public String key() { return name().toLowerCase(java.util.Locale.ROOT); }

    public static Tier parse(String s) {
        for (Tier t : values()) if (t.name().equalsIgnoreCase(s)) return t;
        return null;
    }
}
