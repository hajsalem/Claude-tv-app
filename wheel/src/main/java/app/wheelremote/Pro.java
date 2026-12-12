package app.wheelremote;

import android.app.Activity;
import android.content.Context;
import android.content.SharedPreferences;
import android.os.Handler;
import android.os.Looper;

import com.android.billingclient.api.AcknowledgePurchaseParams;
import com.android.billingclient.api.BillingClient;
import com.android.billingclient.api.BillingClientStateListener;
import com.android.billingclient.api.BillingFlowParams;
import com.android.billingclient.api.BillingResult;
import com.android.billingclient.api.PendingPurchasesParams;
import com.android.billingclient.api.ProductDetails;
import com.android.billingclient.api.Purchase;
import com.android.billingclient.api.QueryProductDetailsParams;
import com.android.billingclient.api.QueryPurchasesParams;

import java.util.Collections;
import java.util.List;

/**
 * ClickWheel Pro: a one-time purchase through Google Play that unlocks the extras.
 * The result is remembered so the app works offline; it's checked again with Play on each
 * start, which also takes Pro away after a refund. Personal (sideload) builds have it all.
 */
final class Pro {
    static final String PRODUCT_ID = "pro_unlock";
    private static final String KEY = "pro_owned";

    /** Previews/tests only: force free (false) or Pro (true). */
    static Boolean testOverride;

    interface Ui {
        void proChanged();

        void proMessage(String text);
    }

    private final Context ctx;
    private final SharedPreferences prefs;
    private final Handler main = new Handler(Looper.getMainLooper());
    private BillingClient client;
    private ProductDetails details;
    private boolean pending;
    private Ui ui;

    Pro(Context ctx, SharedPreferences prefs) {
        this.ctx = ctx.getApplicationContext();
        this.prefs = prefs;
    }

    static boolean has(SharedPreferences prefs) {
        if (testOverride != null) return testOverride;
        return BuildConfig.ALL_PRO || prefs.getBoolean(KEY, false);
    }

    boolean has() {
        return has(prefs);
    }

    /** True in builds that aren't sold through Play (everything is unlocked). */
    static boolean personalBuild() {
        return BuildConfig.ALL_PRO;
    }

    void setUi(Ui ui) {
        this.ui = ui;
    }

    /** "$3.99" once Play has answered, else null. */
    String price() {
        if (details == null || details.getOneTimePurchaseOfferDetails() == null) return null;
        return details.getOneTimePurchaseOfferDetails().getFormattedPrice();
    }

    boolean isPending() {
        return pending;
    }

    // --- Play billing ------------------------------------------------------------------------

    /** Connects to Play, reads the price and re-checks what was bought. Safe to call often. */
    void refresh() {
        if (BuildConfig.ALL_PRO || testOverride != null) return;
        if (client == null) {
            client = BillingClient.newBuilder(ctx)
                    .setListener((result, purchases) -> main.post(() -> onPurchases(result, purchases, true)))
                    .enablePendingPurchases(PendingPurchasesParams.newBuilder().enableOneTimeProducts().build())
                    .build();
        }
        if (client.isReady()) {
            query();
            return;
        }
        client.startConnection(new BillingClientStateListener() {
            @Override
            public void onBillingSetupFinished(BillingResult result) {
                if (result.getResponseCode() == BillingClient.BillingResponseCode.OK) main.post(Pro.this::query);
            }

            @Override
            public void onBillingServiceDisconnected() {
                // connects again on the next refresh()
            }
        });
    }

    private void query() {
        client.queryPurchasesAsync(
                QueryPurchasesParams.newBuilder().setProductType(BillingClient.ProductType.INAPP).build(),
                (result, purchases) -> main.post(() -> {
                    if (result.getResponseCode() == BillingClient.BillingResponseCode.OK) {
                        onPurchases(result, purchases, false);
                    }
                }));
        if (details == null) {
            QueryProductDetailsParams params = QueryProductDetailsParams.newBuilder()
                    .setProductList(Collections.singletonList(QueryProductDetailsParams.Product.newBuilder()
                            .setProductId(PRODUCT_ID)
                            .setProductType(BillingClient.ProductType.INAPP)
                            .build()))
                    .build();
            client.queryProductDetailsAsync(params, (result, found) -> main.post(() -> {
                List<ProductDetails> list = found == null ? null : found.getProductDetailsList();
                if (list != null && !list.isEmpty()) {
                    details = list.get(0);
                    changed();
                }
            }));
        }
    }

    /** Opens Google Play's purchase sheet. */
    void buy(Activity activity) {
        if (has()) {
            message("Pro is already unlocked");
            return;
        }
        if (client == null || !client.isReady() || details == null) {
            refresh();
            message("Google Play isn't answering yet. Try again in a moment");
            return;
        }
        BillingFlowParams params = BillingFlowParams.newBuilder()
                .setProductDetailsParamsList(Collections.singletonList(
                        BillingFlowParams.ProductDetailsParams.newBuilder().setProductDetails(details).build()))
                .build();
        BillingResult r = client.launchBillingFlow(activity, params);
        if (r.getResponseCode() == BillingClient.BillingResponseCode.ITEM_ALREADY_OWNED) {
            refresh();
        } else if (r.getResponseCode() != BillingClient.BillingResponseCode.OK) {
            message("Couldn't open Google Play");
        }
    }

    /** "Restore purchase": asks Play again. */
    void restore() {
        if (client == null || !client.isReady()) {
            refresh();
            message("Checking with Google Play…");
            return;
        }
        message("Checking with Google Play…");
        query();
    }

    private void onPurchases(BillingResult result, List<Purchase> purchases, boolean fromBuy) {
        int code = result.getResponseCode();
        if (fromBuy && code == BillingClient.BillingResponseCode.USER_CANCELED) return;
        if (fromBuy && code == BillingClient.BillingResponseCode.ITEM_ALREADY_OWNED) {
            refresh();
            return;
        }
        if (code != BillingClient.BillingResponseCode.OK) {
            if (fromBuy) message("The purchase didn't go through");
            return;
        }
        boolean owned = false, waiting = false;
        if (purchases != null) {
            for (Purchase p : purchases) {
                if (!p.getProducts().contains(PRODUCT_ID)) continue;
                if (p.getPurchaseState() == Purchase.PurchaseState.PURCHASED) {
                    owned = true;
                    if (!p.isAcknowledged()) acknowledge(p);
                } else if (p.getPurchaseState() == Purchase.PurchaseState.PENDING) {
                    waiting = true;
                }
            }
        }
        boolean before = has();
        pending = waiting && !owned;
        // A full list (query) can take Pro away, e.g. after a refund; a buy result only adds it.
        if (owned || !fromBuy) prefs.edit().putBoolean(KEY, owned).apply();
        if (owned && !before) message("Pro unlocked. Thank you!");
        else if (pending && fromBuy) message("Payment pending. Pro unlocks once it clears");
        changed();
    }

    private void acknowledge(Purchase p) {
        client.acknowledgePurchase(AcknowledgePurchaseParams.newBuilder()
                .setPurchaseToken(p.getPurchaseToken()).build(), r -> { });
    }

    private void changed() {
        if (ui != null) ui.proChanged();
    }

    private void message(String text) {
        if (ui != null) ui.proMessage(text);
    }
}
