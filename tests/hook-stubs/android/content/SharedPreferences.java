package android.content;

/** Host fixture for the hook-library store. */
public interface SharedPreferences {
    String getString(String key, String fallback);
    long getLong(String key, long fallback);
    Editor edit();

    interface Editor {
        Editor putString(String key, String value);
        Editor putLong(String key, long value);
        boolean commit();
    }
}
