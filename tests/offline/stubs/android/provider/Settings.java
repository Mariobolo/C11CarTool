package android.provider;
import android.content.ContentResolver;
public final class Settings {
    public static final class Global {
        public static volatile String lock = null;
        public static volatile String gear = null;
        public static String getString(ContentResolver cr, String name) {
            if ("strCarVehicleLock".equals(name)) return lock;
            if ("gear_level".equals(name)) return gear;
            return null;
        }
    }
}