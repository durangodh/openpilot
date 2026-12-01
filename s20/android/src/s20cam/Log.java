package s20cam;

public final class Log {
  private Log() {}
  public static void i(String s) { System.out.println("[s20cam] " + s); System.out.flush(); }
  public static void w(String s) { System.err.println("[s20cam] WARN " + s); System.err.flush(); }
}
