import me.farouk.godlyvault.Layout;
import me.farouk.godlyvault.Tier;

/** Geometry check: every jump on every path is within vanilla sprint-jump reach. */
public class JumpCheck {
    public static void main(String[] args) {
        int bad = 0, jumps = 0;
        for (Tier t : Tier.values()) {
            double max = 0;
            for (int l = 0; l < 5; l++) {
                Layout.Pad[] p = Layout.pads(t, l);
                for (int i = 1; i < p.length; i++) {
                    var a = p[i - 1];
                    var b = p[i];
                    int gx = Math.max(0, Math.max(b.x0() - a.x1(), a.x0() - b.x1()) - 1);
                    int gz = b.z0() - a.z1() - 1;
                    int rise = b.dy() - a.dy();
                    double gap = Math.hypot(gx, gz);
                    double limit = rise > 1 ? 0 : rise == 1 ? 3.0 : 3.5;
                    jumps++;
                    // walking back for a missed secret must work too
                    double backLimit = rise < -1 ? 0 : rise == -1 ? 3.0 : 3.5;
                    if (gap > backLimit) {
                        bad++;
                        System.out.printf("BAD (backwards) %s level %d jump %d gap %.2f%n", t, l + 1, i, gap);
                    }
                    max = Math.max(max, gap);
                    if (gap > limit || b.x0() < 0 || b.x1() >= Layout.LANE_W) {
                        bad++;
                        System.out.printf("BAD %s level %d jump %d gap %.2f rise %d%n", t, l + 1, i, gap, rise);
                    }
                }
            }
            System.out.printf("%s: biggest gap %.2f blocks%n", t, max);
        }
        System.out.println(jumps + " jumps checked in both directions, " + bad + " bad");
        if (bad > 0) System.exit(1);
    }
}
