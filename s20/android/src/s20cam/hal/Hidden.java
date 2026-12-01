package s20cam.hal;

import android.os.Binder;
import android.os.IBinder;

import java.lang.reflect.Method;

/** Hidden platform calls the direct camera HAL bridge needs (app_process may use them; the SDK cannot compile them). */
public final class Hidden {
  private Hidden() {}
  private static Method markVintf;
  private static boolean warned;

  /**
   * Binder.markVintfStability(): a binder we hand to a vendor HAL (our camera device callback) must be marked VINTF, or
   * the HAL's calls into it are refused ("system stability binder in a vendor stability context").
   */
  public static void markVintfStability(Binder b) {
    try {
      if (markVintf == null) markVintf = Binder.class.getMethod("markVintfStability");
      markVintf.invoke(b);
    } catch (Throwable t) {
      if (!warned) { warned = true; s20cam.Log.w("hal: Binder.markVintfStability failed: " + t); }
    }
  }

  /** ServiceManager.waitForDeclaredService(name) (a declared VINTF HAL), else getService(name) */
  public static IBinder service(String name) throws Exception {
    Class<?> sm = Class.forName("android.os.ServiceManager");
    try {
      IBinder b = (IBinder) sm.getMethod("waitForDeclaredService", String.class).invoke(null, name);
      if (b != null) return b;
    } catch (NoSuchMethodException ignored) {}
    return (IBinder) sm.getMethod("getService", String.class).invoke(null, name);
  }
}
