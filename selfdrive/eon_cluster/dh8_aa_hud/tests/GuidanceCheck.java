package ai.comma.dh8aahud;

/** PC check of the log parser and of the 0x115 bytes the head unit builds from a frame. */
public final class GuidanceCheck {
    private static final String P = "D/GPMLocalService( 1234): ";

    /** ClusterService.NaviCluster.updateTBTInfo of ST.DH.KR.E553.251022. */
    static String bytes(HudFrame f) {
        int tenths = (int) ((10f * f.distance) % 10f);
        int dist = (short) (int) f.distance & 0xFFFF;
        int level = f.barErr == -1 ? 15 : Math.round(f.bar / 10f);
        return String.format("%02x0000%02x%04x%02x%02x", f.displayType, Math.round(f.direction % 360f / 7.5f),
                dist, f.scale << 4, level << 4 | tenths);
    }

    private static void eq(Object got, Object want) {
        if (!want.equals(got)) {
            throw new AssertionError("got " + got + ", want " + want);
        }
    }

    public static void main(String[] a) {
        eq(bytes(HudFrame.off()), "08000000000000f0");
        eq(bytes(HudFrame.guidance(4, 2, 300, 100, "")), "0d00000c012c00a0");
        for (int m = 950; m < 99950; m += 10) {
            int t = Math.max(10, (m + 50) / 100);
            eq(bytes(HudFrame.guidance(4, 1, m, 100, "")), String.format("0d000024%04x10a%x", t / 10, t % 10));
        }
        eq(bytes(HudFrame.guidance(6, 3, 44, 5, "")), "1f00002400280010");

        Guidance g = new Guidance();
        eq(g.onLine(P + "onNextTurnDistance() distanceMeters : 500, timeSeconds : 30", 0), false);
        eq(g.onLine(P + "onStatus() status : 1", 0), true);
        eq(g.onLine(P + "onNextTurn() road : 서동탄역, 병점, turnSide : 1, event : 4", 0), true);
        eq(g.frame(0) == null, true);
        g.onLine(P + "onNextTurnDistance() distanceMeters : 500, timeSeconds : 30", 1);
        eq(g.frame(1).text, "서동탄역, 병점");
        eq(bytes(g.frame(1)), "0d00002401f400a0");
        // another name for the same turn keeps the bar
        g.onLine(P + "onNextTurn() road : null, turnSide : 1, event : 4", 2);
        g.onLine(P + "onNextTurnDistance() distanceMeters : 250, timeSeconds : 15", 3);
        eq(bytes(g.frame(3)), "0d00002400fa0050");
        eq(g.frame(3).text, "");
        // a second left turn further on restarts it
        g.onLine(P + "onNextTurnDistance() distanceMeters : 900, timeSeconds : 60", 4);
        eq(g.frame(4).bar, 100);
        eq(g.frame(4 + Guidance.IDLE_MS) == null, true);
        g.onLine(P + "onNextTurnDistance() distanceMeters : 800, timeSeconds : 60", 5 + Guidance.IDLE_MS);
        eq(g.frame(5 + Guidance.IDLE_MS) != null, true);
        long t = 10 + Guidance.IDLE_MS;
        g.onLine(P + "onStatus() status : 2", t);
        eq(g.frame(t) == null, true);
        g.onLine(P + "onNextTurn() road : x, turnSide : 2, event : 4", t + 100);
        g.onLine(P + "onNextTurnDistance() distanceMeters : 90, timeSeconds : 9", t + 200);
        eq(g.frame(t + 200) == null, true);
        // new route without a status line
        g.onLine(P + "onNextTurn() road : x, turnSide : 2, event : 4", t + 3000);
        g.onLine(P + "onNextTurnDistance() distanceMeters : 90, timeSeconds : 9", t + 3001);
        eq(g.frame(t + 3001) != null, true);
        g.onLine(P + "onByeByeRequest() reason : 1", t + 4000);
        eq(g.frame(t + 4000) == null, true);
        eq(g.onLine(P + "MSG_CONNECTED", t), false);
        eq(g.onLine("--------- beginning of /dev/log/main", t), false);
        System.out.println("GuidanceCheck OK");
    }
}
