package com.breadwallet.tools.manager;

import android.app.Activity;
import android.app.Application;
import android.content.Context;
import android.os.Build;
import android.text.TextUtils;
import android.util.Log;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import com.breadwallet.BreadApp;
import com.breadwallet.BuildConfig;
import com.breadwallet.tools.threads.BRExecutor;
import com.breadwallet.tools.util.BRConstants;

import org.json.JSONObject;

import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.Comparator;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;

import okhttp3.MediaType;
import okhttp3.OkHttpClient;
import okhttp3.Request;
import okhttp3.RequestBody;
import okhttp3.Response;
import timber.log.Timber;

/**
 * Lightweight, secret-free crash and non-fatal error reporter backed by
 * POST BRConstants.STAKING_API_BASE + "/client-error".
 * Uncaught exceptions are persisted synchronously first, then flushed on a best-effort
 * short send and retried on the next app launch.
 */
public final class ErrorReporter {

    private static final String PENDING_DIR = "pending_crash_reports";
    private static final int MAX_PENDING_FILES = 10;
    private static final long MAX_AGE_MS = 7L * 24L * 60L * 60L * 1000L;
    private static final long NON_FATAL_DEDUP_MS = 30_000L;
    private static final int MAX_STACKTRACE_CHARS = 9000;
    private static final int MAX_MESSAGE_CHARS = 1000;
    private static final MediaType JSON_TYPE = MediaType.parse("application/json; charset=utf-8");

    private static final OkHttpClient HTTP_CLIENT = new OkHttpClient.Builder()
            .connectTimeout(6, TimeUnit.SECONDS)
            .readTimeout(8, TimeUnit.SECONDS)
            .writeTimeout(8, TimeUnit.SECONDS)
            .build();

    private static final AtomicBoolean INSTALLED = new AtomicBoolean(false);
    private static final AtomicBoolean HANDLING_CRASH = new AtomicBoolean(false);
    private static final AtomicBoolean FLUSH_IN_PROGRESS = new AtomicBoolean(false);
    private static final Map<String, Long> RECENT_NON_FATALS = new ConcurrentHashMap<>();

    private ErrorReporter() {
    }

    public static void install(@NonNull final Application app) {
        if (!INSTALLED.compareAndSet(false, true)) return;
        final Thread.UncaughtExceptionHandler previousHandler = Thread.getDefaultUncaughtExceptionHandler();

        Thread.setDefaultUncaughtExceptionHandler((thread, throwable) -> {
            try {
                if (HANDLING_CRASH.compareAndSet(false, true)) {
                    try {
                        handleUncaughtCrash(app, thread, throwable);
                    } catch (Throwable ignored) {
                        // Never mask the original exception handler
                    } finally {
                        HANDLING_CRASH.set(false);
                    }
                }
            } finally {
                if (previousHandler != null) {
                    previousHandler.uncaughtException(thread, throwable);
                }
            }
        });
    }

    public static void flushPending(@Nullable final Context context) {
        if (context == null) return;
        final Context appCtx = context.getApplicationContext();
        if (!FLUSH_IN_PROGRESS.compareAndSet(false, true)) return;

        BRExecutor.getInstance().forBackgroundTasks().execute(() -> {
            try {
                flushDirectoryBlocking(appCtx);
            } catch (Throwable t) {
                Timber.d(t, "timber: flushPending error reports failed");
            } finally {
                FLUSH_IN_PROGRESS.set(false);
            }
        });
    }

    public static void reportNonFatal(
            @Nullable final Context context,
            @Nullable final String contextTag,
            @Nullable final String message,
            @Nullable final Throwable throwable
    ) {
        reportTyped(context, "non_fatal", contextTag, message, throwable);
    }

    public static void reportTyped(
            @Nullable final Context context,
            @NonNull final String errorType,
            @Nullable final String contextTag,
            @Nullable final String message,
            @Nullable final Throwable throwable
    ) {
        if (context == null) return;
        final Context appCtx = context.getApplicationContext();
        final String safeCtx = truncate(contextTag, 128);
        final String rawMsg = !TextUtils.isEmpty(message)
                ? message
                : (throwable != null ? throwable.getClass().getName() + ": " + throwable.getMessage() : "");
        final String safeMsg = truncate(rawMsg, MAX_MESSAGE_CHARS);
        if (TextUtils.isEmpty(safeMsg) && throwable == null) return;

        final String dedupKey = errorType + "|" + safeCtx + "|" + safeMsg;
        long now = System.currentTimeMillis();
        Long prev = RECENT_NON_FATALS.get(dedupKey);
        if (prev != null && (now - prev) < NON_FATAL_DEDUP_MS) {
            return;
        }
        RECENT_NON_FATALS.put(dedupKey, now);
        if (RECENT_NON_FATALS.size() > 64) {
            RECENT_NON_FATALS.clear();
        }

        final String stack = throwable != null ? truncate(Log.getStackTraceString(throwable), MAX_STACKTRACE_CHARS) : "";
        final String threadName = truncate(Thread.currentThread().getName(), 128);

        BRExecutor.getInstance().forBackgroundTasks().execute(() -> {
            try {
                JSONObject payload = buildPayload(
                        appCtx,
                        errorType,
                        safeCtx,
                        threadName,
                        safeMsg,
                        stack,
                        System.currentTimeMillis() / 1000L
                );
                postJson(payload.toString());
            } catch (Throwable ignored) {
                // Non-fatal error reporting must never fail or throw
            }
        });
    }

    private static void handleUncaughtCrash(@NonNull Application app, @Nullable Thread thread, @Nullable Throwable throwable) {
        if (throwable == null) return;
        long nowMs = System.currentTimeMillis();
        String threadName = thread != null ? truncate(thread.getName(), 128) : "";
        String msg = truncate(throwable.getClass().getName() + ": " + throwable.getMessage(), MAX_MESSAGE_CHARS);
        String stack = truncate(Log.getStackTraceString(throwable), MAX_STACKTRACE_CHARS);

        Context breadCtx = BreadApp.getBreadContext();
        String actName = (breadCtx instanceof Activity) ? breadCtx.getClass().getSimpleName() : "Application";

        JSONObject payload = buildPayload(app, "crash", actName, threadName, msg, stack, nowMs / 1000L);
        final File savedFile = writePendingReport(app, payload.toString(), nowMs);

        // Best-effort quick send before process exit; if interrupted, BreadApp.onCreate() retries savedFile
        if (savedFile != null) {
            Thread uploader = new Thread(() -> {
                try {
                    if (postJson(payload.toString())) {
                        //noinspection ResultOfMethodCallIgnored
                        savedFile.delete();
                    }
                } catch (Throwable ignored) {
                }
            }, "aetheris-crash-upload");
            uploader.setDaemon(true);
            uploader.start();
            try {
                uploader.join(700L);
            } catch (InterruptedException ignored) {
                Thread.currentThread().interrupt();
            }
        }
    }

    private static JSONObject buildPayload(
            @NonNull Context appCtx,
            @NonNull String errorType,
            @NonNull String contextTag,
            @NonNull String threadName,
            @NonNull String message,
            @NonNull String stacktrace,
            long occurredAtSec
    ) {
        JSONObject obj = new JSONObject();
        try {
            obj.put("appVersion", truncate(BuildConfig.VERSION_NAME, 64));
            obj.put("versionCode", BuildConfig.VERSION_CODE);
            obj.put("platform", BuildConfig.AETHERIS_TESTNET ? "android-testnet" : "android");
            obj.put("device", truncate((Build.MANUFACTURER + " " + Build.MODEL).trim(), 128));
            obj.put("osVersion", truncate(Build.VERSION.RELEASE + " (API " + Build.VERSION.SDK_INT + ")", 64));
            obj.put("threadName", threadName);
            obj.put("errorType", errorType);
            obj.put("context", contextTag);
            obj.put("message", message);
            obj.put("stacktrace", stacktrace);
            obj.put("occurredAt", occurredAtSec);

            String owner = "";
            try {
                owner = BRSharedPrefs.getFirstAddress(appCtx);
            } catch (Throwable ignored) {
            }
            if (!TextUtils.isEmpty(owner) && owner.matches("^A[1-9A-HJ-NP-Za-km-z]{25,34}$")) {
                obj.put("ownerAddress", owner);
            }
        } catch (Throwable ignored) {
        }
        return obj;
    }

    @Nullable
    private static File writePendingReport(@NonNull Context appCtx, @NonNull String jsonStr, long nowMs) {
        try {
            File dir = new File(appCtx.getFilesDir(), PENDING_DIR);
            if (!dir.exists() && !dir.mkdirs()) return null;

            File[] existing = dir.listFiles();
            if (existing != null && existing.length >= MAX_PENDING_FILES) {
                Arrays.sort(existing, Comparator.comparingLong(File::lastModified));
                for (int i = 0; i <= existing.length - MAX_PENDING_FILES; i++) {
                    //noinspection ResultOfMethodCallIgnored
                    existing[i].delete();
                }
            }

            File out = new File(dir, "crash_" + nowMs + ".json");
            try (FileOutputStream fos = new FileOutputStream(out)) {
                fos.write(jsonStr.getBytes(StandardCharsets.UTF_8));
                fos.getFD().sync();
            }
            return out;
        } catch (Throwable t) {
            return null;
        }
    }

    private static void flushDirectoryBlocking(@NonNull Context appCtx) {
        File dir = new File(appCtx.getFilesDir(), PENDING_DIR);
        if (!dir.exists() || !dir.isDirectory()) return;
        File[] files = dir.listFiles();
        if (files == null || files.length == 0) return;

        Arrays.sort(files, Comparator.comparingLong(File::lastModified));
        long nowMs = System.currentTimeMillis();
        for (File f : files) {
            if (!f.isFile()) continue;
            if ((nowMs - f.lastModified()) > MAX_AGE_MS) {
                //noinspection ResultOfMethodCallIgnored
                f.delete();
                continue;
            }
            String jsonStr = readFileUtf8(f);
            if (TextUtils.isEmpty(jsonStr)) {
                //noinspection ResultOfMethodCallIgnored
                f.delete();
                continue;
            }
            if (postJson(jsonStr)) {
                //noinspection ResultOfMethodCallIgnored
                f.delete();
            } else {
                // Stop flushing if server/network is currently unreachable; retry next launch
                break;
            }
        }
    }

    @Nullable
    private static String readFileUtf8(@NonNull File f) {
        if (f.length() <= 0 || f.length() > 32768) return null;
        try (FileInputStream fis = new FileInputStream(f)) {
            byte[] buf = new byte[(int) f.length()];
            int off = 0;
            while (off < buf.length) {
                int r = fis.read(buf, off, buf.length - off);
                if (r < 0) break;
                off += r;
            }
            return new String(buf, 0, off, StandardCharsets.UTF_8);
        } catch (Throwable t) {
            return null;
        }
    }

    private static boolean postJson(@NonNull String jsonStr) {
        Request req = new Request.Builder()
                .url(BRConstants.STAKING_API_BASE + "/client-error")
                .post(RequestBody.create(jsonStr, JSON_TYPE))
                .build();
        try (Response resp = HTTP_CLIENT.newCall(req).execute()) {
            int code = resp.code();
            // Delete pending report on success (2xx) or permanent client validation error (4xx except 429)
            return resp.isSuccessful() || (code >= 400 && code < 500 && code != 429);
        } catch (Throwable t) {
            return false;
        }
    }

    private static String truncate(@Nullable String s, int maxLen) {
        if (s == null) return "";
        String trimmed = s.trim();
        return trimmed.length() > maxLen ? trimmed.substring(0, maxLen) : trimmed;
    }
}
