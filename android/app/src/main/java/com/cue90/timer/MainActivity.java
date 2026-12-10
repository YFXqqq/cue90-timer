package com.cue90.timer;

import android.Manifest;
import android.app.Activity;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.os.Build;
import android.os.Bundle;
import android.util.Log;
import android.webkit.JavascriptInterface;
import android.webkit.WebChromeClient;
import android.webkit.WebSettings;
import android.webkit.WebView;
import android.webkit.WebViewClient;

public class MainActivity extends Activity {

    private static final String TAG = "Cue90";
    private WebView web;

    @Override
    protected void onCreate(Bundle b) {
        super.onCreate(b);

        TonePlayer.preload(this);

        web = new WebView(this);
        WebSettings s = web.getSettings();
        s.setJavaScriptEnabled(true);
        s.setDomStorageEnabled(true);
        s.setMediaPlaybackRequiresUserGesture(false);
        s.setAllowFileAccess(true);
        s.setSupportZoom(false);
        s.setBuiltInZoomControls(false);
        s.setTextZoom(100);
        web.setBackgroundColor(0xFFF6F3EC);
        web.setWebViewClient(new WebViewClient());
        web.setWebChromeClient(new WebChromeClient());
        web.addJavascriptInterface(new Bridge(), "AndroidNative");
        setContentView(web);
        web.loadUrl("file:///android_asset/index.html");

        if (Build.VERSION.SDK_INT >= 33
                && checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED) {
            requestPermissions(new String[]{Manifest.permission.POST_NOTIFICATIONS}, 1);
        }
    }

    /** 返回键退到后台，别把计时杀掉 */
    @Override
    public void onBackPressed() {
        moveTaskToBack(true);
    }

    @Override
    protected void onResume() {
        super.onResume();
        if (web != null) web.onResume();
    }

    @Override
    protected void onPause() {
        // 不调用 web.onPause()：那会冻结网页计时，正是我们要避免的
        super.onPause();
    }

    @Override
    protected void onDestroy() {
        if (web != null) {
            try {
                web.loadUrl("about:blank");
                web.destroy();
            } catch (Exception ignored) {
            }
            web = null;
        }
        super.onDestroy();
    }

    public class Bridge {

        @JavascriptInterface
        public boolean available() {
            return true;
        }

        @JavascriptInterface
        public void start(String json, String kind, int vol) {
            Intent i = new Intent(MainActivity.this, TimerService.class);
            i.setAction(TimerService.ACTION_START);
            i.putExtra("schedule", json);
            i.putExtra("kind", kind);
            i.putExtra("vol", vol);
            try {
                if (Build.VERSION.SDK_INT >= 26) startForegroundService(i);
                else startService(i);
            } catch (Exception e) {
                Log.w(TAG, "start service", e);
            }
        }

        @JavascriptInterface
        public void update(String json) {
            if (!TimerService.isRunning()) return;
            Intent i = new Intent(MainActivity.this, TimerService.class);
            i.setAction(TimerService.ACTION_UPDATE);
            i.putExtra("schedule", json);
            try {
                startService(i);
            } catch (Exception ignored) {
            }
        }

        @JavascriptInterface
        public void setSound(String kind, int vol) {
            if (!TimerService.isRunning()) return;
            Intent i = new Intent(MainActivity.this, TimerService.class);
            i.setAction(TimerService.ACTION_UPDATE);
            i.putExtra("kind", kind);
            i.putExtra("vol", vol);
            try {
                startService(i);
            } catch (Exception ignored) {
            }
        }

        @JavascriptInterface
        public void stop() {
            try {
                stopService(new Intent(MainActivity.this, TimerService.class));
            } catch (Exception ignored) {
            }
        }

        @JavascriptInterface
        public void beep(String kind, int vol) {
            TonePlayer.preload(MainActivity.this);
            TonePlayer.play(kind, vol / 100f);
        }
    }
}
