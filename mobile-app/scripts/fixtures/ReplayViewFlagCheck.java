import android.content.ContentProvider;
import android.content.ContentResolver;
import android.content.ContentValues;
import android.database.Cursor;
import android.database.sqlite.SQLiteDatabase;
import android.net.Uri;
import com.ft.sdk.garble.db.FTContentProvider;
import com.ft.sdk.garble.db.FTDBManager;
import com.ft.sdk.garble.db.FTSQL;
import java.lang.reflect.Field;

/** Actual SDK + Android SQLite; isolated in-memory DB, no demo data or uploads. */
public class ReplayViewFlagCheck {
  static int checks;
  static void check(boolean ok, String message) {
    checks++;
    if (!ok) throw new AssertionError(message);
  }
  static void field(Class<?> type, Object instance, String name, Object value) throws Exception {
    Field field = type.getDeclaredField(name);
    field.setAccessible(true);
    field.set(instance, value);
  }
  static class Provider extends ContentProvider {
    final SQLiteDatabase db = SQLiteDatabase.create(null);
    Cursor lastCursor;
    boolean failUpdate;
    int updateCalls;
    Provider() { db.execSQL(FTSQL.FT_TABLE_VIEW_CREATE); }
    public boolean onCreate() { return true; }
    public Cursor query(Uri uri, String[] projection, String selection, String[] args, String order) {
      lastCursor = db.query(FTSQL.FT_TABLE_VIEW, projection, selection, args, null, null, order);
      return lastCursor;
    }
    public int update(Uri uri, ContentValues values, String selection, String[] args) {
      updateCalls++;
      if (failUpdate) throw new IllegalStateException("fixture update failure");
      return db.update(FTSQL.FT_TABLE_VIEW, values, selection, args);
    }
    public Uri insert(Uri uri, ContentValues values) { throw new UnsupportedOperationException(); }
    public int delete(Uri uri, String selection, String[] args) { throw new UnsupportedOperationException(); }
    public String getType(Uri uri) { return null; }
    String attr(String id) {
      try (Cursor cursor = db.query(FTSQL.FT_TABLE_VIEW, new String[]{FTSQL.RUM_COLUMN_EXTRA_ATTR},
          "id=?", new String[]{id}, null, null, null)) {
        return cursor.moveToFirst() ? cursor.getString(0) : null;
      }
    }
    void add(String id) {
      ContentValues values = new ContentValues();
      values.put(FTSQL.RUM_COLUMN_ID, id);
      values.put(FTSQL.RUM_COLUMN_EXTRA_ATTR, "{\"session_has_replay\":false}");
      db.insertOrThrow(FTSQL.FT_TABLE_VIEW, null, values);
    }
  }
  public static void main(String[] args) throws Exception {
    Thread.setDefaultUncaughtExceptionHandler((thread, error) -> {
      error.printStackTrace();
      System.exit(1);
    });
    boolean baseline = args.length == 1 && args[0].equals("official");
    com.ft.sdk.garble.utils.LogUtils.setDebug(false);
    android.os.Looper.prepareMainLooper();
    Class<?> activityThread = Class.forName("android.app.ActivityThread");
    Object thread = activityThread.getMethod("systemMain").invoke(null);
    android.content.Context context = (android.content.Context)
        activityThread.getMethod("getSystemContext").invoke(thread);
    android.app.Application application = new android.app.Application();
    java.lang.reflect.Method attach = android.app.Application.class.getDeclaredMethod("attach", android.content.Context.class);
    attach.setAccessible(true);
    attach.invoke(application, context);
    field(activityThread, thread, "mInitialApplication", application);
    Provider provider = new Provider();
    android.content.pm.ProviderInfo info = new android.content.pm.ProviderInfo();
    info.authority = "replay.flag.fixture";
    info.exported = true;
    provider.attachInfo(context, info);
    // The local resolver delegates directly, with no installed application/provider.
    ContentResolver resolver = ContentResolver.wrap(provider);
    field(FTContentProvider.class, null, "authority", "replay.flag.fixture");
    field(FTContentProvider.class, null, "URI_VIEW_DATA", Uri.parse("content://replay.flag.fixture/view_data"));
    Class<?> unsafeType = Class.forName("sun.misc.Unsafe");
    Field singleton = unsafeType.getDeclaredField("theUnsafe");
    singleton.setAccessible(true);
    Object unsafe = singleton.get(null);
    FTDBManager manager = (FTDBManager) unsafeType.getMethod("allocateInstance", Class.class)
        .invoke(unsafe, FTDBManager.class);
    field(FTDBManager.class, manager, "contentProvider", resolver);
    String[] ids = {"15fb54ed46644f4b80c21a103c6c927e", "babbb5ae1b43454ea03f3a2a11e1c1bb",
        "0abcdef123456789", "2147483648abcdef", "00000000000000000000000000000000", "a' OR 1=1 --"};
    String replay = "{\"session_has_replay\":true,\"context\":\"preserved\"}";
    int reproduced = 0;
    for (String id : ids) {
      provider.add(id);
      manager.updateViewExtraAttr(id, replay);
      boolean persisted = replay.equals(provider.attr(id));
      System.out.println("id=" + id + " replayPersisted=" + persisted);
      if (baseline && !persisted) reproduced++;
      else check(persisted, "Replay flag lost for " + id);
      check(provider.lastCursor.isClosed(), "cursor leaked for " + id);
    }
    check(replay.equals(provider.attr(ids[0])), "numeric-ID positive control");
    if (baseline) {
      check(reproduced == 5, "expected five actual SQLite conversion failures, got " + reproduced);
    } else {
      int calls = provider.updateCalls;
      manager.updateViewExtraAttr(null, replay);
      manager.updateViewExtraAttr("missing", replay);
      check(provider.updateCalls == calls, "null/missing ID must not update any row");
      check(provider.lastCursor.isClosed(), "missing-ID cursor leaked");
      String changed = "{\"session_has_replay\":true,\"context\":\"changed\"}";
      manager.updateViewExtraAttr(ids[5], changed);
      check(changed.equals(provider.attr(ids[5])), "repeat update failed");
      check(replay.equals(provider.attr(ids[0])), "quoted ID updated another row");
      provider.failUpdate = true;
      manager.updateViewExtraAttr(ids[1], "failure must not corrupt existing attr");
      check(provider.lastCursor.isClosed(), "exception cursor leaked");
      check(replay.equals(provider.attr(ids[1])), "failed update changed attributes");
    }
    provider.db.close();
    System.out.println((baseline ? "Official defect reproduced" : "Patched persistence verified") + ": " + checks + " checks");
  }
}
