package local.hengdu.reader.bridge;

import android.content.Context;
import android.webkit.WebSettings;
import android.webkit.WebView;

final class TestReaderWebView {
    private TestReaderWebView() {}

    static WebView create(Context context) {
        WebView web = new WebView(context);
        WebSettings settings = web.getSettings();
        settings.setAllowFileAccess(false);
        settings.setAllowContentAccess(false);
        settings.setBlockNetworkLoads(true);
        settings.setJavaScriptEnabled(true);
        return web;
    }
}
