package ai.comma.dh8aahud;

/** One set of NavigationCluster.updateTBTInfo arguments (M-CAN 0x115) plus the text line. */
final class HudFrame {
    final int displayType;
    final float direction;   // clockwise degrees; the head unit sends it / 7.5
    final float distance;
    final int scale;         // 0 m, 1 km
    final int bar;           // percent left, 100 far .. 10 at the turn
    final int barErr;
    final String text;

    private HudFrame(int displayType, float direction, float distance, int scale, int bar, int barErr, String text) {
        this.displayType = displayType;
        this.direction = direction;
        this.distance = distance;
        this.scale = scale;
        this.bar = bar;
        this.barErr = barErr;
        this.text = text;
    }

    /** The head unit's own "no guidance" frame: 08 00 00 00 00 00 00 f0. */
    static HudFrame off() {
        return new HudFrame(8, 0f, 0f, 0, 0, -1, "");
    }

    static HudFrame guidance(int event, int side, int meters, int percent, String road) {
        int[] turn = turn(event, side);
        int m = Math.max(0, meters);
        int scale = 0;
        float distance;
        if (m >= 99950) {
            scale = 1;
            distance = Math.min(65534, (m + 500) / 1000);
        } else if (m >= 950) {
            scale = 1;
            int tenths = Math.max(10, (m + 50) / 100);
            // the head unit truncates to a tenth; stay clear of float rounding below it
            distance = tenths / 10f + 0.02f;
        } else if (m >= 300) {
            distance = (m + 50) / 100 * 100;
        } else if (m >= 10) {
            distance = m / 10 * 10;
        } else {
            distance = m == 0 ? 0 : m <= 7 ? 5 : 10;
        }
        int bar = Math.max(1, Math.min(10, percent / 10)) * 10;
        String text = road == null ? "" : road.length() > 28 ? road.substring(0, 28) : road;
        return new HudFrame(turn[0], turn[1] * 7.5f, distance, scale, bar, 0, text);
    }

    /** Android Auto NextTurnEnum + TurnSide (1 left, 2 right) to {display type, direction step}. */
    private static int[] turn(int event, int side) {
        boolean left = side == 1;
        boolean right = side == 2;
        switch (event) {
            case 3:   // slight turn
            case 9:   // fork
            case 10:  // merge
                return left ? new int[] {0x0D, 0x2A} : right ? new int[] {0x0D, 0x06} : straight();
            case 4:
                return left ? new int[] {0x0D, 0x24} : right ? new int[] {0x0D, 0x0C} : straight();
            case 5:   // sharp turn
                return left ? new int[] {0x0D, 0x1E} : right ? new int[] {0x0D, 0x12} : straight();
            case 6:   // U-turn: to the left unless the phone says right (Korea drives on the right)
                return right ? new int[] {0x10, 0x0C} : new int[] {0x1F, 0x24};
            case 7:   // on ramp
            case 8:   // off ramp
                return left ? new int[] {0x12, 0x24} : right ? new int[] {0x11, 0x0C} : straight();
            case 11:  // roundabout
            case 12:
            case 13:
                return left ? new int[] {0x20, 0x24} : new int[] {0x20, 0x0C};
            case 19:  // destination
                return new int[] {left ? 0x72 : right ? 0x71 : 0x70, 0};
            default:
                return straight();
        }
    }

    private static int[] straight() {
        return new int[] {0x0D, 0};
    }
}
