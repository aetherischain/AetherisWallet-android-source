package com.breadwallet.tools.manager;

import static com.breadwallet.tools.util.BRConstants.*;
import static com.breadwallet.tools.util.BRConstants.LW_API_HOST;
import static com.breadwallet.tools.util.BRConstants.LW_BACKUP_API_HOST;

import android.app.Activity;
import android.content.Context;
import android.os.Handler;
import com.breadwallet.BreadApp;
import com.breadwallet.presenter.entities.CurrencyEntity;
import com.breadwallet.tools.sqlite.CurrencyDataSource;
import com.breadwallet.tools.threads.BRExecutor;
import com.breadwallet.tools.util.BRConstants;
import com.breadwallet.tools.util.Utils;
import com.platform.APIClient;
import java.io.IOException;
import java.text.ParseException;
import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Date;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.Timer;
import java.util.TimerTask;
import java.util.concurrent.atomic.AtomicBoolean;
import okhttp3.Request;
import okhttp3.Response;
import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;
import timber.log.Timber;

public class BRApiManager {

    private static BRApiManager instance;
    private Timer timer;

    private TimerTask timerTask;

    private Handler handler;
    private final AtomicBoolean isFetchingCurrencies = new AtomicBoolean(false);

    private BRApiManager() {
        handler = new Handler();
    }

    public static BRApiManager getInstance() {
        if (instance == null) {
            instance = new BRApiManager();
        }
        return instance;
    }

    private Set<CurrencyEntity> getCurrencies(Context context) {
        Set<CurrencyEntity> set = new LinkedHashSet<>();
        if (context == null) return set;
        try {
            JSONArray arr = fetchRates(context);

            // Try to get AETH price from QuTrade
            double aethUsdPrice = fetchAethPriceFromQuTrade(context);

            FeeManager.updateFeePerKb(context);
            
            if (arr != null) {
                int length = arr.length();
                for (int i = 0; i < length; i++) {
                    CurrencyEntity tmp = new CurrencyEntity();
                    try {
                        JSONObject tmpObj = (JSONObject) arr.get(i);
                        tmp.code = tmpObj.getString("code");
                        tmp.name = tmp.code;
                        tmp.rate = (float) tmpObj.getDouble("n");
                        
                        // Override with QuTrade price if it's USD
                        if (tmp.code.equalsIgnoreCase("USD") && aethUsdPrice > 0) {
                            tmp.rate = (float) aethUsdPrice;
                        }
                    } catch (JSONException e) {
                        Timber.e(e);
                    }
                    set.add(tmp);
                }
            }

            // Always ensure USD and USDT are present with QuTrade prices
            if (aethUsdPrice > 0) {
                boolean foundUsd = false;
                boolean foundUsdt = false;
                for (CurrencyEntity c : set) {
                    if (c.code.equalsIgnoreCase("USD")) {
                        c.rate = (float) aethUsdPrice;
                        foundUsd = true;
                    }
                    if (c.code.equalsIgnoreCase("USDT")) {
                        c.rate = (float) aethUsdPrice;
                        foundUsdt = true;
                    }
                }
                
                if (!foundUsd) {
                    CurrencyEntity usd = new CurrencyEntity();
                    usd.code = "USD";
                    usd.name = "US Dollar";
                    usd.rate = (float) aethUsdPrice;
                    set.add(usd);
                }
                
                if (!foundUsdt) {
                    CurrencyEntity usdt = new CurrencyEntity();
                    usdt.code = "USDT";
                    usdt.name = "Tether";
                    usdt.rate = (float) aethUsdPrice;
                    set.add(usdt);
                }
            }

            // Update selected currency position if needed
            String selectedISO = BRSharedPrefs.getIsoSymbol(context);
            int pos = 0;
            for (CurrencyEntity c : set) {
                if (c.code.equalsIgnoreCase(selectedISO)) {
                    BRSharedPrefs.putCurrencyListPosition(context, pos);
                    break;
                }
                pos++;
            }

        } catch (Exception e) {
            Timber.e(e);
        }
        return set;
    }

    private void initializeTimerTask(final Context context) {
        final Context appContext = context.getApplicationContext();
        timerTask = new TimerTask() {
            public void run() {
                if (!isFetchingCurrencies.compareAndSet(false, true)) {
                    return;
                }
                BRExecutor.getInstance()
                    .forLightWeightBackgroundTasks()
                    .execute(
                        new Runnable() {
                            @Override
                            public void run() {
                                try {
                                    Set<CurrencyEntity> tmp = getCurrencies(appContext);
                                    if (!tmp.isEmpty()) {
                                        CurrencyDataSource.getInstance(
                                            appContext
                                        ).putCurrencies(tmp);
                                    }
                                } finally {
                                    isFetchingCurrencies.set(false);
                                }
                            }
                        }
                    );
            }
        };
    }

    public synchronized void startTimer(Context context) {
        if (context == null || timer != null) return;
        timer = new Timer();

        //initialize the TimerTask's job
        initializeTimerTask(context);

        // Refresh currencies/rates every 60 seconds instead of tight 4-second polling
        timer.schedule(timerTask, 0, 60000);
    }

    public synchronized void stopTimerTask() {
        //stop the timer, if it's not already null
        if (timer != null) {
            timer.cancel();
            timer = null;
        }
    }

    public static JSONArray fetchRates(Context activity) {
        String jsonString = createGETRequestURL(
            activity,
            LW_API_HOST + "/api/v1/rates"
        );
        JSONArray jsonArray = null;
        if (jsonString != null) {
            try {
                String trimmedJson = jsonString.trim();
                if (trimmedJson.startsWith("[")) {
                    jsonArray = new JSONArray(trimmedJson);
                } else {
                    Timber.d("timber: fetchRates: non-JSON response ignored");
                }
            } catch (JSONException ex) {
                Timber.e(ex);
            }
        }
        if (jsonArray == null && !LW_API_HOST.equalsIgnoreCase(LW_BACKUP_API_HOST)) {
            return backupFetchRates(activity);
        }
        return jsonArray;
    }

    public static JSONArray backupFetchRates(Context activity) {
        String jsonString = createGETRequestURL(
            activity,
            LW_BACKUP_API_HOST + "/api/v1/rates"
        );

        JSONArray jsonArray = null;
        if (jsonString == null) return null;
        try {
            String trimmedJson = jsonString.trim();
            if (trimmedJson.startsWith("[")) {
                jsonArray = new JSONArray(trimmedJson);
            } else {
                Timber.d("timber: backupFetchRates: non-JSON response ignored");
            }
        } catch (JSONException e) {
            Timber.e(e);
        }
        return jsonArray;
    }

    public static double fetchAethPriceFromQuTrade(Context app) {
        String response = createGETRequestURL(app, QUTRADE_API_URL);
        if (response == null) return 0;
        try {
            JSONObject obj = new JSONObject(response);
            if (obj.getString("result").equalsIgnoreCase("success")) {
                JSONObject list = obj.getJSONObject("list");
                JSONObject pair = list.getJSONObject("aeth_usdt");
                return pair.getDouble("price");
            }
        } catch (JSONException e) {
            Timber.e(e);
        }
        return 0;
    }

    // createGETRequestURL
    // Creates the params and headers to make a GET Request
    private static String createGETRequestURL(Context app, String myURL) {
        Request request = new Request.Builder()
            .url(myURL)
            .header("Content-Type", "application/json")
            .header("Accept", "application/json")
            .header(
                "User-agent",
                Utils.getAgentString(app, "android/HttpURLConnection")
            )
            .get()
            .build();
        String response = null;
        Response resp = APIClient.getInstance(app).sendRequest(
            request,
            false,
            0
        );

        try {
            if (resp == null || !resp.isSuccessful()) {
                Timber.i("timber: urlGET: %s resp is null or not successful", myURL);
                return null;
            }
            response = resp.body().string();
            String strDate = resp.header("date");
            if (strDate == null) {
                Timber.i("timber: urlGET: strDate is null!");
                return response;
            }
            SimpleDateFormat formatter = new SimpleDateFormat(
                "EEE, dd MMM yyyy HH:mm:ss z",
                Locale.US
            );
            Date date = formatter.parse(strDate);
            long timeStamp = date.getTime();
            BRSharedPrefs.putSecureTime(app, timeStamp);
        } catch (ParseException | IOException e) {
            Timber.e(e);
        } finally {
            if (resp != null) resp.close();
        }
        return response;
    }
}
