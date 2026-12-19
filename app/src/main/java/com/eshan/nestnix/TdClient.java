package com.eshan.nestnix;

import android.content.Context;
import android.os.Build;

import org.drinkless.tdlib.Client;
import org.drinkless.tdlib.TdApi;

import java.io.File;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Locale;
import java.util.UUID;
import java.util.concurrent.CopyOnWriteArrayList;

/**
 * One shared TDLib client for the whole process.
 *
 * MainActivity (login + browsing) and AutoBackupService (background uploads)
 * must NOT each create their own Client: two clients on the same tdlib
 * database directory would fight over the database lock and the auth state.
 * Whoever needs TDLib first creates the client here; everyone else reuses it
 * and registers a listener for updates (auth state, file updates,
 * message-send results, ...).
 */
public final class TdClient {
    public interface Listener { void onUpdate(TdApi.Object update); }

    private static final List<Listener> LISTENERS = new CopyOnWriteArrayList<>();
    private static Client client;
    private static volatile TdApi.AuthorizationState authState;
    private static volatile boolean paramsInFlight = false;
    private static volatile String loadError = null;

    private TdClient() {}

    public static void addListener(Listener l) {
        if (l != null && !LISTENERS.contains(l)) LISTENERS.add(l);
    }
    public static void removeListener(Listener l) { LISTENERS.remove(l); }

    public static synchronized Client client() { return client; }
    public static TdApi.AuthorizationState authState() { return authState; }
    public static boolean isReady() {
        return authState instanceof TdApi.AuthorizationStateReady;
    }
    public static String loadError() { return loadError; }

    /** Creates the shared client if needed. Returns null if TDLib failed to load. */
    public static synchronized Client ensureStarted() {
        if (client != null) return client;
        try { System.loadLibrary("tdjni"); }
        catch (Throwable t) { loadError = t.getMessage(); return null; }
        loadError = null;
        client = Client.create(TdClient::dispatch, e -> {}, e -> {});
        // Learn the current state immediately; the answer also arrives as an
        // UpdateAuthorizationState, but querying covers a client that was
        // created before some listener registered.
        client.send(new TdApi.GetAuthorizationState(), r -> {
            if (r instanceof TdApi.AuthorizationState) {
                authState = (TdApi.AuthorizationState) r;
                notifyListeners(new TdApi.UpdateAuthorizationState(authState));
            }
        });
        return client;
    }

    private static void dispatch(TdApi.Object update) {
        if (update instanceof TdApi.UpdateAuthorizationState) {
            authState = ((TdApi.UpdateAuthorizationState) update).authorizationState;
            if (authState instanceof TdApi.AuthorizationStateClosed) {
                // TDLib is done with this client; the next ensureStarted()
                // must build a fresh one (e.g. after logout).
                synchronized (TdClient.class) { client = null; }
                paramsInFlight = false;
            }
        }
        notifyListeners(update);
    }

    private static void notifyListeners(TdApi.Object update) {
        for (Listener l : LISTENERS) {
            try { l.onUpdate(update); } catch (Throwable ignored) {}
        }
    }

    public static boolean send(TdApi.Function<?> f, Client.ResultHandler cb) {
        Client c;
        synchronized (TdClient.class) { c = client; }
        if (c == null) return false;
        c.send(f, cb);
        return true;
    }

    public static boolean send(TdApi.Function<?> f, Client.ResultHandler cb,
                               Client.ExceptionHandler err) {
        Client c;
        synchronized (TdClient.class) { c = client; }
        if (c == null) return false;
        c.send(f, cb, err);
        return true;
    }

    /**
     * Answers AuthorizationStateWaitTdlibParameters with the same database
     * directory and SecureStore db_key the login flow has always used.
     * Safe to call from both the activity and the backup service: only the
     * first caller actually sends the parameters.
     *
     * @return true if parameters were sent (or already in flight),
     *         false if the build has no Telegram API credentials.
     */
    public static boolean handleWaitParameters(Context ctx,
                                               Client.ResultHandler onError) {
        if (BuildConfig.TELEGRAM_API_ID == 0 || BuildConfig.TELEGRAM_API_HASH.isEmpty())
            return false;
        synchronized (TdClient.class) {
            if (paramsInFlight) return true;
            paramsInFlight = true;
        }
        Context app = ctx.getApplicationContext();
        SecureStore store = new SecureStore(app);
        String dbKey = store.get("db_key");
        if (dbKey == null) {
            dbKey = UUID.randomUUID().toString() + UUID.randomUUID();
            store.put("db_key", dbKey);
        }
        File dir = new File(app.getFilesDir(), "tdlib");
        //noinspection ResultOfMethodCallIgnored
        dir.mkdirs();
        boolean sent = send(new TdApi.SetTdlibParameters(false,
                dir.getAbsolutePath(), dir.getAbsolutePath(),
                dbKey.getBytes(StandardCharsets.UTF_8),
                true, true, true, false,
                BuildConfig.TELEGRAM_API_ID, BuildConfig.TELEGRAM_API_HASH,
                Locale.getDefault().toLanguageTag(),
                Build.MODEL, Build.VERSION.RELEASE, "1.5.0"), r -> {
            if (r instanceof TdApi.Error) {
                paramsInFlight = false; // allow a retry
                if (onError != null) onError.onResult(r);
            }
        });
        if (!sent) paramsInFlight = false;
        return sent;
    }
}
