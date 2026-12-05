package de.expressshopping.pricebridge;

import android.os.Bundle;

interface IPriceService {
    Bundle getStatus();
    Bundle searchProducts(String query);
    Bundle getProductByEan(String ean);
    Bundle setCurrentLocation(double latitude, double longitude, float accuracy, long timestampMillis);
    Bundle ensureMarketSession();
    Bundle stopService();
}
