package ai.comma.dh8aahud;

/**
 * Follows the turn guidance the stock Android Auto receiver logs (tag GPMLocalService):
 *   onNextTurn() road : R, turnSide : S, event : E
 *   onNextTurnDistance() distanceMeters : M, timeSeconds : T
 *   onStatus() status : 0 unavailable, 1 active, 2 inactive (3 rerouting on newer phones)
 * and says what the HUD should show. No Android classes, so it is tested on a PC.
 */
final class Guidance {
    static final String TAG = "GPMLocalService";
    /** No guidance from the phone for this long: give the HUD back. */
    static final long IDLE_MS = 180000;
    /** Leftover events right after guidance ended must not bring it back. */
    private static final long STOP_MS = 2000;

    private boolean haveTurn;
    private boolean stopped;
    private long stoppedAt;
    private long lastEventAt;
    private int event;
    private int side;
    private String road = "";
    private int startMeters;
    private int lastMeters = -1;
    private HudFrame frame;

    /** Frame to show now, or null when the HUD belongs to the stock navigation. */
    HudFrame frame(long now) {
        if (frame != null && now - lastEventAt >= IDLE_MS) {
            frame = null;
        }
        return frame;
    }

    /** @return true when the line was guidance or the end of it */
    boolean onLine(String line, long now) {
        int tag = line.indexOf(TAG);
        int body = tag < 0 ? -1 : line.indexOf("): ", tag);
        if (body < 0) {
            return false;
        }
        String msg = line.substring(body + 3);
        if (msg.startsWith("onNextTurn() road : ")) {
            return onTurn(msg.substring("onNextTurn() road : ".length()), now);
        }
        if (msg.startsWith("onNextTurnDistance() distanceMeters : ")) {
            return onDistance(leadingInt(msg.substring("onNextTurnDistance() distanceMeters : ".length())), now);
        }
        if (msg.startsWith("onStatus() status : ")) {
            int status = leadingInt(msg.substring("onStatus() status : ".length()));
            if (status == 1) {
                stopped = false;
                lastEventAt = now;
            } else {
                stop(now);
                stopped = status != 3;
            }
            return true;
        }
        if (msg.startsWith("onByeByeRequest()") || msg.startsWith("onDestroy()")
                || msg.startsWith("MSG_DISCONNECTED We will disconnect")) {
            stop(now);
            return true;
        }
        return false;
    }

    private boolean onTurn(String rest, long now) {
        int sideAt = rest.lastIndexOf(", turnSide : ");
        int eventAt = rest.lastIndexOf(", event : ");
        if (sideAt < 0 || eventAt < sideAt) {
            return false;
        }
        int newSide = leadingInt(rest.substring(sideAt + ", turnSide : ".length()));
        int newEvent = leadingInt(rest.substring(eventAt + ", event : ".length()));
        if (newSide < 0 || newEvent < 0 || stillStopped(now)) {
            return false;
        }
        // TMAP changes the name every few seconds for the same turn: only another turn restarts the bar.
        if (!haveTurn || newSide != side || newEvent != event) {
            startMeters = 0;
            lastMeters = -1;
        }
        haveTurn = true;
        side = newSide;
        event = newEvent;
        road = rest.substring(0, sideAt).trim();
        if (road.equals("null")) {
            road = "";
        }
        lastEventAt = now;
        return true;
    }

    private boolean onDistance(int meters, long now) {
        if (meters < 0 || !haveTurn || stillStopped(now)) {
            return false;
        }
        // Further away than before: the next turn of the same kind.
        if (startMeters <= 0 || (lastMeters >= 0 && meters > lastMeters + Math.max(120, lastMeters / 2))) {
            startMeters = meters;
        }
        lastMeters = meters;
        int percent = startMeters <= 0 ? 0 : (int) Math.min(100L, 100L * meters / startMeters);
        frame = HudFrame.guidance(event, side, meters, percent, road);
        lastEventAt = now;
        return true;
    }

    private boolean stillStopped(long now) {
        if (stopped && now - stoppedAt >= STOP_MS) {
            stopped = false;   // apps that start a new route without status 1
        }
        return stopped;
    }

    private void stop(long now) {
        stopped = true;
        stoppedAt = now;
        haveTurn = false;
        road = "";
        startMeters = 0;
        lastMeters = -1;
        frame = null;
    }

    private static int leadingInt(String s) {
        int end = 0;
        while (end < s.length() && end < 9 && s.charAt(end) >= '0' && s.charAt(end) <= '9') {
            end++;
        }
        return end == 0 ? -1 : Integer.parseInt(s.substring(0, end));
    }
}
