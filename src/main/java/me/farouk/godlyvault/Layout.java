package me.farouk.godlyvault;

/** Pure geometry, no Bukkit imports, so the jumps can be tested without a server. */
public final class Layout {
    private Layout() {}

    public static final int LANE_W = 9, LANE_PITCH = 10, SIZE_X = 31, SIZE_Y = 13, SIZE_Z = 141;
    public static final int FLOOR_Y = 4;   // platform block height above the arena origin
    public static final int CEIL_Y = 12;

    /** segments: L1, L2, L3, TREASURY, L4, L5, FINAL */
    public static final int[] SEG_Z = {0, 24, 48, 72, 81, 105, 129};
    public static final int[] SEG_LEN = {24, 24, 24, 9, 24, 24, 10};
    public static final int[] LEVEL_SEG = {0, 1, 2, 4, 5};
    public static final String[] SEG_KEY = {"level1", "level2", "level3", "treasury", "level4", "level5", "final"};
    public static final String[] LEVEL_NAME = {
        "Steps of Mortals", "Gardens of Olympus", "Forge of Hephaestus", "Frozen Depths of Poseidon", "Ascent of Zeus"};

    /** A platform: x and z inclusive, dy relative to FLOOR_Y. */
    public record Pad(int x0, int x1, int z0, int z1, int dy) {}

    private static final int[][] EASY_X = {{4,4,4,4}, {3,5,3,4}, {4,3,5,4}, {5,4,3,4}, {2,4,6,4}};
    private static final int[][] MED_X  = {{3,5,3,4}, {2,4,6,4}, {6,4,2,4}, {3,5,7,5}, {2,4,6,4}};
    private static final int[][] HARD_X = {{3,5,3}, {2,4,6}, {6,4,2}, {3,5,3}, {2,4,2}};
    private static final int[][] EASY_DY = {{0,0,0,0}, {0,1,1,0}, {1,1,0,0}, {0,0,1,0}, {0,1,1,0}};
    private static final int[][] HARD_DY = {{0,0,0}, {-1,-1,-1}, {0,0,0}, {-1,-1,-1}, {0,0,0}};

    /** level is 0..4. Returns start platform, stepping pads, end platform, in order. */
    public static Pad[] pads(Tier tier, int level) {
        int[] zs = tier == Tier.HARD ? new int[]{7, 11, 15} : new int[]{6, 9, 12, 15};
        int[] xs = switch (tier) { case EASY -> EASY_X[level]; case MEDIUM -> MED_X[level]; case HARD -> HARD_X[level]; };
        int[] dy = tier == Tier.HARD ? HARD_DY[level] : EASY_DY[level];
        int half = tier == Tier.EASY ? 1 : 0;
        Pad[] out = new Pad[zs.length + 2];
        out[0] = new Pad(0, LANE_W - 1, 0, 3, 0);
        for (int i = 0; i < zs.length; i++) out[i + 1] = new Pad(xs[i] - half, xs[i] + half, zs[i], zs[i], dy[i]);
        out[out.length - 1] = new Pad(0, LANE_W - 1, 18, 22, 0);
        return out;
    }
}
