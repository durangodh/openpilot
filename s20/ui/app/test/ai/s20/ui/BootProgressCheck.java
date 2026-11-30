package ai.s20.ui;

/** s20/ui/test_boot_progress.py: BootProgress on made-up boot_marks */
public final class BootProgressCheck {
  public static void main(String[] a) {
    String prev = "autostart_start 20\nlaunch_start 21\ncamera_ready 26\nopenpilot_launch 28\nscreen_app 40\ns20uid_start 40\n"
        + "ui_first_write 50\nopenpilot_ready 70\n";  // 30 s from autostart to the first screen data
    double[] e = BootProgress.expected(BootProgress.parse(prev));
    check(e[5] == 30 && e[3] == 8, "weights from the last boot");
    BootProgress b = new BootProgress(prev);
    check(b.update("", 5) == 0, "nothing yet");
    check(b.update("autostart_start 100\n", 100.5) == 1, "just started");
    int p1 = b.update("autostart_start 100\nlaunch_start 101\n", 103);
    check(p1 >= 9 && p1 <= 11, "launching: " + p1);
    int wait = b.update("autostart_start 100\nlaunch_start 101\n", 200);  // stuck before camera_ready
    check(wait < 100 * 6 / 30, "waits below the next stage: " + wait);
    check(b.update("autostart_start 100\nlaunch_start 101\n", 101) == wait, "never goes back");
    int p2 = b.update("autostart_start 100\nlaunch_start 101\ncamera_ready 106\nopenpilot_launch 108\ns20uid_start 118\n", 119);
    check(p2 >= 66 && p2 <= 70, "s20uid up: " + p2);
    check(b.update("autostart_start 100\nlaunch_start 101\ncamera_ready 106\nopenpilot_launch 108\ns20uid_start 118\nui_first_write 126\n", 126) == 100, "ready");
    // a restart (new autostart_start) starts again from 0
    check(b.update("autostart_start 100\nui_first_write 126\nautostart_start 300\n", 300.2) == 0, "restart");
    // the last boot built for 600 s: the build is not in the weights
    double[] eb = BootProgress.expected(BootProgress.parse("autostart_start 0\nlaunch_start 1\nbuild_start 2\nbuild_done 602\n"
        + "camera_ready 606\nopenpilot_launch 608\ns20uid_start 618\nui_first_write 628\n"));
    check(eb[5] == 28 && eb[2] == 6, "build taken out: " + eb[5] + " " + eb[2]);
    // no last boot: defaults, still increasing
    double[] ed = BootProgress.expected(BootProgress.parse(null));
    for (int i = 1; i < ed.length; i++) check(ed[i] > ed[i - 1], "defaults increase");
    System.out.println("boot progress checks ok");
  }

  static void check(boolean ok, String what) { if (!ok) throw new RuntimeException("FAIL " + what); }
}
